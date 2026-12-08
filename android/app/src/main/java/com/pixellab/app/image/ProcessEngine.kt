package com.pixellab.app.image

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

/**
 * 处理流水线（Process Engine）
 *
 * 把"加载 → 处理 → 保存"三步收拢到一个对象里，编辑页、批量 Worker、
 * 分享卡片都走同一条流水线——单一数据通路，逻辑不会在各页面各写一份。
 *
 * v2 新增：
 *  - A 组硬核算法接入（Canny/双边/CLAHE/形态学/USM/插值/颜色空间/DCT）；
 *  - 多线程分块：逐行独立的滤波（3×3 卷积/中值/双边）按行切 N 块并行，
 *    结果逐块拼回，算法语义零改动、纯工程提速；
 *  - 自定义卷积核：编辑页 9 宫格输入的核从参数传入，与预设走同一条卷积通路。
 */
object ProcessEngine {

    /**
     * 像素级处理结果：数组 + 尺寸。
     * 尺寸必须跟着走——插值类滤镜（2× 放大）会改变宽高，
     * 配方链在像素数组上串联时下一跳要用新尺寸。
     */
    data class PixelResult(val pixels: IntArray, val width: Int, val height: Int)

    /** Convolver 无状态（全部局部变量），单例复用免去每次调用的对象分配 */
    private val convolver = Convolver()

    /** A 组高级算法引擎（复用同一个 convolver：USM 要调高斯、形态学要接 Otsu） */
    private val advanced = AdvancedFilters(convolver)

    /** 频域滤波引擎（FFT 低通/高通 + 频谱图），无状态可单例复用 */
    private val frequency = FrequencyFilters()

    /** 直方图引擎（直方图匹配风格迁移用，复用其 CDF 计算） */
    private val histogram = Histogram()

    /** 图片私有目录：files/pixellab/。卸载 App 自动清理，无需存储权限 */
    fun imageDir(context: Context): File =
        File(context.filesDir, "pixellab").apply { mkdirs() }

    /** 分享卡片/PDF 报告目录：files/share/（FileProvider 只暴露这个目录） */
    fun shareDir(context: Context): File =
        File(context.filesDir, "share").apply { mkdirs() }

    /**
     * 从磁盘加载"编辑尺寸"的 Bitmap：
     * 两次解码限尺寸（Transformer.decodeScaled）→ 按 EXIF orientation 转正。
     * EXIF 流用 use{} 包住：异常路径也保证关闭文件句柄（原实现 FileInputStream
     * 从不 close，连续开关编辑页会累积泄漏，批量场景可能触发 Too many open files）。
     * @param maxEdge 最长边上限，来自设置页
     */
    fun loadForEdit(path: String, maxEdge: Int): Bitmap? {
        val bmp = Transformer.decodeScaled(path, maxEdge) ?: return null
        val rotated = runCatching {
            File(path).inputStream().use { ins ->
                val exif = Transformer.readExif(ins)
                Transformer.applyExifOrientation(path, bmp, exif)
            }
        }.getOrDefault(bmp)   // EXIF 读取失败（如截图）就用原始方向，不阻塞主流程
        // 转正产生了新位图（旋转/镜像）→ 旧图立刻回收，别等 GC（一张编辑尺寸图约 5MB）
        if (rotated !== bmp) bmp.recycle()
        return rotated
    }

    /**
     * 常驻并行池：滤镜每次调用不再新建/销毁线程（原实现每次最多建 8 个裸线程）。
     * 线程数 = CPU 核数（2~8），仍刻意不走协程：worker 会被 Default 协程上下文调用，
     * 协程嵌套有线程饥饿风险，池化线程在任何调用线程上都安全。
     * 工厂线程 NORM_PRIORITY-1：不抢 UI 线程的调度优先级。
     */
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(
        Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
    ) { runnable -> Thread(runnable).apply { priority = Thread.NORM_PRIORITY - 1 } }

