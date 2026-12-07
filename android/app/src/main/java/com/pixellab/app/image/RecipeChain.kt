package com.pixellab.app.image

import android.graphics.Bitmap

/**
 * 滤镜配方链（Recipe Chain）—— 把多个滤镜步骤串成"处理管道"。
 *
 * 设计要点：
 *  - 每一步是 (filterKey, strength, brightness, contrast) 的完整参数快照，
 *    与编辑页单步滤镜共用同一套参数语义——单步能做的，链上每一步都能做；
 *  - 执行 = 逐步喂给 ProcessEngine.applyFilter：上一步输出是下一步输入，
 *    复用整条既有管线（强度混合/亮度对比度/多线程分块全都不变）；
 *  - 持久化 = 手写 JSON（值只含枚举名和数字，不含特殊字符，用正则反解析），
 *    不引第三方 JSON 库——序列化格式自己生成自己消费，格式契约由本文件独占维护。
 */
data class RecipeStep(
    val filterKey: String,
    val strength: Float,
    val brightness: Int,
    val contrast: Int
)

object RecipeChain {

    /**
     * 顺序执行配方链：src → step1 → step2 → … → 最终结果。
     * 总耗时 = 各步耗时之和（存历史记录时与单步口径一致，都是"毫秒"）。
     * 空链直接返回原图（引用相等，调用方可用 === 判断"没执行"）。
     *
     * 走 pixel 级管线（[ProcessEngine.applyFilterPixels]）而不是每步 [ProcessEngine.applyFilter]：
     * 后者每步都要 getPixels + setPixels 两次全图 memcpy 并新建一张 Bitmap，
     * 5 步链 = 10 次 5MB 拷贝 + 5 张中间大图；这里只在链首尾各转换一次。
     */
    fun apply(src: Bitmap, steps: List<RecipeStep>): Pair<Bitmap, Long> {
        if (steps.isEmpty()) return src to 0L
        val start = android.os.SystemClock.elapsedRealtime()
        val w = src.width
        val h = src.height
        var cur = ProcessEngine.PixelResult(IntArray(w * h).also {
            src.getPixels(it, 0, w, 0, 0, w, h)
        }, w, h)
        for (step in steps) {
            cur = ProcessEngine.applyFilterPixels(
                cur.pixels, cur.width, cur.height,
                step.filterKey, step.strength, step.brightness, step.contrast, null
            )
        }
        val out = Bitmap.createBitmap(cur.width, cur.height, Bitmap.Config.ARGB_8888)
        out.setPixels(cur.pixels, 0, cur.width, 0, 0, cur.width, cur.height)
        return out to (android.os.SystemClock.elapsedRealtime() - start)
    }

    /** 步骤 → JSON 数组字符串。字段 f/s/b/c 压缩命名，减小 opsJson 体积 */
    fun toJson(steps: List<RecipeStep>): String =
        steps.joinToString(",", "[", "]") {
            """{"f":"${it.filterKey}","s":${it.strength},"b":${it.brightness},"c":${it.contrast}}"""
        }

    /**
     * JSON → 步骤列表。手写正则反解析（而不是 org.json）：
     * ① 格式由 toJson 独占生成，字段顺序固定，正则足够且零依赖；
     * ② 纯 JVM 代码，单元测试不需要 Robolectric。
     */
    fun fromJson(json: String): List<RecipeStep> {
        val re = Regex("\\{\"f\":\"([A-Z_0-9]+)\",\"s\":([\\d.]+),\"b\":(-?\\d+),\"c\":(-?\\d+)\\}")
        return re.findAll(json).map { m ->
            RecipeStep(
                filterKey = m.groupValues[1],
                strength = m.groupValues[2].toFloat(),
                brightness = m.groupValues[3].toInt(),
                contrast = m.groupValues[4].toInt()
            )
        }.toList()
    }

    /** 链摘要（UI 展示）：["SHARPEN","GRAYSCALE"] → "锐化 → 灰度" */
    fun summary(steps: List<RecipeStep>): String =
        if (steps.isEmpty()) ""
        else steps.joinToString(" → ") { FilterCatalog.displayName(it.filterKey) }
}
