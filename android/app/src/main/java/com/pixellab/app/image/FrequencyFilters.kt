package com.pixellab.app.image

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log2
import kotlin.math.sin

/**
 * 频域滤波（Frequency Domain Filtering）—— FFT 频域处理，信号处理叙事最完整的新算法。
 *
 * 与 [AdvancedFilters.dctCompress]（实数余弦变换、固定 8×8）不同，这里实现的是
 * 完整的**复数 FFT**（Cooley-Tukey radix-2 迭代版），支持任意 2 的幂尺寸：
 *
 *   1. 图像灰度化 → 二维 FFT（先对每行做 1D FFT，再对每列做 1D FFT，行列分离）；
 *   2. 频域乘以径向掩码：低通（保留低频=平滑）、高通（保留高频=边缘/细节）；
 *   3. 二维逆 FFT → 取实部 → 归一化回 0~255；
 *   4. 频谱图：对幅度取 log(1+|F|) 压缩动态范围后显示，直流搬到中心（fftshift）。
 *
 * 复杂度 O(N log N)（N=宽×高），比空域卷积 O(N·k²) 在大核时更优；
 * 全程 FloatArray + 原地蝶形运算，零第三方依赖。
 *
 * 尺寸约束：radix-2 要求宽高为 2 的幂。编辑页 maxEdge=1280 不是 2 的幂，
 * 故内部把图像缩到最近的 2 的幂（如 1024）再变换，输出缩放回原尺寸——
 * 这样既能用最高效的 radix-2，又对调用方透明。
 */
class FrequencyFilters {

    /** 频域滤波模式 */
    enum class Mode { LOW_PASS, HIGH_PASS }

    /**
     * 对图像做频域滤波。
     *
     * @param pixels 输入 ARGB 像素
     * @param width  宽
     * @param height 高
     * @param mode   低通/高通
     * @param cutoffRatio 截止半径占奈奎斯特频率的比例 ∈ (0,1]，越大保留越多高频
     * @return 滤波后的新像素数组（保色相：RGB 按新旧亮度比缩放）
     */
    fun filter(
        pixels: IntArray, width: Int, height: Int,
        mode: Mode, cutoffRatio: Float = 0.25f
    ): IntArray {
        // 缩到 2 的幂（radix-2 要求）；取 <= 原尺寸的最大 2 的幂，保证不放大
        val n = nearestPowerOfTwo(minOf(width, height)).coerceAtLeast(8)
        val work = resizeGray(pixels, width, height, n)
        val size = n * n

        // 灰度搬入复数实部
        val re = FloatArray(size)
        val im = FloatArray(size)
        for (i in 0 until size) re[i] = work[i].toFloat()

        fft2d(re, im, n, inverse = false)

        // 径向掩码（直流在 (0,0)，用环绕距离计算到原点的半径）
        val cutoff = cutoffRatio.coerceIn(0.01f, 1f) * (n / 2f)
        for (y in 0 until n) {
            for (x in 0 until n) {
                // fftshift 后的中心距离：把 (0,0) 直流视作中心
                val dx = if (x <= n / 2) x else x - n
                val dy = if (y <= n / 2) y else y - n
                val radius = hypot(dx.toFloat(), dy.toFloat())
                val pass = when (mode) {
                    Mode.LOW_PASS -> radius <= cutoff
                    Mode.HIGH_PASS -> radius >= cutoff
                }
                if (!pass) {
                    re[y * n + x] = 0f
                    im[y * n + x] = 0f
                }
            }
        }

        fft2d(re, im, n, inverse = true)

        // 取实部、除以 size 归一化（正逆变换未各自归一化，逆后统一除 N²）
        val filtered = FloatArray(size)
        for (i in 0 until size) filtered[i] = re[i] / size

        return applyLumaBack(pixels, width, height, filtered, n)
    }

    /**
     * 频谱图：把幅度谱 log 压缩后转成灰度图，直流搬中心。
     * 用于可视化"频域里低频集中在中心、高频在外围"——答辩时展示很有说服力。
     */
    fun spectrum(pixels: IntArray, width: Int, height: Int): IntArray {
        val n = nearestPowerOfTwo(minOf(width, height)).coerceAtLeast(8)
        val work = resizeGray(pixels, width, height, n)
        val size = n * n
        val re = FloatArray(size)
        val im = FloatArray(size)
        for (i in 0 until size) re[i] = work[i].toFloat()
        fft2d(re, im, n, inverse = false)

        // 找最大幅度用于归一化
        var maxMag = 1f
        val mags = FloatArray(size)
        for (i in 0 until size) {
            val m = hypot(re[i], im[i])
            mags[i] = m
            if (m > maxMag) maxMag = m
        }
        val out = IntArray(size)
        val logMax = log2(1f + maxMag)
        for (y in 0 until n) {
            for (x in 0 until n) {
                // fftshift：把 (0,0) 直流从左上角搬到中心
                val sx = (x + n / 2) % n
                val sy = (y + n / 2) % n
                val m = mags[y * n + x]
                val v = (log2(1f + m) / logMax * 255f).toInt().coerceIn(0, 255)
                out[sy * n + sx] = (0xFF000000.toInt()) or (v shl 16) or (v shl 8) or v
            }
        }
        // 频谱图尺寸就是 n×n（方形），调用方按 n 显示
        return out
    }