    /**
     * 分块并行：把 [0, total) 均分成 N 段交给常驻线程池。
     * 适用前提：worker 只写自己负责的区间（行独立的滤波按行数调、
     * 列独立的（如高斯垂直趟）按列数调），分块不改变任何计算顺序，
     * 结果与串行版本逐元素一致——"不改算法语义的纯工程优化"。
     * total < 128 时调度开销反而占大头，直接串行。
     *
     * 失败语义（必读）：
     *   1. 任何一个分块抛异常 → 记下第一个异常，等所有分块结束后重新抛出。
     *      原实现异常在池线程里冒到 UncaughtExceptionHandler、latch 照常归零，
     *      调用方以为成功，继续用半张未处理的数组输出 → 得到"半张黑图"，不崩也不报错；
     *   2. 调用线程被中断（协程取消）→ 抛 CancellationException 立即放弃等待。
     *      池里已经在跑的分块会自然跑完（不 interrupt，避免污染常驻线程），
     *      但结果不再被使用。
     */
    fun parallelSplit(total: Int, worker: (start: Int, end: Int) -> Unit) {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
        if (total < 128) { worker(0, total); return }
        val chunk = (total + threads - 1) / threads
        val ranges = (0 until total step chunk).map { s -> s to min(s + chunk, total) }
        val latch = CountDownLatch(ranges.size)
        val firstError = AtomicReference<Throwable?>(null)
        // 共享取消标志：runInterruptible 中断的是【调用线程】（协程所在线程），
        // 池里的分块线程不会被中断——查池线程自身的 isInterrupted 永远为 false。
        // 用一个跨线程可见的 AtomicBoolean：调用线程在等待轮询里检测到中断时置位，
        // 池任务执行前读它——排队中尚未开跑的分块直接跳过，不再白算。
        // （已在跑的分块不强行 interrupt，避免污染常驻线程池，跑完即弃。）
        val cancelled = AtomicBoolean(false)
        // 除最后一段外都丢给池；最后一段由调用线程自己算——
        // 原来 Default 协程等池、池再等 latch，峰值线程 2N，一半在空转。
        // 调用线程干活后少一次调度、少一个阻塞等待者，墙钟时间也更短。
        for (i in 0 until ranges.lastIndex) {
            val (s, e) = ranges[i]
            pool.execute {
                try {
                    if (cancelled.get()) return@execute   // 取消后排队的段不再白算
                    worker(s, e)
                } catch (t: Throwable) {
                    firstError.compareAndSet(null, t)
                } finally {
                    latch.countDown()
                }
            }
        }
        val (ls, le) = ranges.last()
        try {
            worker(ls, le)
        } catch (t: Throwable) {
            firstError.compareAndSet(null, t)
        } finally {
            latch.countDown()
        }
        while (!latch.await(16, java.util.concurrent.TimeUnit.MILLISECONDS)) {
            if (Thread.currentThread().isInterrupted) {
                cancelled.set(true)   // 通知池里尚未开跑的分块跳过
                throw java.util.concurrent.CancellationException("图像处理被取消")
            }
        }
        // 分块失败 → 让上层 catch 到，绝不产出半成品
        firstError.get()?.let { throw it }
    }

    /**
     * 处理管线：滤镜卷积 → 强度混合 → 亮度/对比度点操作。
     *
     * @param filterKey 滤镜 key（卷积预设 / Convolver 专门实现 / FilterCatalog 高级算法 / CUSTOM）
     * @param strength 滤镜强度 0~1：结果是"滤镜输出"与"输入"的逐像素线性插值
     *   （lerp = a·(1−t) + b·t）。强度只控制混合比例，一次滤镜 + 一次插值；
     *   k==0 时滤镜整体无效，直接跳过最贵的一步。
     * @param brightness 亮度偏移 -100~100（y = a·x + b 的 b）
     * @param contrast 对比度 0~100（映射为增益 0.5~1.5，围绕中灰 128 缩放）
     * @param customKernel filterKey == CUSTOM 时的 3×3 核（行优先 9 个数）
     * @return 处理后 Bitmap + 耗时毫秒（存进历史记录，量化展示性能）
     */
    fun applyFilter(
        src: Bitmap,
        filterKey: String,
        strength: Float = 1f,
        brightness: Int = 0,
        contrast: Int = 0,
        customKernel: FloatArray? = null
    ): Pair<Bitmap, Long> {
        val start = SystemClock.elapsedRealtime()   // 单调时钟，不受系统对时影响，计时更严谨
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)   // 一次性搬进数组，避免逐像素 JNI

        val res = applyFilterPixels(pixels, w, h, filterKey, strength, brightness, contrast, customKernel)

