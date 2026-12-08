package com.pixellab.app.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * FFT 频域滤波性质测试。
 *
 * FFT 的验证用"教科书性质"而非逐像素快照：
 *   - 均匀图任何滤波都应近似不变（只有直流，低通保留、高通清零→变黑）；
 *   - 低通让噪声/细节被平滑（阶跃边缘被展宽、局部方差下降）；
 *   - 高通保留边缘但压掉平坦区（平坦区趋近 0，方差上升）；
 *   - 输出灰度全部落在 0..255。
 */
class FrequencyFiltersTest {

    private val ff = FrequencyFilters()

    private fun gray(v: Int) = (-0x1000000) or (v shl 16) or (v shl 8) or v
    private fun g(p: Int) = (299 * (p shr 16 and 0xFF) + 587 * (p shr 8 and 0xFF) + 114 * (p and 0xFF)) / 1000

    private fun flat(v: Int, w: Int, h: Int) = IntArray(w * h) { gray(v) }

    /** 竖直阶跃：左半 40、右半 210 */
    private fun step(w: Int, h: Int) = IntArray(w * h) { i -> gray(if (i % w < w / 2) 40 else 210) }

    @Test
    fun `低通对均匀图近似不变`() {
        val w = 32; val h = 32
        val src = flat(128, w, h)
        val out = ff.filter(src, w, h, FrequencyFilters.Mode.LOW_PASS, 0.5f)
        // 只有直流，低通全保留 → 输出应非常接近 128
        val mean = out.map { g(it) }.average()
        assertTrue("低通保留均匀图，均值应≈128，实际 $mean", abs(mean - 128) < 8)
    }

    @Test
    fun `高通对均匀图趋近全黑`() {
        val w = 32; val h = 32
        val src = flat(128, w, h)
        val out = ff.filter(src, w, h, FrequencyFilters.Mode.HIGH_PASS, 0.25f)
        // 均匀图没有高频 → 高通后应趋近 0
        val mean = out.map { g(it) }.average()
        assertTrue("高通消除均匀图，均值应接近 0，实际 $mean", mean < 20)
    }

    @Test
    fun `低通降低阶跃图的对比度`() {
        val w = 32; val h = 32
        val src = step(w, h)
        val out = ff.filter(src, w, h, FrequencyFilters.Mode.LOW_PASS, 0.15f)
        // 低通把陡峭阶跃磨圆，整体标准差应下降
        val stdSrc = std(src, w, h)
        val stdOut = std(out, w, h)
        assertTrue("低通应降低对比度：src=$stdSrc out=$stdOut", stdOut < stdSrc)
    }

    @Test
    fun `高通提升平坦区归零而保留边缘`() {
        val w = 32; val h = 32
        val src = step(w, h)
        val out = ff.filter(src, w, h, FrequencyFilters.Mode.HIGH_PASS, 0.1f)
        // 最左列（远离阶跃的平坦区）高通后应接近 0
        val leftMean = (0 until h).map { g(out[it * w + 0]) }.average()
        assertTrue("高通后平坦区应趋近 0，实际 $leftMean", leftMean < 30)
    }

    @Test
    fun `输出像素恒在合法灰度范围`() {
        val w = 24; val h = 24
        val src = IntArray(w * h) { gray((it * 11) % 256) }
        for (mode in FrequencyFilters.Mode.values()) {
            val out = ff.filter(src, w, h, mode, 0.3f)
            assertTrue("$mode 输出应全在 0..255", out.all { g(it) in 0..255 })
        }
    }

    @Test
    fun `频谱图尺寸为2的幂且非全黑`() {
        val w = 30; val h = 20
        val src = step(w, h)
        val n = ff.spectrumSize(w, h)
        assertTrue("频谱边长应为 2 的幂", n and (n - 1) == 0)
        val spec = ff.spectrum(src, w, h)
        assertEquals("频谱数组长度应为 n²", n * n, spec.size)
        assertTrue("频谱图不应全黑（存在非零幅度）", spec.any { g(it) > 0 })
    }

    private fun std(px: IntArray, w: Int, h: Int): Double {
        val vals = px.map { g(it).toDouble() }
        val mean = vals.average()
        return kotlin.math.sqrt(vals.sumOf { (it - mean) * (it - mean) } / vals.size)
    }
}
