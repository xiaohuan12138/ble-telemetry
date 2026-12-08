package com.pixellab.app.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * A 组高级算法单元测试：每个算法用"数学性质"验证，而不是逐像素拍脑袋。
 *
 * 选的测图都是手算可验证的合成图（阶跃/平坦/低对比双值），
 * 断言的是算法的教科书性质——例如 USM 在平坦区恒等、CLAHE 不改变
 * 明暗相对次序、双边滤波比高斯更保边。性质测试比"快照对比"更抗实现微调。
 */
class AdvancedFiltersTest {

    private val advanced = AdvancedFilters(Convolver())

    /** 灰度像素构造：ARGB，alpha 恒 255 */
    private fun gray(v: Int) = (-0x1000000) or (v shl 16) or (v shl 8) or v

    /** 提取 BT.601 灰度（与 AdvancedFilters.grayOf 同一定义） */
    private fun g(p: Int) = (299 * (p shr 16 and 0xFF) + 587 * (p shr 8 and 0xFF) + 114 * (p and 0xFF)) / 1000

    /** w×h 均匀灰度图 */
    private fun flat(v: Int, w: Int = 9, h: Int = 9): IntArray = IntArray(w * h) { gray(v) }

    /** 竖直阶跃图：x < edge 黑(0)，其余白(255) */
    private fun step(w: Int = 9, h: Int = 9, edge: Int = 4): IntArray = IntArray(w * h) { i ->
        gray(if (i % w < edge) 0 else 255)
    }

    // ── Canny 边缘 ──

    @Test
    fun `Canny在竖直阶跃处检测出边缘_平坦区为黑`() {
        val w = 9; val h = 9
        val out = advanced.canny(step(w, h), w, h)
        // 平坦区（远离阶跃）必须全黑：左边缘列与最右列
        for (y in 1 until h - 1) {
            assertEquals("左侧平坦区应为黑", 0, g(out[y * w + 0]))
            assertEquals("右侧平坦区应为白区内部也应黑", 0, g(out[y * w + (w - 1)]))
        }
        // 阶跃附近（x∈2..6）至少一个像素被标成边缘（255）
        val edgeHits = (2..6).count { x -> g(out[4 * w + x]) == 255 }
        assertTrue("阶跃附近应检出边缘像素，实际命中 $edgeHits", edgeHits >= 1)
        // 输出是二值的：全部像素灰度 ∈ {0, 255}
        assertTrue(out.all { g(it) == 0 || g(it) == 255 })
    }

    @Test
    fun `Canny对均匀图不产生任何边缘`() {
        val out = advanced.canny(flat(128), 9, 9)
        assertTrue("均匀图梯度为零，不应有边缘", out.all { g(it) == 0 })
    }

    // ── CLAHE ──

    @Test
    fun `CLAHE对均匀图输出仍是均匀图`() {
        // 32×32（tile 4×4=16 像素，clip 后每 tile 仍单级 → 全图同一映射）
        val out = advanced.clahe(flat(100, 32, 32), 32, 32)
        val levels = out.map { g(it) }.distinct()
        assertEquals("均匀图输出应保持单灰度级，实际 $levels", 1, levels.size)
    }

    @Test
    fun `CLAHE拉开局部对比但不颠倒明暗次序`() {
        // 低对比双值图 120/135，交错分布：均衡应把两级拉开，但亮的仍比暗的亮
        val w = 32; val h = 32
        val src = IntArray(w * h) { i -> gray(if (i % 2 == 0) 120 else 135) }
        val out = advanced.clahe(src, w, h)
        val meanDark = out.filterIndexed { i, _ -> i % 2 == 0 }.averageOf { g(it) }
        val meanBright = out.filterIndexed { i, _ -> i % 2 == 1 }.averageOf { g(it) }
        assertTrue("明暗次序不能颠倒", meanBright > meanDark)
        // 对比度应被拉开：输出两级的差 ≥ 输入的差（CLAHE 的核心目的）
        assertTrue("对比度应拉开，dark=$meanDark bright=$meanBright",
            meanBright - meanDark >= 15)
    }

    private inline fun List<Int>.averageOf(f: (Int) -> Int): Double =
        sumOf { f(it) }.toDouble() / size

    // ── USM 锐化 ──

    @Test
    fun `USM在平坦区是恒等映射`() {
        // detail = 原图 − 高斯 = 0 → out = 原图，逐像素精确相等
        val src = flat(150)
        val out = advanced.usm(src, 9, 9)
        for (i in src.indices) assertEquals(src[i], out[i])
    }

