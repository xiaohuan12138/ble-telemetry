package com.pixellab.app.ui.stats

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pixellab.app.PixelLabApp
import com.pixellab.app.data.db.PhotoEntity
import com.pixellab.app.image.Histogram
import com.pixellab.app.image.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 统计页状态：记录列表 + 当前选中记录的前/后统计、RGB 分通道统计与 EXIF 文本 */
data class StatsState(
    val records: List<PhotoEntity> = emptyList(),
    val beforeStats: Histogram.Stats? = null,
    val afterStats: Histogram.Stats? = null,
    val rgbStats: Histogram.RgbStats? = null,
    val exifText: String? = null,
    /** 滤镜性能排行榜：历史记录按滤镜聚合（平均耗时 + 次数），柱状图数据源 */
    val board: List<BarChartView.Row> = emptyList()
)

class StatsViewModel(private val app: PixelLabApp) : ViewModel() {

    private val _state = MutableStateFlow(StatsState())
    val state: StateFlow<StatsState> = _state.asStateFlow()

    /**
     * 持续收集历史记录流（Room Flow）：
     * 编辑页保存新记录后统计页下拉框实时刷新，不用退出重进。
     */
    fun loadRecords() {
        if (recordsJob != null) return   // 已在收集，避免重复订阅
        recordsJob = viewModelScope.launch {
            app.db.photoDao().observeAll().collect { list ->
                _state.value = _state.value.copy(records = list, board = aggregate(list))
            }
        }
    }

    /**
     * 滤镜性能聚合：历史记录按滤镜名分组 → 平均耗时 + 使用次数。
     * 只统计真实处理记录（costMs > 0），空串 filterName（纯几何变换）跳过。
     */
    private fun aggregate(list: List<PhotoEntity>): List<BarChartView.Row> {
        if (list.isEmpty()) return emptyList()
        return list.filter { it.filterName.isNotBlank() && it.costMs > 0 }
            .groupBy { it.filterName }
            .map { (name, group) ->
                BarChartView.Row(name, group.map { it.costMs }.average().toFloat(), group.size)
            }
    }

    private var recordsJob: kotlinx.coroutines.Job? = null

    /**
     * 选中一条记录：分别统计"原图"和"结果图"。
     *
     * 两个关键点：
     *   1. 解码限尺寸——源图是原始相机尺寸（4000×3000 = 48MB），直方图是统计量，
     *      缩到 480 宽结果几乎一样（ReportGenerator 也是这么做的）。不限尺寸时
     *      12MP 图峰值能到 200MB+，低端机必 OOM；
     *   2. after 图只 getPixels 一次——灰度直方图和 RGB 分布共用同一份像素数组，
     *      原来同一张图取了三遍、分配了三个全尺寸 IntArray。
     *
     * 解码是 IO/内存受限操作，统计是纯计算，两段分在不同调度器上跑。
     */
    fun select(photo: PhotoEntity) {
        viewModelScope.launch {
            // ① IO：限尺寸解码（最长边 480，实际采样后 ≤960）
            val (beforeBmp, afterBmp) = withContext(Dispatchers.IO) {
                Transformer.decodeScaled(photo.sourcePath, 480) to
                        Transformer.decodeScaled(photo.resultPath, 480)
            }
            // ② Default：单遍取像素 + 统计
            val (before, after, rgb) = withContext(Dispatchers.Default) {
                val hist = Histogram()
                val beforeStats = beforeBmp?.let { hist.compute(pixelsOf(it)) }
                // 同一个像素数组喂 compute 和 computeRgb，不再重复 getPixels
                val aPx = afterBmp?.let { pixelsOf(it) }
                val afterStats = aPx?.let { hist.compute(it) }
                val rgbStats = aPx?.let { hist.computeRgb(it) }
                Triple(beforeStats, afterStats, rgbStats)
            }
            beforeBmp?.recycle()
            afterBmp?.recycle()
            // ③ EXIF 读取很轻，顺手在 IO 上做
            val exif = withContext(Dispatchers.IO) { readExifText(photo.sourcePath) }
            _state.value = _state.value.copy(
                beforeStats = before, afterStats = after, rgbStats = rgb, exifText = exif
            )
        }
    }

    /** 取整张位图的 ARGB 像素（调用方负责控制位图尺寸） */
    private fun pixelsOf(bmp: android.graphics.Bitmap): IntArray {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return px
    }

    private fun readExifText(path: String): String? = runCatching {
        val e = androidx.exifinterface.media.ExifInterface(path)
        buildString {
            appendLine("拍摄时间: ${e.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_DATETIME) ?: "-"}")
            appendLine("相机型号: ${e.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_MODEL) ?: "-"}")
            appendLine("焦距: ${e.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_FOCAL_LENGTH) ?: "-"}")
            appendLine("光圈: ${e.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_F_NUMBER) ?: "-"}")
            appendLine("ISO: ${e.getAttribute("ISOSpeedRatings") ?: "-"}")
            appendLine("方向: ${e.getAttributeInt(androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, 1)}")
            appendLine("尺寸: ${e.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_IMAGE_WIDTH)}×${e.getAttribute(androidx.exifinterface.media.ExifInterface.TAG_IMAGE_LENGTH)}")
        }.trim()
    }.getOrNull()

    companion object {
        fun Factory(app: PixelLabApp) = object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = StatsViewModel(app) as T
        }
    }
}