        val result = Bitmap.createBitmap(res.width, res.height, Bitmap.Config.ARGB_8888)
        result.setPixels(res.pixels, 0, res.width, 0, 0, res.width, res.height)
        return result to (SystemClock.elapsedRealtime() - start)
    }

    /**
     * 像素级管线（[applyFilter] 的内核，也是配方链的复用入口）。
     *
     * 为什么单独暴露：配方链每步都调一次 [applyFilter] 的话，
     * 每步要做两次全尺寸 memcpy（getPixels + setPixels）和一次 Bitmap 分配，
     * 5 步链 = 10 次 5MB 拷贝 + 5 张中间大图。走这里只在链的首尾各转换一次。
     */
    fun applyFilterPixels(
        pixels: IntArray, w: Int, h: Int,
        filterKey: String,
        strength: Float,
        brightness: Int,
        contrast: Int,
        customKernel: FloatArray?
    ): PixelResult {
        // 强度混合系数：整数域 lerp，避免浮点逐像素开销
        val k = (strength.coerceIn(0f, 1f) * 255).toInt()

        // k==0 → 滤镜无效，跳过滤镜计算（管线里最贵的一步），直接以原图为底
        var out: IntArray = pixels
        if (k > 0) {
            out = when (filterKey) {
                // —— 经典实现（Convolver）——
                "GAUSSIAN" -> parallelGaussian(pixels, w, h)
                "GRAYSCALE" -> convolver.grayscale(pixels)
                "EQUALIZE" -> convolver.equalize(pixels)
                "OTSU" -> convolver.otsuBinarize(pixels)
                "MEDIAN" -> {
                    val dst = IntArray(pixels.size)
                    // 中值滤波逐行独立 → 分块并行
                    parallelSplit(h) { y0, y1 ->
                        convolver.medianFilterRange(pixels, dst, w, h, y0, y1)
                    }
                    dst
                }
                // —— A 组硬核算法（AdvancedFilters）——
                "CANNY" -> advanced.canny(pixels, w, h)
                "BILATERAL" -> {
                    val dst = IntArray(pixels.size)
                    // 双边滤波是全部滤镜里最贵的一个（每像素 25 次值域权重计算），
                    // 分块并行收益最大
                    parallelSplit(h) { y0, y1 ->
                        advanced.bilateralRange(pixels, dst, w, h, y0, y1)
                    }
                    dst
                }
                "CLAHE" -> advanced.clahe(pixels, w, h)
                "OTSU_OPEN" -> advanced.morphOpen(convolver.otsuBinarize(pixels), w, h)
                "OTSU_CLOSE" -> advanced.morphClose(convolver.otsuBinarize(pixels), w, h)
                "USM" -> {
                    // 模糊底图两趟分块并行；混合循环逐像素独立，同样并行
                    val blurred = parallelGaussian(pixels, w, h)
                    val dst = IntArray(pixels.size)
                    parallelSplit(h) { y0, y1 ->
                        advanced.usmRange(pixels, blurred, dst, w, h, y0, y1)
                    }
                    dst
                }
                "HUE_ROT" -> advanced.adjustHue(pixels, 45)
                "SAT_BOOST" -> advanced.adjustSaturation(pixels, 1.5f)
                "CHROMA_SHIFT" -> advanced.shiftChroma(pixels, dCb = 25, dCr = -18)
                "DCT" -> advanced.dctCompress(pixels, w, h, quality = 30)
                // —— 频域滤波（FFT 低通/高通，cutoffRatio 固定 0.25 作演示默认）——
                "FFT_LOW" -> frequency.filter(pixels, w, h, FrequencyFilters.Mode.LOW_PASS, 0.25f)
                "FFT_HIGH" -> frequency.filter(pixels, w, h, FrequencyFilters.Mode.HIGH_PASS, 0.25f)
                // —— 插值对比：输出尺寸变 2×（三套插值同一张图放大看锯齿）——
                "NEAREST2X" -> {
                    val (px2, nw, nh) = advanced.resize(pixels, w, h, 2, AdvancedFilters.Resample.NEAREST)
                    return finishFilterPixels(px2, nw, nh, pixels, k, brightness, contrast)
                }
                "BILINEAR2X" -> {
                    val (px2, nw, nh) = advanced.resize(pixels, w, h, 2, AdvancedFilters.Resample.BILINEAR)
                    return finishFilterPixels(px2, nw, nh, pixels, k, brightness, contrast)
                }
                "BICUBIC2X" -> {
                    val (px2, nw, nh) = advanced.resize(pixels, w, h, 2, AdvancedFilters.Resample.BICUBIC)
                    return finishFilterPixels(px2, nw, nh, pixels, k, brightness, contrast)
                }
                // —— 自定义卷积核（编辑页 9 宫格输入）——
                "CUSTOM" -> {
                    val kernel = customKernel ?: FilterPreset.SHARPEN.kernel
                    val dst = IntArray(pixels.size)
                    parallelSplit(h) { y0, y1 ->
                        convolver.apply3x3Range(pixels, dst, w, h, y0, y1, kernel)
                    }
                    dst
                }
                // —— 经典卷积预设：也走分块并行（与串行语义完全一致）——
                else -> {
                    val dst = IntArray(pixels.size)
                    val kernel = FilterPreset.fromName(filterKey).kernel
                    parallelSplit(h) { y0, y1 ->
                        convolver.apply3x3Range(pixels, dst, w, h, y0, y1, kernel)
                    }
                    dst
                }
            }
        }

        // 强度混合 + 亮度/对比度点操作：两者都是逐像素点操作，合并成一次遍历——
        // 原实现先混合一趟、再 adjust 一趟，多一次全图扫描 + 一次全尺寸数组分配。
        // 双恒等（强度 100% 且亮度/对比度未动）时直通零成本
        val lut = convolver.adjustLut(brightness, contrast)
        val needMix = k < 255
        out = when {
            lut == null && !needMix -> out   // 双恒等：直通
            lut == null -> IntArray(out.size) { i -> mixPixel(pixels[i], out[i], k) }
            else -> {
                val l = lut
                IntArray(out.size) { i ->
                    val src = if (needMix) mixPixel(pixels[i], out[i], k) else out[i]
                    convolver.lutPixel(l, src)
                }
            }
        }
        return PixelResult(out, w, h)
    }

    /** 并行两趟可分离高斯：水平趟按行切、垂直趟按列切（GAUSSIAN 滤镜与 USM 底图共用） */
    private fun parallelGaussian(pixels: IntArray, w: Int, h: Int, radius: Int = 2): IntArray {
        val k = convolver.gaussianKernel(radius)
        val tmp = IntArray(pixels.size)
        val out = IntArray(pixels.size)
        parallelSplit(h) { y0, y1 ->
            convolver.horizontalPassRange(pixels, tmp, w, h, k, radius, y0, y1)
        }
        parallelSplit(w) { x0, x1 ->
            convolver.verticalPassRangeX(tmp, out, w, h, k, radius, x0, x1)
        }
        return out
    }

    /**
     * 插值缩放滤镜的收尾：输出尺寸是 2×，与输入数组长度不同，
     * 强度混合与点操作独立做一遍（原图 pixels 长度对不上 out，逐像素混合按缩小坐标对齐）。
     */
    private fun finishFilterPixels(
        out: IntArray, nw: Int, nh: Int, pixels: IntArray,
        k: Int, brightness: Int, contrast: Int
    ): PixelResult {
        var final = out
        if (k < 255) {
            // 2× 放大后再缩回原尺寸做混合，混合完维持 2× 输出（预览对比锯齿更直观）
            val sw = nw / 2
            val sh = nh / 2
            val mixed = IntArray(nw * nh)
            for (y in 0 until nh) {
                val sy = (y / 2).coerceIn(0, sh - 1)
                for (x in 0 until nw) {
                    val sx = (x / 2).coerceIn(0, sw - 1)
                    mixed[y * nw + x] = mixPixel(pixels[sy * sw + sx], out[y * nw + x], k)
                }
            }
            final = mixed
        }
        final = convolver.adjust(final, brightness, contrast)
        return PixelResult(final, nw, nh)
    }

    /**
     * 两个 ARGB 像素的逐通道线性插值：v = (src·(255−k) + dst·k) / 255
     *
     * 用定点除法代替 / 255：v ∈ [0, 65025]，(v + 1 + (v shr 8)) shr 8 对全区间精确，
     * ARM 上 sdiv 约 10 周期，百万像素 × 3 通道 = 300 万次除法，换成移位后基本归零。
     */
    private fun mixPixel(src: Int, dst: Int, k: Int): Int {
        val inv = 255 - k
        val r = div255((src shr 16 and 0xFF) * inv + (dst shr 16 and 0xFF) * k)
        val g = div255((src shr 8 and 0xFF) * inv + (dst shr 8 and 0xFF) * k)
        val b = div255((src and 0xFF) * inv + (dst and 0xFF) * k)
        return 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
    }

    /** v/255 的精确定点实现（v ∈ [0, 65025]），等价于整数除法但只有移位和加法 */
    private fun div255(v: Int): Int = (v + 1 + (v shr 8)) shr 8

    /**
     * 算法横向对比模式：同一张图跑四个滤波，返回 "滤镜 key → (结果, 耗时)"。
     * 像素只 getPixels 一次，四个滤镜共用同一份输入数组——
     * 原实现每个滤镜都走一遍 applyFilter（各付一次读像素 + 一张 Bitmap），4 次多余拷贝。
     * 每个滤镜独立计时——"同一输入、同一管线、只换算法"的公平对比。
     */
    fun compareFilters(
        src: Bitmap,
        keys: List<String> = FilterCatalog.compareKeys
    ): List<Triple<String, Bitmap, Long>> {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)
        return keys.map { key ->
            val t0 = SystemClock.elapsedRealtime()
            val res = applyFilterPixels(pixels, w, h, key, 1f, 0, 0, null)
            val bmp = Bitmap.createBitmap(res.width, res.height, Bitmap.Config.ARGB_8888)
            bmp.setPixels(res.pixels, 0, res.width, 0, 0, res.width, res.height)
            Triple(key, bmp, SystemClock.elapsedRealtime() - t0)
        }
    }

    /** 旋转 90°（顺时针），返回新 Bitmap */
    fun rotate(src: Bitmap): Bitmap = Transformer.rotate(src, 90f)

    /** 按比例字符串裁剪（"1:1"/"4:3"/"16:9"） */
    fun crop(src: Bitmap, ratio: String): Bitmap = Transformer.cropToRatio(src, ratio)

    /**
     * 直方图匹配（风格迁移）：把 src 的色调分布迁移到 ref 的形状。
     * 两图独立操作，无法放进单图 filterKey 管线；同样遵守"一次 getPixels"原则。
     * @return 迁移结果 + 耗时
     */
    fun matchHistogram(src: Bitmap, ref: Bitmap): Pair<Bitmap, Long> {
        val t0 = SystemClock.elapsedRealtime()
        val w = src.width
        val h = src.height
        val srcPx = IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
        // 参考图缩到同尺寸采样即可（只取分布），直接读原图灰度
        val rw = ref.width
        val rh = ref.height
        val refPx = IntArray(rw * rh).also { ref.getPixels(it, 0, rw, 0, 0, rw, rh) }
        val out = histogram.matchHistogram(srcPx, refPx)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(out, 0, w, 0, 0, w, h)
        return bmp to (SystemClock.elapsedRealtime() - t0)
    }

    /**
     * FFT 频谱图（可视化用）：幅度谱 log 压缩 + 直流搬中心，返回方形 Bitmap。
     * 答辩时展示"低频集中中心、高频在外围"，把频域概念可视化。
     */
    fun fftSpectrum(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
        val n = frequency.spectrumSize(w, h)
        val spec = frequency.spectrum(px, w, h)
        val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        bmp.setPixels(spec, 0, n, 0, 0, n, n)
        return bmp
    }

    /**
     * 保存 Bitmap 到私有目录，返回绝对路径。
     *
     * 格式选择（导出格式由用户挑，缩略图固定 JPEG）：
     *   - PNG    无损，文件大，适合存"原始结果"；
     *   - JPEG   有损 85，体积小几十倍，兼容性最好；
     *   - WebP   有损 85，同等画质比 JPEG 再小 25~35%（Google 数据），
     *            Android 4.2.1+ 全系统级支持，作为现代格式默认推荐。
     * Android 10 以下没有 WEBP_LOSSY 枚举，降级用旧 WEBP 格式（同为有损）。
     */
    fun saveBitmap(context: Context, bitmap: Bitmap, prefix: String, format: String = "png"): String {
        val (fmt, quality, ext) = when (format) {
            "jpg" -> Triple(Bitmap.CompressFormat.JPEG, 85, "jpg")
            "webp" -> Triple(
                if (android.os.Build.VERSION.SDK_INT >= 30)
                    Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP,
                85, "webp"
            )
            else -> Triple(Bitmap.CompressFormat.PNG, 100, "png")
        }
        val dir = imageDir(context)
        val file = File(dir, "$prefix-${System.currentTimeMillis()}.$ext")
        file.outputStream().use { out -> bitmap.compress(fmt, quality, out) }
        return file.absolutePath
    }

    /** 操作序列 JSON（简单转义就够：值都是枚举名和数字，不含特殊字符） */
    fun buildOpsJson(vararg ops: Pair<String, String>): String =
        ops.joinToString(",", "[", "]") { (op, v) -> """{"op":"$op","v":"$v"}""" }
}