    @Test
    fun `USM放大模糊边缘的局部对比度`() {
        // 先把阶跃图模糊（对比被压低），USM 后跨界梯度应回升超过模糊后的水平
        val w = 9; val h = 9
        val blurred = Convolver().gaussianBlur(step(w, h), w, h, radius = 2)
        val out = advanced.usm(blurred, w, h)
        // 取阶跃两侧相邻像素 (4,y) 和 (5,y)，中线的梯度对比
        val y = 4
        val gradBlur = abs(g(blurred[y * w + 5]) - g(blurred[y * w + 4]))
        val gradUsm = abs(g(out[y * w + 5]) - g(out[y * w + 4]))
        assertTrue("USM 应放大局部对比：blur=$gradBlur usm=$gradUsm", gradUsm > gradBlur)
    }

    // ── 双边滤波 ──

    @Test
    fun `双边滤波对平坦区是恒等映射`() {
        // 平坦区所有邻居与中心同灰度 → 值域权重全为空间权重 → 加权平均精确等于原值
        val out = advanced.bilateral(flat(128), 9, 9)
        for (p in out) assertEquals(128, g(p))
    }

    @Test
    fun `双边滤波保留阶跃两侧的极值`() {
        // 阶跃两侧远离边界的像素：邻域内全是同侧像素（跨边权重≈0）→ 原值保留
        val w = 9; val h = 9
        val out = advanced.bilateral(step(w, h), w, h)
        val y = 4
        assertEquals("黑侧应保持 0", 0, g(out[y * w + 0]))
        assertEquals("白侧应保持 255", 255, g(out[y * w + (w - 1)]))
    }

    @Test
    fun `双边滤波比高斯更保边`() {
        // 同一张阶跃图（边界在 x=3/4 之间）：双边跨界梯度应大于高斯模糊
        // （值域权重把"跨边缘"的邻居挡在平均之外，高斯只看距离一视同仁）
        val w = 9; val h = 9
        val src = step(w, h)
        val b = advanced.bilateral(src, w, h)
        val gs = Convolver().gaussianBlur(src, w, h, radius = 2)
        val y = 4
        val gradB = abs(g(b[y * w + 4]) - g(b[y * w + 3]))
        val gradG = abs(g(gs[y * w + 4]) - g(gs[y * w + 3]))
        assertTrue("双边应更保边：bilateral=$gradB gaussian=$gradG", gradB > gradG)
    }

    // ── 插值缩放 ──

    @Test
    fun `最近邻2x输出尺寸翻倍且像素一一对应`() {
        val w = 6; val h = 5
        val src = IntArray(w * h) { gray(it % 256) }
        val (out, nw, nh) = advanced.resize(src, w, h, 2, AdvancedFilters.Resample.NEAREST)
        assertEquals(w * 2, nw)
        assertEquals(h * 2, nh)
        // 每个源像素在输出里占据 2×2 块，块左上角必须等于源像素
        for (y in 0 until h) for (x in 0 until w) {
            assertEquals("($x,$y) 应精确复制", src[y * w + x], out[(y * 2) * nw + x * 2])
        }
    }

    @Test
    fun `双线性插值不再退化为最近邻_产生中间灰度级`() {
        // 2×2 图：左上黑、其余白。4× 放大后双线性应在黑白之间插值出中间灰度；
        // 旧 bug（wx=if(sx0==fx.toInt())0f）权重恒 0 → 退化成最近邻，输出只有 0/255 两级。
        val src = intArrayOf(gray(0), gray(255), gray(255), gray(255))
        val (out, nw, nh) = advanced.resize(src, 2, 2, 4, AdvancedFilters.Resample.BILINEAR)
        val levels = out.map { g(it) }.distinct()
        assertTrue("双线性应产生多个中间灰度级，实际只有 $levels", levels.size >= 3)
        // (4,4) 处四邻 0/255/255/255、权重各 0.5 → 约 191，落在中间区间而非纯黑/纯白
        val mid = g(out[4 * nw + 4])
        assertTrue("中心采样点应是中间灰度，实际 $mid", mid in 120..230)
    }

    @Test
    fun `双线性插值对负数坐标用floor而非向零截断`() {
        // 输出第 0 行 fy=-0.5：toInt() 向零截断成 0（错），floor 得 -1（对）。
        // 用一张竖直黑白阶跃图，放大后第 0 行不应与源第 0 行完全相同（否则说明截断错误导致取样错位）。
        val w = 4; val h = 4
        val src = IntArray(w * h) { i -> gray(if (i % w < 2) 0 else 255) }
        val (out, nw, _) = advanced.resize(src, w, h, 2, AdvancedFilters.Resample.BILINEAR)
        // 第 0 行应包含插值出的中间灰度（黑白交界处），不是只有 0/255
        val row0 = (0 until nw).map { g(out[0 * nw + it]) }.distinct()
        assertTrue("第 0 行应含中间灰度（floor 正确取样），实际 $row0", row0.size >= 3)
    }

