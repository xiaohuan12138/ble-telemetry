package com.pixellab.app.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * 直方图匹配（风格迁移）性质测试。
 *
 * 核心断言不是逐像素快照，而是"分布形状"：
 *   - 把源图匹配到自身 → 应近似恒等（CDF 相同，LUT 近似 y=x）；
 *   - 匹配到"全亮"参考 → 输出整体变亮；
 *   - 匹配到"全暗"参考 → 输出整体变暗；
 *   - alpha 必须保留。
 */
class HistogramTest {

    private val hist = Histogram()

    private fun gray(v: Int) = (-0x1000000) or (v shl 16) or (v shl 8) or v
    private fun g(p: Int) = (299 * (p shr 16 and 0xFF) + 587 * (p shr 8 and 0xFF) + 114 * (p and 0xFF)) / 1000

    @Test
    fun `CDF末位恒为1_单调不减`() {
        val bins = IntArray(256).also { b -> b[100] = 5; b[200] = 5 }
        val cdf = hist.cdf(bins)
        assertTrue("CDF 必须单调不减", (1..255).all { cdf[it] >= cdf[it - 1] })
        assertEquals("末位应为 1", 1f, cdf[255], 1e-5f)
    }

    @Test
    fun `空直方图CDF全零不崩溃`() {
        val cdf = hist.cdf(IntArray(256))
        assertTrue("空图 CDF 应全 0", cdf.all { it == 0f })
    }

    @Test
    fun `匹配到自身近似恒等`() {
        // 一张连续渐变的源图，用它自己作参考 → LUT 近似 y=x，输出灰度应基本不变
        val w = 32; val h = 32
        val src = IntArray(w * h) { gray(it * 255 / (w * h - 1)) }
        val out = hist.matchHistogram(src, src)
        var maxDiff = 0
        for (i in src.indices) maxDiff = maxOf(maxDiff, abs(g(out[i]) - g(src[i])))
        assertTrue("匹配自身应近似恒等，最大偏差 $maxDiff", maxDiff <= 12)
    }

    @Test
    fun `匹配到全亮参考_整体变亮`() {
        // 源图集中在中间灰度；参考图全是亮部 → 输出均值应上升
        val src = IntArray(64) { gray(120 + (it % 8)) }            // ~120-127
        val ref = IntArray(64) { gray(200 + (it % 16)) }           // ~200-215
        val out = hist.matchHistogram(src, ref)
        val meanSrc = src.map { g(it) }.average()
        val meanOut = out.map { g(it) }.average()
        assertTrue("匹配亮参考后均值应上升：src=$meanSrc out=$meanOut", meanOut > meanSrc + 20)
    }

    @Test
    fun `匹配到全暗参考_整体变暗`() {
        val src = IntArray(64) { gray(150 + (it % 16)) }
        val ref = IntArray(64) { gray(20 + (it % 16)) }
        val out = hist.matchHistogram(src, ref)
        val meanSrc = src.map { g(it) }.average()
        val meanOut = out.map { g(it) }.average()
        assertTrue("匹配暗参考后均值应下降：src=$meanSrc out=$meanOut", meanOut < meanSrc - 20)
    }

    @Test
    fun `匹配保留alpha通道`() {
        val src = IntArray(16) { i -> (0x80000000.toInt()) or (100 shl 16) or (100 shl 8) or 100 + i }
        val ref = IntArray(16) { gray(200) }
        val out = hist.matchHistogram(src, ref)
        assertTrue("alpha 应全保留为 0x80", out.all { (it ushr 24) == 0x80 })
    }
}
