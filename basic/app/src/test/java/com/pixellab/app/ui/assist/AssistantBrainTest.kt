package com.pixellab.app.ui.assist

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 离线问答的关键词匹配测试。AssistantBrain 是纯 Kotlin object，无 Android 依赖，
 * 可直接跑 JVM 单测——补齐 review 指出的"测试偏科：全在 image/ 算法层"。
 *
 * 重点验证两处易错逻辑：
 *   1. 单字"核"已从卷积关键词移除，不会误命中"核心/审核/核对"；
 *   2. 命中计分改为关键词长度加权，"最长覆盖"与注释一致。
 */
class AssistantBrainTest {

    private fun answer(q: String) = AssistantBrain.answer(q)

    @Test
    fun `卷积话题正常命中`() {
        val a = answer("卷积是什么原理")
        assertTrue(a.contains("权值核"))
        assertTrue(a.contains("apply3x3"))
    }

    @Test
    fun `高斯模糊命中高斯条目而非卷积条目`() {
        val a = answer("高斯模糊的原理")
        assertTrue(a.contains("可分离卷积"))
        assertTrue(a.contains("gaussianBlur"))
    }

    @Test
    fun `核心不再误触卷积条目`() {
        // 去掉单字"核"前，"核心"会因含"核"命中卷积答案；修复后应落到默认引导
        val a = answer("核心功能是什么")
        assertFalse("核心不应被当成卷积的'核'命中", a.contains("apply3x3"))
    }

    @Test
    fun `审核不再误触卷积条目`() {
        val a = answer("审核流程")
        assertFalse("审核不应被当成卷积的'核'命中", a.contains("apply3x3"))
    }

    @Test
    fun `长度加权_多关键词命中仍稳定`() {
        // 同时命中"锐化""清晰"两条关键词，应稳定返回锐化答案
        val a = answer("锐化让照片更清晰")
        assertTrue(a.contains("拉普拉斯"))
    }

    @Test
    fun `空白问题返回问候语`() {
        assertTrue(answer("   ").contains("你好"))
    }

    @Test
    fun `无关问题返回默认引导`() {
        val a = answer("今天天气怎么样")
        assertTrue(a.contains("还没学会"))
    }
}