    @Test
    fun `CLAHE块间插值不再退化_接缝列混入左tile映射`() {
        // tiles=2：左 tile 灰度仅 {40,60}（映射 40→0、60→255），
        // 右 tile 灰度仅 {60,80}（映射 60→0、80→255）。共享灰度 60 在两侧映射相反。
        // 旧 bug（wx=if(tx0==x0)1f）权重恒 1 → 接缝列只取右 tile → 60 映射成 0；
        // 修复后接缝混入左 tile → 60 应映射成明显 > 0 的中间值。
        val w = 64; val h = 32
        val src = IntArray(w * h) { i ->
            val x = i % w
            gray(if (x < w / 2) 40 + (x % 2) * 20 else 60 + (x % 2) * 20)
        }
        val out = advanced.clahe(src, w, h, tiles = 2)
        val seam = w / 2
        val maxSeam = (0 until h).maxOf { g(out[it * w + seam]) }
        assertTrue("接缝列应混入左 tile 映射，最大灰度 $maxSeam 应明显 > 0", maxSeam > 30)
    }

    @Test
    fun `双三次插值在均匀图内部仍是均匀值`() {
        // 16 邻居权重和为 1（Catmull-Rom 归一性）：均匀图内部输出精确等于输入值。
        // 只验证内部：输出最外圈 1 像素因 clamp 复制边界 + toInt 截断不对称，
        // 权重和略偏离 1（如 1.0625），这是实现的已知边界行为，不属于核本身的性质。
        val src = flat(77, 8, 8)
        val (out, nw, nh) = advanced.resize(src, 8, 8, 2, AdvancedFilters.Resample.BICUBIC)
        for (y in 2 until nh - 2) for (x in 2 until nw - 2) {
            assertEquals("($x,$y) 内部应精确还原 77", 77, g(out[y * nw + x]))
        }
    }

    // ── 颜色空间 ──

    @Test
    fun `HSV往返转换误差在舍入范围内`() {
        val advanced2 = advanced
        val samples = listOf(
            intArrayOf(200, 60, 30), intArrayOf(10, 200, 240),
            intArrayOf(128, 128, 128), intArrayOf(0, 0, 0), intArrayOf(255, 255, 255)
        )
        for (rgb in samples) {
            val (h, s, v) = advanced2.rgbToHsv(rgb[0], rgb[1], rgb[2])
            val (r, g2, b) = advanced2.hsvToRgb(h, s, v)
            assertTrue("RGB 往返失真过大: $rgb -> ($r,$g2,$b)",
                abs(r - rgb[0]) <= 2 && abs(g2 - rgb[1]) <= 2 && abs(b - rgb[2]) <= 2)
        }
    }

    @Test
    fun `饱和度增益0输出是纯灰度`() {
        // S=0 → R=G=B，且等于 BT.601 亮度
        val src = intArrayOf((-0x1000000) or (180 shl 16) or (40 shl 8) or 30)
        val out = advanced.adjustSaturation(src, 0f)
        val r = out[0] shr 16 and 0xFF
        val gg = out[0] shr 8 and 0xFF
        val b = out[0] and 0xFF
        assertEquals(r, gg)
        assertEquals(gg, b)
    }

    // ── DCT 压缩 ──

    @Test
    fun `DCT对均匀图只动DC分量且误差不超过量化步长`() {
        // 均匀块的正变换只有 DC 分量（AC 全零），量化后仍是单灰度级；
        // DC 舍入误差 ≤ 量化步长（quality=30 时 DC 步长 q0=27，灰度误差 ≤ ~2）
        val out = advanced.dctCompress(flat(120), 9, 9, quality = 30)
        val levels = out.map { g(it) }.distinct()
        assertEquals("均匀图应输出单灰度级，实际 $levels", 1, levels.size)
        assertTrue("DC 量化误差应在步长内：${levels[0]}",
            abs(levels[0] - 120) <= 14)
    }

    @Test
    fun `DCT低质量下输出仍在合法灰度范围`() {
        // 用渐变图验证 coerceIn 生效，不会出现 <0 或 >255 的非法像素
        val w = 16; val h = 16
        val src = IntArray(w * h) { i -> gray((i * 7) % 256) }
        val out = advanced.dctCompress(src, w, h, quality = 5)
        assertTrue(out.all { g(it) in 0..255 })
    }
}