    /** 返回频谱图边长（配合 spectrum() 返回的方形数组） */
    fun spectrumSize(width: Int, height: Int): Int =
        nearestPowerOfTwo(minOf(width, height)).coerceAtLeast(8)

    // ══════════════════ 核心：二维 FFT（行列分离） ══════════════════

    private fun fft2d(re: FloatArray, im: FloatArray, n: Int, inverse: Boolean) {
        val rowRe = FloatArray(n)
        val rowIm = FloatArray(n)
        // 对每行
        for (y in 0 until n) {
            val off = y * n
            System.arraycopy(re, off, rowRe, 0, n)
            System.arraycopy(im, off, rowIm, 0, n)
            fft1d(rowRe, rowIm, inverse)
            System.arraycopy(rowRe, 0, re, off, n)
            System.arraycopy(rowIm, 0, im, off, n)
        }
        // 对每列
        val colRe = FloatArray(n)
        val colIm = FloatArray(n)
        for (x in 0 until n) {
            for (y in 0 until n) {
                colRe[y] = re[y * n + x]
                colIm[y] = im[y * n + x]
            }
            fft1d(colRe, colIm, inverse)
            for (y in 0 until n) {
                re[y * n + x] = colRe[y]
                im[y * n + x] = colIm[y]
            }
        }
    }

    /**
     * 一维 radix-2 Cooley-Tukey FFT（迭代版，原地蝶形）。
     * 先位反转重排，再按长度 2,4,8... 逐级蝶形合并。
     */
    private fun fft1d(re: FloatArray, im: FloatArray, inverse: Boolean) {
        val n = re.size
        // 位反转置换
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        // 逐级蝶形：len = 2,4,...,n
        var len = 2
        while (len <= n) {
            val ang = 2.0 * PI / len * if (inverse) 1 else -1
            val wLenRe = cos(ang).toFloat()
            val wLenIm = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var wRe = 1f
                var wIm = 0f
                val half = len shr 1
                for (k in 0 until half) {
                    val a = i + k
                    val b = a + half
                    val tRe = wRe * re[b] - wIm * im[b]
                    val tIm = wRe * im[b] + wIm * re[b]
                    re[b] = re[a] - tRe
                    im[b] = im[a] - tIm
                    re[a] += tRe
                    im[a] += tIm
                    // 旋转因子递推，避免每点调用 cos/sin
                    val nextRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextRe
                }
                i += len
            }
            len = len shl 1
        }
    }

    // ══════════════════ 工具 ══════════════════

    /** <= value 的最大 2 的幂 */
    private fun nearestPowerOfTwo(value: Int): Int {
        var p = 1
        while (p shl 1 <= value) p = p shl 1
        return p
    }

    /** 把原图灰度缩放到 n×n（最近邻，够频域分析用） */
    private fun resizeGray(pixels: IntArray, w: Int, h: Int, n: Int): IntArray {
        val out = IntArray(n * n)
        for (y in 0 until n) {
            val sy = (y.toFloat() * h / n).toInt().coerceIn(0, h - 1)
            for (x in 0 until n) {
                val sx = (x.toFloat() * w / n).toInt().coerceIn(0, w - 1)
                val p = pixels[sy * w + sx]
                out[y * n + x] = (299 * (p shr 16 and 0xFF) + 587 * (p shr 8 and 0xFF) + 114 * (p and 0xFF)) / 1000
            }
        }
        return out
    }

    /** 把 n×n 滤波灰度图按新旧亮度比缩放回原尺寸，保色相 */
    private fun applyLumaBack(
        src: IntArray, w: Int, h: Int, filteredN: FloatArray, n: Int
    ): IntArray {
        val out = IntArray(src.size)
        for (y in 0 until h) {
            val sy = (y.toFloat() * n / h).toInt().coerceIn(0, n - 1)
            for (x in 0 until w) {
                val sx = (x.toFloat() * n / w).toInt().coerceIn(0, n - 1)
                val p = src[y * w + x]
                val r = p shr 16 and 0xFF
                val g = p shr 8 and 0xFF
                val b = p and 0xFF
                val gy = (299 * r + 587 * g + 114 * b) / 1000
                val ny = filteredN[sy * n + sx].toInt().coerceIn(0, 255)
                val ratio = if (gy == 0) 0 else (ny shl 8) / gy
                val nr = (r * ratio shr 8).coerceIn(0, 255)
                val ng = (g * ratio shr 8).coerceIn(0, 255)
                val nb = (b * ratio shr 8).coerceIn(0, 255)
                out[y * w + x] = (p and 0xFF000000.toInt()) or (nr shl 16) or (ng shl 8) or nb
            }
        }
        return out
    }
}
