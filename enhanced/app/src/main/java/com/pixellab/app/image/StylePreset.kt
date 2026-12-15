package com.pixellab.app.image

/**
 * 参数风格预设（Style Preset）—— "一键成片"的常用组合。
 *
 * 单个滤镜强度之外，真实修图往往要"滤镜 + 强度 + 亮度 + 对比度"成套调。
 * 把这些组合固化成预设，用户点一下就得到协调的整体观感；
 * 与配方链形成两级复用：预设=单步成套参数，配方链=多步串联。
 * 每个预设只引用已注册的滤镜 key，应用时复用同一条渲染管线。
 */
object StylePreset {

    data class Preset(
        val name: String,
        val filterKey: String,
        val strength: Float,
        val brightness: Int,
        val contrast: Int
    )

    /** 内置风格（顺序即对话框顺序） */
    val presets: List<Preset> = listOf(
        // 对比度下限是 0（滑块 valueFrom=0），预设不能给负值
        Preset("人像柔光", "BILATERAL", 0.85f, 8, 0),
        Preset("风景通透", "CLAHE", 1f, 5, 14),
        Preset("黑白胶片", "GRAYSCALE", 1f, 0, 22),
        Preset("复古暖调", "CHROMA_SHIFT", 0.7f, 6, 8),
        Preset("锐利细节", "USM", 0.9f, 0, 12),
        Preset("低质压缩感", "DCT", 0.6f, 2, 6)
    )
}
