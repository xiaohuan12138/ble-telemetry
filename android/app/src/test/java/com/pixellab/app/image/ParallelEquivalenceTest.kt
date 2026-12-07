package com.pixellab.app.image

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * 并行正确性测试（"串行 == 并行"性质测试）。
 *
 * 这是 ProcessEngine.parallelSplit 这套分块并行方案的最强论据：
 * 工程优化的前提是"不改语义"，那就用测试把它锁住——
 * 同一输入，串行整图算一遍、分块并行算一遍，逐元素必须完全相同。
 *
 * 覆盖：3×3 卷积（多种核）、中值滤波、DCT（并行化后确定性）。
 * 另外锁住 parallelSplit 的失败语义：分块异常必须能传回调用方。
 */
class ParallelEquivalenceTest {

    private val convolver = Convolver()

    /** 随机图（固定种子，可复现）。默认 96×256：行数 ≥128，真正走 parallelSplit 的并行分支 */
    private fun randomImage(w: Int = 96, h: Int = 256): IntArray {
        val rnd = Random(42)
        return IntArray(w * h) {
            (-0x1000000) or (rnd.nextInt(256) shl 16) or (rnd.nextInt(256) shl 8) or rnd.nextInt(256)
        }
    }

    @Test
    fun `3x3 卷积分块并行与串行逐元素一致`() {
        val w = 96
        val h = 256
        val src = randomImage(w, h)
        val kernels = listOf(
            FilterPreset.MEAN_BLUR.kernel,
            FilterPreset.SHARPEN.kernel,
            FilterPreset.EDGE.kernel,
            FilterPreset.EMBOSS.kernel
        )
        for (kernel in kernels) {
            val serial = convolver.apply3x3(src, w, h, kernel)
            val parallel = IntArray(src.size)
            // 256 行 / 默认线程数 未必整除，恰好验证"最后一块不满"也不丢行
            ProcessEngine.parallelSplit(h) { y0, y1 ->
                convolver.apply3x3Range(src, parallel, w, h, y0, y1, kernel)
            }
            assertArrayEquals("核 ${kernel.toList()} 分块结果应与串行一致", serial, parallel)
        }
    }

    @Test
    fun `中值滤波分块并行与串行逐元素一致`() {
        val w = 96
        val h = 256
        val src = randomImage(w, h)
        val serial = convolver.medianFilter(src, w, h)
        val parallel = IntArray(src.size)
        ProcessEngine.parallelSplit(h) { y0, y1 ->
            convolver.medianFilterRange(src, parallel, w, h, y0, y1)
        }
        assertArrayEquals(serial, parallel)
    }

    @Test
    fun `高斯模糊分块并行与串行逐元素一致`() {
        val w = 96
        val h = 256
        val src = randomImage(w, h)
        val serial = convolver.gaussianBlur(src, w, h, 2)
        // 并行版：两趟各自分块（水平按行、垂直按列），与 ProcessEngine 内部走法一致
        val k = convolver.gaussianKernel(2)
        val tmp = IntArray(src.size)
        val out = IntArray(src.size)
        ProcessEngine.parallelSplit(h) { y0, y1 ->
            convolver.horizontalPassRange(src, tmp, w, h, k, 2, y0, y1)
        }
        ProcessEngine.parallelSplit(w) { x0, x1 ->
            convolver.verticalPassRangeX(tmp, out, w, h, k, 2, x0, x1)
        }
        assertArrayEquals(serial, out)
    }

    @Test
    fun `DCT 并行结果与执行次数无关且块行覆盖完整`() {
        // 高度 1040 → 130 个块行（> 128），真正走并行路径
        val w = 24
        val h = 1040
        val src = randomImage(w, h)
        val advanced = AdvancedFilters(convolver)
        val a = advanced.dctCompress(src, w, h, quality = 30)
        val b = advanced.dctCompress(src, w, h, quality = 30)
        assertArrayEquals("并行 DCT 必须是确定性的（分块顺序不影响结果）", a, b)
        // 每个像素都应被写过：alpha 必须保留为 255（未写到的位置是 0 → alpha=0）
        for (i in a.indices) {
            assertTrue("第 $i 个像素未被写回", (a[i] ushr 24) == 255)
        }
    }

    @Test
    fun `分块异常必须传回调用方`() {
        var caught: Throwable? = null
        try {
            // 1024 行 → 走并行路径，第 2 块立即抛异常
            ProcessEngine.parallelSplit(1024) { s, _ ->
                if (s >= 256) throw IllegalStateException("模拟分块失败")
            }
        } catch (t: Throwable) {
            caught = t
        }
        assertTrue("分块异常被吞掉了，调用方会拿到半张黑图", caught is IllegalStateException)
        assertEquals("模拟分块失败", caught?.message)
    }

    @Test
    fun `小任务串行执行仍覆盖完整区间`() {
        val visited = java.util.Collections.synchronizedList(mutableListOf<Int>())
        ProcessEngine.parallelSplit(64) { s, e ->
            for (i in s until e) visited.add(i)
        }
        assertEquals((0 until 64).toList(), visited.toList())
    }
}
