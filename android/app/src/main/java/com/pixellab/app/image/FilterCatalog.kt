package com.pixellab.app.image

/**
 * 滤镜目录（Filter Catalog）
 *
 * 编辑页芯片条与"算法对比模式"共用的单一数据源：
 *   - chips：完整滤镜清单（卷积预设 → Convolver 专门实现 → A 组高级算法）；
 *   - displayName：key → 中文名（芯片、耗时徽章、历史记录、PDF 报告统一用它）。
 *
 * 新增滤镜只需要在这里加一行 + 在 ProcessEngine.applyFilter 的 when 里接一路分支。
 */
object FilterCatalog {

    /** 芯片条数据项（沿用 UI 层的 FilterChip 结构，这里放 key + 中文名） */
    data class Item(val key: String, val label: String)

    /** 完整滤镜清单（顺序即芯片条顺序） */
    val chips: List<Item> = listOf(
        // —— 经典卷积预设（FilterPreset 枚举）——
        Item("SHARPEN", "锐化"),
        Item("MEAN_BLUR", "均值模糊"),
        Item("GAUSSIAN", "高斯模糊"),
        Item("MEDIAN", "中值滤波"),
        Item("EDGE", "边缘检测"),
        Item("SOBEL_V", "垂直边缘"),
        Item("EMBOSS", "浮雕"),
        // —— 基础点操作 ——
        Item("GRAYSCALE", "灰度"),
        Item("EQUALIZE", "直方图均衡"),
        Item("OTSU", "自动二值化"),
        // —— A 组硬核算法 ——
        Item("CANNY", "Canny 边缘"),
        Item("BILATERAL", "双边滤波"),
        Item("CLAHE", "CLAHE 增强"),
        Item("OTSU_OPEN", "二值开运算"),
        Item("OTSU_CLOSE", "二值闭运算"),
        Item("USM", "USM 锐化"),
        Item("HUE_ROT", "色相旋转"),
        Item("SAT_BOOST", "饱和增强"),
        Item("CHROMA_SHIFT", "色度偏移"),
        Item("DCT", "DCT 压缩"),
        // —— 插值对比（输出尺寸变为 2×）——
        Item("NEAREST2X", "最近邻放大"),
        Item("BILINEAR2X", "双线性放大"),
        Item("BICUBIC2X", "双三次放大"),
        // —— 自定义卷积核（点击弹出 9 宫格输入对话框）——
        Item("CUSTOM", "自定义核")
    )

    /**
     * key → 中文名。
     * 直接查 chips 表；查不到就原样返回 key——不要回退到 FilterPreset.fromName，
     * 那个函数对未知 key 会默认返回 SHARPEN，会让卡片/历史把"Canny"写成"锐化"。
     */
    fun displayName(key: String?): String {
        if (key == null) return "--"
        return chips.firstOrNull { it.key == key }?.label ?: key
    }

    /** 算法横向对比模式的参与者（同一张图跑四个滤波，看效果和耗时差异） */
    val compareKeys: List<String> = listOf("MEAN_BLUR", "GAUSSIAN", "MEDIAN", "BILATERAL")

    // ══════ 展示属性单一数据源：图库色标从 PhotoAdapter 收拢到这里， ══════
    // ══════ 新加滤镜只需要在 chips 加一行 + colorOf 加一个色值         ══════

    /** 滤镜 → 色标颜色（图库列表色点，靛紫系主题 + 各滤镜一个区分色） */
    private val FILTER_COLORS = mapOf(
        "SHARPEN" to 0xFFF59E0B.toInt(),
        "MEAN_BLUR" to 0xFF38BDF8.toInt(),
        "GAUSSIAN" to 0xFF6366F1.toInt(),
        "MEDIAN" to 0xFFF97316.toInt(),
        "EDGE" to 0xFF14B8A6.toInt(),
        "SOBEL_V" to 0xFFEF4444.toInt(),
        "EMBOSS" to 0xFFA78BFA.toInt(),
        "GRAYSCALE" to 0xFF64748B.toInt(),
        "EQUALIZE" to 0xFF10B981.toInt(),
        "OTSU" to 0xFF0EA5E9.toInt(),
        // A 组高级算法：每个都给独立色，避免图库里 14 种滤镜全是同一个灰点
        "CANNY" to 0xFFDC2626.toInt(),
        "BILATERAL" to 0xFF8B5CF6.toInt(),
        "CLAHE" to 0xFF059669.toInt(),
        "OTSU_OPEN" to 0xFF0891B2.toInt(),
        "OTSU_CLOSE" to 0xFF0D9488.toInt(),
        "USM" to 0xFFEA580C.toInt(),
        "HUE_ROT" to 0xFFDB2777.toInt(),
        "SAT_BOOST" to 0xFFE11D48.toInt(),
        "CHROMA_SHIFT" to 0xFF7C3AED.toInt(),
        "DCT" to 0xFF475569.toInt(),
        "NEAREST2X" to 0xFF65A30D.toInt(),
        "BILINEAR2X" to 0xFF84CC16.toInt(),
        "BICUBIC2X" to 0xFF22C55E.toInt(),
        "CUSTOM" to 0xFF94A3B8.toInt()
    )

    /** 色标查询：未登记的滤镜回退中性灰 */
    fun colorOf(key: String): Int = FILTER_COLORS[key] ?: 0xFF94A3B8.toInt()
}
