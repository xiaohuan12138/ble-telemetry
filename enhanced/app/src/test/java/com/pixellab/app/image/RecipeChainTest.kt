package com.pixellab.app.image

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 配方链 JSON 序列化往返测试：toJson → fromJson 必须无损还原每一步参数。
 * （RecipeChain.apply 依赖 android.graphics.Bitmap，JVM 单测跑不了；
 *   序列化是纯字符串操作，正是它被设计成不依赖 Android 类的原因。）
 */
class RecipeChainTest {

    @Test
    fun `JSON往返无损还原全部步骤参数`() {
        val steps = listOf(
            RecipeStep("SHARPEN", 0.8f, 10, 20),
            RecipeStep("CANNY", 1.0f, 0, 0),
            RecipeStep("GAUSSIAN", 0.5f, -30, 100)
        )
        val json = RecipeChain.toJson(steps)
        val back = RecipeChain.fromJson(json)
        assertEquals(steps.size, back.size)
        for (i in steps.indices) {
            assertEquals(steps[i].filterKey, back[i].filterKey)
            assertEquals(steps[i].strength, back[i].strength, 1e-6f)
            assertEquals(steps[i].brightness, back[i].brightness)
            assertEquals(steps[i].contrast, back[i].contrast)
        }
    }

    @Test
    fun `空链序列化为空数组`() {
        assertEquals("[]", RecipeChain.toJson(emptyList()))
        assertEquals(0, RecipeChain.fromJson("[]").size)
    }

    @Test
    fun `摘要用中文滤镜名并用箭头连接`() {
        val s = listOf(RecipeStep("SHARPEN", 1f, 0, 0), RecipeStep("GRAYSCALE", 1f, 0, 0))
        assertEquals("锐化 → 灰度", RecipeChain.summary(s))
    }
}
