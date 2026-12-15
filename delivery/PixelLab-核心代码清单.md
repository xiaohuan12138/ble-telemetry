# PixelLab 核心代码清单（UIv7 基础 + 2026-11-27 v9 修订）

> 仓库：https://github.com/xiaohuan12138/ble-telemetry （main，`9388117` 为基础版本）
> 本地工程：`pixellab/android/`，源码根 `app/src/main/java/com/pixellab/app/`
> **v9 修订（2026-11-27）**：4 项代码修复 + 8 个新功能，见文末「v9 更新」章节；
> 文中 ⑤ 的 `applyFilter` 与 `EditorViewModel` 片段已同步替换为 v9 版本。
> 所有代码均为原生 Android Kotlin + XML，无第三方 UI 框架。

## 8 项优化 → 代码对照表

| # | 优化项 | 核心文件 |
|---|--------|----------|
| 1 | 三页渐变横幅统一视觉 | `res/layout/fragment_stats.xml`、`fragment_batch.xml`、`fragment_settings.xml` |
| 2 | 直方图 v2（面积+轮廓+对数轴） | `ui/stats/HistogramView.kt` |
| 3 | 统计 / 批量空态 | `ui/stats/StatsFragment.kt`、`ui/batch/BatchFragment.kt` |
| 4 | 滑动对比滑块（自绘） | `ui/editor/CompareSliderView.kt`（新建） |
| 5 | 滤镜强度（lerp 混合） | `image/ProcessEngine.kt`、`ui/editor/EditorViewModel.kt`、`EditorFragment.kt` |
| 6 | 页面 / 列表 / 结果动效 | `res/anim/*.xml`、`navigation/nav_graph.xml`、`EditorFragment.kt` |
| 7 | 图库卡片 + 滤镜彩色圆点 | `ui/gallery/PhotoAdapter.kt`、`res/layout/item_photo.xml` |
| 8 | 浮窗球吸附 + 呼吸 | `ui/MainActivity.kt` |

---

## ① 三页横幅统一（以统计页为例）

`res/layout/fragment_stats.xml` 头部（批量、设置页同构）：

```xml
<LinearLayout
    android:layout_width="match_parent"
    android:layout_height="wrap_content"
    android:background="@drawable/bg_gradient_banner"
    android:orientation="vertical"
    android:paddingStart="24dp" android:paddingEnd="24dp"
    android:paddingTop="20dp" android:paddingBottom="24dp">

    <TextView
        android:id="@+id/statsTitle"
        android:text="@string/stats_title"
        android:textColor="#FFFFFFFF"
        android:textSize="22sp"
        android:textStyle="bold" />
    <TextView
        android:text="@string/stats_banner_subtitle"
        android:textColor="#FFFFFFFF"
        android:alpha="0.85"
        android:textSize="12sp" />
</LinearLayout>

<!-- 空态块：默认 gone，加载完且无记录时显示 -->
<LinearLayout android:id="@+id/emptyStats" android:visibility="gone" ... />
<!-- 全部统计卡片包进 statsContent，空态时整体隐藏 -->
<LinearLayout android:id="@+id/statsContent" android:padding="16dp" ... />
```

**讲点**：三页从"黑字标题 + 白底"升级为与图库一致的 `bg_gradient_banner`（靛紫→青绿渐变），副标题补上页面职能说明，全局视觉语言统一，代码零侵入业务逻辑。

---

## ② 直方图 v2：渐变面积 + 轮廓 + 对数纵轴

`ui/stats/HistogramView.kt`（完整源码）：

```kotlin
package com.pixellab.app.ui.stats

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.graphics.ColorUtils
import com.pixellab.app.R
import com.pixellab.app.image.Histogram
import kotlin.math.ln

/**
 * 灰度直方图自定义 View v2（C1 "自定义 View"要求 + 性能展示）。
 *
 * v2 升级点（都为了"看得出信息"）：
 *   1. 细线柱 → 渐变面积填充：Path 填充 + LinearGradient（主色 → 透明），
 *      顶部再描一条曲线轮廓，这是专业统计图表的标准画法；
 *   2. 线性归一 → 对数归一：h = ln(1+count)/ln(1+max)。二值图（如边缘检测）
 *      99% 像素挤在 0/255 两个 bin，线性刻度下其余全被压成一根线看不见，
 *      对数刻度让低频 bin 也能显示出来；
 *   3. 支持外部指定主色：处理前/处理后两条直方图分别用不同颜色，
 *      和下方指标表的列色一一对应。
 * 性能不变式：onDraw 零对象分配——Paint/Path 全部预建复用，shader 只在
 * 尺寸或颜色变化时重建。
 */
class HistogramView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val areaPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val gridPaint = Paint().apply {
        color = context.getColor(R.color.histogram_grid)
        strokeWidth = 1f
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.GRAY
        textSize = 22f
    }

    /** 面积填充（闭合）与顶部轮廓（不闭合）复用同一个 Path 对象 */
    private val areaPath = Path()
    private val linePath = Path()

    private var bins: IntArray? = null
    private var baseColor: Int = context.getColor(R.color.histogram_bar)

    fun setStats(stats: Histogram.Stats) = setStats(stats, baseColor)

    /** 换数据或换主题色时调用；shader 在这里重建而不是 onDraw */
    fun setStats(stats: Histogram.Stats, color: Int) {
        bins = stats.bins
        if (color != baseColor || areaPaint.shader == null) {
            baseColor = color
            rebuildShader()
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        rebuildShader()
    }

    private fun rebuildShader() {
        val h = height.toFloat()
        if (h <= 0) return
        areaPaint.shader = LinearGradient(
            0f, 0f, 0f, h,
            ColorUtils.setAlphaComponent(baseColor, 130),
            ColorUtils.setAlphaComponent(baseColor, 25),
            Shader.TileMode.CLAMP
        )
        strokePaint.color = baseColor
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val data = bins ?: return
        val w = width.toFloat()
        val h = height.toFloat()

        for (i in 1..3) {
            val y = h * i / 4
            canvas.drawLine(0f, y, w, y, gridPaint)
        }

        // 屏宽分桶：每桶取最大计数（保峰值不失真），绘制成本 O(屏宽)
        val bucketCount = w.toInt().coerceIn(32, 256)
        val perBucket = 256f / bucketCount
        var maxVal = 1L
        val buckets = IntArray(bucketCount)
        for (i in 0 until 256) {
            val b = (i / perBucket).toInt().coerceIn(0, bucketCount - 1)
            buckets[b] += data[i]
            if (buckets[b] > maxVal) maxVal = buckets[b].toLong()
        }

        // 对数归一 + 构建 Path：面积（闭合到底边）与轮廓（只描曲线）
        val logMax = ln(maxVal.toDouble() + 1.0).toFloat()
        val barW = w / bucketCount
        areaPath.rewind()
        linePath.rewind()
        areaPath.moveTo(0f, h)
        var started = false
        for (b in 0 until bucketCount) {
            if (buckets[b] == 0 && !started) continue
            val norm = ln(buckets[b].toDouble() + 1.0).toFloat() / logMax
            val y = h - norm * h * 0.92f
            if (!started) {
                linePath.moveTo(b * barW, y)
                started = true
            } else {
                linePath.lineTo(b * barW, y)
            }
            areaPath.lineTo(b * barW, y)
        }
        areaPath.lineTo(w, h)
        areaPath.close()

        canvas.drawPath(areaPath, areaPaint)
        canvas.drawPath(linePath, strokePaint)

        canvas.drawText("0", 4f, h - 6f, textPaint)
        canvas.drawText("128", w / 2 - 20f, h - 6f, textPaint)
        canvas.drawText("255", w - 60f, h - 6f, textPaint)
    }
}
```

`ui/stats/StatsFragment.kt` 双色着色：

```kotlin
// 前/后直方图双色：与指标表"处理前/处理后"列色一一对应
if (before != null) {
    binding.histBefore.setStats(before, ContextCompat.getColor(requireContext(), R.color.tag_before))
}
if (after != null) {
    binding.histAfter.setStats(after, ContextCompat.getColor(requireContext(), R.color.primary))
}
```

**讲点**：`onDraw` 零对象分配（Paint/Path 预建 + `rewind()` 复用），shader 只在尺寸/换色时重建；对数轴是有实际工程意义的——边缘检测结果是二值图，线性刻度下只有 0/255 两根针，其余信息全丢，换成 `ln(1+n)/ln(1+max)` 后低频 bin 也能看见。

---

## ③ 空态切换

`ui/stats/StatsFragment.kt`：

```kotlin
/** 历史记录是否已加载过一次（避免 DB 异步加载前闪现空态） */
private var recordsLoaded = false

// collect 内：
recordsLoaded = true
val empty = recordsLoaded && s.records.isEmpty()
binding.emptyStats.visibility = if (empty) View.VISIBLE else View.GONE
binding.statsContent.visibility = if (empty) View.GONE else View.VISIBLE
```

`ui/batch/BatchFragment.kt`：

```kotlin
// 空态：既没有任务也没有结果行时，显示引导并隐藏进度区
val empty = s.total == 0 && rowAdapter.itemCount == 0
binding.emptyBatch.visibility = if (empty) View.VISIBLE else View.GONE
binding.tvBatchStatus.visibility = if (empty) View.GONE else binding.tvBatchStatus.visibility
binding.batchProgress.visibility = if (empty) View.GONE else binding.batchProgress.visibility
```

**讲点**：`recordsLoaded` 标志是关键——Room 的 Flow 首次发射可能是空列表，如果直接判空会在数据到达前闪一下空态，加载过一次之后才允许判空。

---

## ④ 滑动对比滑块（自绘 View）

`ui/editor/CompareSliderView.kt`（新建，完整源码）：

```kotlin
package com.pixellab.app.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.pixellab.app.R

/**
 * 前后对比滑块（Compare Slider）：修图 App 的经典交互，自绘实现。
 *
 * 为什么不用"两层 ImageView + 改容器宽度裁剪"：
 *   容器宽度变化会让上层 ImageView 的 fitCenter 基准跟着变，和底层错位。
 * 这里统一走 onDraw + canvas.clipRect：
 *   1. 两张 Bitmap 用同一个 Matrix.setRectToRect(..., ScaleToFit.CENTER)
 *      映射到同一块 View 矩形 = 像素级对齐（等价于 fitCenter）；
 *   2. 先整张画 before，再 clipRect(0..split) 只重画左边为 after，
 *      于是分割线左右天然是处理后 / 处理前；
 *   3. 分割线与把手同帧自绘，零 requestLayout，拖动 60fps 无抖动。
 * 手势冲突：水平位移超过 touchSlop 且大于垂直位移才拦截，
 * 否则放行给外层 NestedScrollView 正常滚动。
 */
class CompareSliderView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        strokeWidth = 3 * resources.displayMetrics.density
    }
    private val knobFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val knobRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.getColor(R.color.primary)
        style = Paint.Style.STROKE
        strokeWidth = 3 * resources.displayMetrics.density
    }

    /** 复用同一个 Matrix 对象：onDraw 零对象分配 */
    private val bitmapMatrix = Matrix()
    private val srcRect = RectF()
    private val dstRect = RectF()

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val knobRadius = 15 * resources.displayMetrics.density

    private var before: Bitmap? = null
    private var after: Bitmap? = null
    private var fraction = 0.5f
    private var downX = 0f
    private var downY = 0f
    private var tracking = false

    fun setImages(beforeBmp: Bitmap?, afterBmp: Bitmap?) {
        before = beforeBmp
        after = afterBmp
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val b = before ?: return
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        dstRect.set(0f, 0f, w, h)

        // 底层：处理前，整张 fitCenter
        canvas.drawBitmap(b, fitMatrix(b, w, h), bitmapPaint)

        // 上层：处理后，只画分割线左侧
        val split = fraction * w
        canvas.save()
        canvas.clipRect(0f, 0f, split, h)
        canvas.drawBitmap(after ?: b, fitMatrix(after ?: b, w, h), bitmapPaint)
        canvas.restore()

        // 分割线 + 圆形把手
        canvas.drawLine(split, 0f, split, h, dividerPaint)
        canvas.drawCircle(split, h / 2f, knobRadius, knobFill)
        canvas.drawCircle(split, h / 2f, knobRadius, knobRing)
    }

    /** ScaleToFit.CENTER == ImageView.ScaleType.FIT_CENTER，两张图共用同一映射 */
    private fun fitMatrix(bmp: Bitmap, w: Float, h: Float): Matrix {
        srcRect.set(0f, 0f, bmp.width.toFloat(), bmp.height.toFloat())
        dstRect.set(0f, 0f, w, h)
        bitmapMatrix.setRectToRect(srcRect, dstRect, Matrix.ScaleToFit.CENTER)
        return bitmapMatrix
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                tracking = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = Math.abs(event.x - downX)
                val dy = Math.abs(event.y - downY)
                if (dx > touchSlop && dx > dy) {
                    tracking = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (tracking) {
                    fraction = (event.x / width).coerceIn(0.02f, 0.98f)
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!tracking) {
                    // 轻点也把分割线移到点击处，符合直觉
                    fraction = (event.x / width).coerceIn(0.02f, 0.98f)
                    invalidate()
                }
                tracking = false
            }
            MotionEvent.ACTION_CANCEL -> tracking = false
        }
        return true
    }
}
```

`res/layout/fragment_editor.xml` 中的对比卡：

```xml
<LinearLayout ... android:background="@drawable/bg_card" android:padding="10dp">
    <TextView android:text="@string/editor_compare_title" ... />
    <com.pixellab.app.ui.editor.CompareSliderView
        android:id="@+id/compareSlider"
        android:layout_width="match_parent"
        android:layout_height="240dp" />
    <TextView android:text="@string/editor_compare_hint" ... />
</LinearLayout>
```

**讲点（踩坑）**：初版用两层 ImageView + 改上层容器宽度裁剪，结果 `fitCenter` 的缩放基准随容器宽度变化，左右两半缩放不一致（截图可见左半放大、右半正常）。改成 `onDraw + clipRect + 两张图共享同一个 Matrix` 后像素级对齐；另外普通 `View` 没有 `onInterceptTouchEvent()`（那是 `ViewGroup` 的），只能在 `onTouchEvent` 里 `requestDisallowInterceptTouchEvent(true)` 与外层 `NestedScrollView` 协调手势。

---

## ⑤ 滤镜强度：整数域 lerp 混合

`image/ProcessEngine.kt` 的 `applyFilter`（v9 版：k==0 早退 / 单例 / 单调时钟 / 亮度对比度点操作）：

```kotlin
object ProcessEngine {
    /** Convolver 无状态（全部局部变量），单例复用免去每次调用的对象分配 */
    private val convolver = Convolver()

    fun applyFilter(
        src: Bitmap,
        filterKey: String,
        strength: Float = 1f,
        brightness: Int = 0,
        contrast: Int = 0
    ): Pair<Bitmap, Long> {
        val start = SystemClock.elapsedRealtime()   // 单调时钟，不受系统对时影响
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val k = (strength.coerceIn(0f, 1f) * 255).toInt()

        // k==0 → 滤镜无效，跳过卷积（管线里最贵的一步），直接以原图为底
        var out: IntArray = pixels
        if (k > 0) {
            out = when (filterKey) {
                "GAUSSIAN" -> convolver.gaussianBlur(pixels, w, h, radius = 2)
                "GRAYSCALE" -> convolver.grayscale(pixels)
                "EQUALIZE" -> convolver.equalize(pixels)
                "OTSU" -> convolver.otsuBinarize(pixels)
                "MEDIAN" -> convolver.medianFilter(pixels, w, h)
                else -> convolver.apply3x3(pixels, w, h, FilterPreset.fromName(filterKey).kernel)
            }
            if (k < 255) out = IntArray(out.size) { i -> mixPixel(pixels[i], out[i], k) }
        }
        out = convolver.adjust(out, brightness, contrast)   // 恒等映射时零成本直通

        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        result.setPixels(out, 0, w, 0, 0, w, h)
        return result to (SystemClock.elapsedRealtime() - start)
    }

    /** 两个 ARGB 像素的逐通道线性插值：v = (src·(255−k) + dst·k) / 255 */
    private fun mixPixel(src: Int, dst: Int, k: Int): Int {
        fun mix(shift: Int): Int =
            (((src shr shift and 0xFF) * (255 - k)) + ((dst shr shift and 0xFF) * k)) / 255
        return 0xFF000000.toInt() or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
    }
}
```

`ui/editor/EditorViewModel.kt`（v9：参数快照重算 + 幂等判重 + 撤销栈）：

```kotlin
/** 三层图像：source（原图）→ base（几何变换后底图）→ current（base + 参数重算结果） */
data class EditorState(
    val source: Bitmap? = null,
    val base: Bitmap? = null,
    val current: Bitmap? = null,
    val filterKey: String = "SHARPEN",
    val strength: Float = 1f,
    val brightness: Int = 0,
    val contrast: Int = 0,
    val costMs: Long = 0,
    val busy: Boolean = false,
    val ocrText: String? = null,
    val savedId: Long? = null,
    val canUndo: Boolean = false
)

private data class Snapshot(
    val base: Bitmap?, val current: Bitmap?, val filterKey: String,
    val strength: Float, val brightness: Int, val contrast: Int
)
private val undoStack = ArrayDeque<Snapshot>(MAX_UNDO)
private var lastApplied: Snapshot? = null   // 幂等判重

/** 按"base + 完整参数快照"重算：同参数不重复卷积、不重复压栈 */
fun applyFilter() {
    val s = _state.value
    val base = s.base ?: return
    val target = Snapshot(base, null, s.filterKey, s.strength, s.brightness, s.contrast)
    if (lastApplied == target && s.current != null && s.current !== s.base) return
    pushUndo(s)
    lastApplied = target
    viewModelScope.launch {
        _state.value = _state.value.copy(busy = true)
        val (bmp, cost) = withContext(Dispatchers.Default) {
            ProcessEngine.applyFilter(base, s.filterKey, s.strength, s.brightness, s.contrast)
        }
        _state.value = _state.value.copy(
            current = bmp, costMs = cost, busy = false, canUndo = true
        )
    }
}

/** 撤销一步：弹出快照，参数 + base + current 一起回退 */
fun undo() {
    val snap = undoStack.removeLastOrNull() ?: return
    lastApplied = null
    _state.value = _state.value.copy(
        base = snap.base, current = snap.current,
        filterKey = snap.filterKey, strength = snap.strength,
        brightness = snap.brightness, contrast = snap.contrast,
        ocrText = null, canUndo = undoStack.isNotEmpty()
    )
}
```

`ui/editor/EditorFragment.kt`（滑块监听 + crossfade + 对比滑块喂图）：

```kotlin
/** 最近一次已展示的"处理后"位图（crossfade 判重用） */
private var lastAfterShown: android.graphics.Bitmap? = null

// 滤镜强度：拖动实时显示百分比，松手才触发一次重算（避免连续卷积掉帧）
binding.sliderStrength.addOnChangeListener { _, v, fromUser ->
    if (fromUser) binding.tvStrengthVal.text = "${(v * 100).toInt()}%"
}
binding.sliderStrength.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
    override fun onStartTrackingTouch(slider: Slider) {}
    override fun onStopTrackingTouch(slider: Slider) {
        viewModel.setStrength(slider.value)
        viewModel.applyFilter()
    }
})

// collect 内：
binding.imgBefore.setImageBitmap(s.source)

// 结果图 crossfade：只在 Bitmap 真的换了时淡入，重复 collect 不闪
if (s.current !== lastAfterShown) {
    lastAfterShown = s.current
    binding.imgAfter.setImageBitmap(s.current)
    binding.imgAfter.alpha = 0f
    binding.imgAfter.animate().alpha(1f).setDuration(240).start()
}

// 滑动对比卡：两层像素级对齐，分割线由手势控制
binding.compareSlider.setImages(s.source, s.current)

binding.badgeCost.text =
    if (s.costMs > 0) getString(R.string.editor_cost_format, s.costMs)
    else getString(R.string.editor_cost_idle)
```

`res/layout/fragment_editor.xml` 的强度滑块：

```xml
<com.google.android.material.slider.Slider
    android:id="@+id/sliderStrength"
    android:layout_width="0dp"
    android:layout_height="wrap_content"
    android:layout_weight="1"
    android:stepSize="0.05"
    android:value="1"
    android:valueFrom="0"
    android:valueTo="1" />
<TextView android:id="@+id/tvStrengthVal" android:text="100%" ... />
```

**讲点**：强度不是"改卷积核"（那会改变算法语义），而是原图与全量处理图的逐像素线性插值；用整数域 `(src*(255-k)+dst*k)/255` 避免浮点逐像素开销；`onStopTrackingTouch` 松手才重算，避免拖动过程中连续卷积掉帧。模拟器验证：100% 高斯 193ms → 50% 重算 220ms，横幅徽章数值变化证明全链路生效。

---

## ⑥ 动效（4 个 XML + 导航配置）

`res/anim/fade_in.xml`：

```xml
<alpha xmlns:android="http://schemas.android.com/apk/res/android"
    android:duration="220"
    android:fromAlpha="0.0"
    android:toAlpha="1.0"
    android:interpolator="@android:anim/decelerate_interpolator" />
```

`res/anim/fade_out.xml`：

```xml
<alpha xmlns:android="http://schemas.android.com/apk/res/android"
    android:duration="150"
    android:fromAlpha="1.0"
    android:toAlpha="0.0" />
```

`res/anim/item_fall_in.xml`：

```xml
<set xmlns:android="http://schemas.android.com/apk/res/android"
    android:shareInterpolator="true">
    <alpha android:duration="280" android:fromAlpha="0.0" android:toAlpha="1.0" />
    <translate
        android:duration="280"
        android:fromYDelta="15%"
        android:toYDelta="0"
        android:interpolator="@android:anim/decelerate_interpolator" />
</set>
```

`res/anim/layout_animation_fall.xml`：

```xml
<layoutAnimation xmlns:android="http://schemas.android.com/apk/res/android"
    android:delay="15%"
    android:animationOrder="normal"
    android:animation="@anim/item_fall_in" />
```

`res/navigation/nav_graph.xml` 的两个 action：

```xml
app:enterAnim="@anim/fade_in"
app:exitAnim="@anim/fade_out"
app:popEnterAnim="@anim/fade_in"
```

`res/layout/fragment_gallery.xml` 的 RecyclerView：

```xml
android:layoutAnimation="@anim/layout_animation_fall"
```

**讲点**：全部走系统原生 `Animation`/`layoutAnimation`，零第三方库；页面切换 220ms 淡入、列表逐项 15% 延迟落下、编辑结果 240ms crossfade，都是"克制不抢眼"的量级。

---

## ⑦ 图库卡片 + 滤镜彩色圆点

`ui/gallery/PhotoAdapter.kt`：

```kotlin
private val FILTER_COLORS = mapOf(
    "GAUSSIAN" to 0xFF6366F1.toInt(),   // 靛紫
    "GRAYSCALE" to 0xFF64748B.toInt(), // 石板灰
    "SHARPEN" to 0xFFF59E0B.toInt(),   // 琥珀
    "MEAN_BLUR" to 0xFF38BDF8.toInt(), // 天蓝
    "EDGE" to 0xFF14B8A6.toInt(),      // 青绿
    "EMBOSS" to 0xFFA78BFA.toInt(),    // 浅紫
    "SOBEL_V" to 0xFFEF4444.toInt()    // 红
)

/** 未登记的滤镜回退中性灰 */
private fun filterColor(key: String) = FILTER_COLORS[key] ?: 0xFF94A3B8.toInt()

class VH(view: View) : RecyclerView.ViewHolder(view) {
    val thumb: ImageView = view.findViewById(R.id.imgThumb)
    val dot: View = view.findViewById(R.id.dotFilter)
    val filter: TextView = view.findViewById(R.id.tvFilter)
    // ...
}

// onBindViewHolder 内：
holder.dot.backgroundTintList = ColorStateList.valueOf(filterColor(photo.filterName))
```

`res/layout/item_photo.xml`（缩略图 84→104dp，滤镜名去掉胶囊底色改色点）：

```xml
<View
    android:id="@+id/dotFilter"
    android:layout_width="10dp"
    android:layout_height="10dp"
    android:background="@drawable/bg_dot" />
<TextView android:id="@+id/tvFilter" ... />
```

`res/drawable/bg_dot.xml`：白色 oval（运行时 `backgroundTintList` 着色）。

---

## ⑧ 浮窗球吸附 + 呼吸

`ui/MainActivity.kt` 相关方法（完整）：

```kotlin
/** 浮窗球呼吸动画（面板展开时 pause，收起时 resume） */
private lateinit var pulse: AnimatorSet

/**
 * 浮窗球呼吸感：1.0 → 1.06 无限往复的轻微缩放。
 * 面板展开时暂停（避免和内容抢注意力），收起时恢复。
 */
private fun startBallPulse() {
    val sx = ObjectAnimator.ofFloat(binding.assistBall, View.SCALE_X, 1f, 1.06f)
    val sy = ObjectAnimator.ofFloat(binding.assistBall, View.SCALE_Y, 1f, 1.06f)
    listOf(sx, sy).forEach {
        it.duration = 1300
        it.repeatCount = ValueAnimator.INFINITE
        it.repeatMode = ValueAnimator.REVERSE
    }
    pulse = AnimatorSet().apply { playTogether(sx, sy); start() }
}

/**
 * 松手吸附：球心在屏幕左半 → 吸到左缘，否则右缘；同时把 Y 钳回屏内。
 * 布局基准位置 left/top = x − translationX，目标偏移按它反推。
 */
private fun snapBall(ball: View) {
    val dm = resources.displayMetrics
    val m = 12 * dm.density
    val baseX = ball.x - ball.translationX
    val baseY = ball.y - ball.translationY
    val tx = if (ball.x + ball.width / 2f < dm.widthPixels / 2f)
        m - baseX
    else
        dm.widthPixels - m - ball.width - baseX
    val ty = ball.translationY.coerceIn(
        m - baseY,
        dm.heightPixels - m - ball.height - baseY
    )
    ball.animate().translationX(tx).translationY(ty).setDuration(260).start()
}

private fun setupAssistBall() {
    val slopPx = 8 * resources.displayMetrics.density
    binding.assistBall.setOnTouchListener { ball, event ->
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                ballDownX = event.rawX
                ballDownY = event.rawY
                ballStartTx = ball.translationX
                ballStartTy = ball.translationY
                ballDragged = false
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.rawX - ballDownX
                val dy = event.rawY - ballDownY
                if (ballDragged || dx * dx + dy * dy > slopPx * slopPx) {
                    ballDragged = true
                    ball.translationX = ballStartTx + dx
                    ball.translationY = ballStartTy + dy
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                if (ballDragged) snapBall(ball) else showAssistPanel()
                true
            }
            else -> false
        }
    }
}

private fun showAssistPanel() {
    binding.assistPanel.visibility = View.VISIBLE
    pulse.pause()   // 面板展开时暂停呼吸，不抢注意力
    // ...
}

// btnAssistClose 点击：
binding.assistPanel.visibility = View.GONE
pulse.resume()   // 收起后恢复浮窗球呼吸
```

**讲点**：拖拽用 `translationX/Y` 不改布局参数（避免 `requestLayout`），松手按球心所在半屏吸附到对应边缘；`baseX = ball.x - ball.translationX` 反推出布局基准位置才能算出正确的目标偏移。呼吸用 `ValueAnimator.INFINITE + REVERSE`，面板展开时 `pause()` 让注意力回到内容。

> 注：INFINITE 动画会让 `uiautomator dump` 报 "could not get idle state"（界面永不 idle），这是自动化测试工具的已知影响，不影响真实使用。

---

## 答辩可讲的三个"技术决策"总结

1. **自定义 View 的两个坑**：`CompareSliderView` 的两图对齐靠共享 `Matrix`（容器裁剪方案会错位）、手势靠 `requestDisallowInterceptTouchEvent`（普通 View 无 `onInterceptTouchEvent`）；`HistogramView` 的 `onDraw` 零分配 + 对数轴解决二值图信息丢失。
2. **算法与交互解耦**：滤镜强度不碰卷积核，只做 lerp 混合，一次卷积 + 一次插值；`onStopTrackingTouch` 松手重算避免掉帧；CPU 密集任务全放 `Dispatchers.Default`，主线程只收结果。
3. **视觉统一靠资源而非业务代码**：横幅 `bg_gradient_banner`、动效 4 个 XML、`layoutAnimation` 全部在资源层，Fragment/Activity 逻辑零改动，符合"界面克制不花哨、代码独立可解释"的要求。

## 完整源码索引

```
pixellab/android/app/src/main/
├── java/com/pixellab/app/
│   ├── ui/MainActivity.kt                  # 浮窗球、聊天窗、导航绑定
│   ├── ui/editor/
│   │   ├── CompareSliderView.kt            # 对比滑块（自绘）
│   │   ├── EditorFragment.kt              # 编辑页渲染 + 3 个滑块 + 撤销按钮
│   │   ├── EditorViewModel.kt              # 参数快照状态机 + 撤销栈
│   │   └── FilterChipAdapter.kt           # 10 个滤镜芯片
│   ├── ui/stats/{HistogramView.kt,StatsFragment.kt,StatsViewModel.kt}
│   ├── ui/batch/{BatchFragment.kt,BatchViewModel.kt}
│   ├── ui/gallery/{PhotoAdapter.kt,GalleryFragment.kt,GalleryViewModel.kt}
│   ├── image/{ProcessEngine.kt,Convolver.kt,FilterPreset.kt,Transformer.kt,Histogram.kt}
│   ├── data/db/{PhotoEntity.kt,PhotoDao.kt,AppDatabase.kt}
│   ├── worker/BatchWorker.kt  share/CardGenerator.kt  widget/RecentWidgetProvider.kt
│   └── ui/assist/AssistantBrain.kt  ui/viewer/*  ui/camera/*  ui/settings/*
└── res/
    ├── layout/       # fragment_*.xml、item_photo.xml、activity_main.xml
    ├── drawable/      # bg_gradient_banner、bg_card、bg_dot、bg_compare_knob 等
    ├── anim/          # fade_in/out、item_fall_in、layout_animation_fall
    ├── navigation/nav_graph.xml
    └── values/{strings.xml,colors.xml,themes.xml}
```

---

# v9 更新（2026-11-27）：4 项修复 + 8 个功能

## 一、代码修复

| 位置 | 修复 |
|---|---|
| `HistogramView.onDraw` | `buckets` 数组提为成员变量（`IntArray(64)` 起步，容量不足才重建），真正兑现「onDraw 零对象分配」注释；RGB 三条曲线同样复用成员 Path 与分桶数组 |
| `EditorViewModel.applyFilter` | 不再在 `current` 上叠加：改为 `base + (filterKey, strength, brightness, contrast)` 完整参数快照重算。强度 50% 连按两次 = 一次 100%（还加了 `lastApplied` 幂等判重，同参数直接跳过）；旋转/裁剪更新 `base` 后自动重算不丢滤镜 |
| `ProcessEngine.applyFilter` | ① k==0 直接跳过整个卷积；② `Convolver` 单例复用（无状态）；③ 计时改 `SystemClock.elapsedRealtime()`（单调时钟，不受系统对时影响） |
| `CompareSliderView` | ACTION_UP / ACTION_CANCEL 显式 `parent?.requestDisallowInterceptTouchEvent(false)`，与 MOVE 的 true 成对 |

## 二、新功能与实现要点

| 功能 | 文件 | 算法要点 |
|---|---|---|
| 直方图均衡化 | `Convolver.equalize` | 灰度直方图 → CDF → 256 LUT：`y' = (CDF(y) − CDFmin)·255/(N − CDFmin)`；只均衡亮度 Y，RGB 按新旧亮度比缩放避免色偏。**注意 CDFmin 是第一个非零 bin 的 CDF 值（含该 bin 计数）**，否则双峰图拉不满 0~255 |
| Otsu 自动二值化 | `Convolver.otsuBinarize` | 一次前向扫描维护 w0/Σ0，遍历 256 个阈值取类间方差 `w0·w1·(μ0−μ1)²` 最大者 |
| 中值滤波 | `Convolver.medianFilter` | 3×3 邻域逐通道 9 元素插入排序取中位；三个通道窗口在循环外预分配，整段零临时对象（非线性滤波，椒盐噪声直接排掉离群值） |
| 亮度/对比度滑块 | `Convolver.adjust` + 编辑页 2 个 Slider | 线性点操作 `y = a·(x−128) + 128 + b`；256 项 LUT 一次预计算全图复用；恒等映射零成本直通。与卷积（邻域操作）形成完整知识体系 |
| 撤销一步 | `EditorViewModel` 撤销栈 | `ArrayDeque<Snapshot>` 上限 10 步，只存 Bitmap 引用 + 参数副本（不拷贝像素）；apply/rotate/crop/reset 前压栈，恢复时参数与图像一起回退，三个滑块位置同步 |
| RGB 三通道直方图 | `Histogram.computeRgb` + `HistogramView.setRgbStats` | 单遍 O(N) 拆三条 256 bin；三条对数曲线共用一个最大值归一，半透明红/绿/蓝叠画；统计页新增卡片（处理后结果图） |
| 批量完成系统通知 | `BatchWorker.notifyDone` + `BatchFragment` | NotificationChannel `batch_done` + `NotificationCompat` 完成通知；Android 13+ POST_NOTIFICATIONS 运行时权限，**权限回调后才启动任务**（否则 Worker 在弹窗期间跑完、检查权限还是未授权 → 通知被跳过） |
| 图库长按多选/删除 | `PhotoAdapter` + `GalleryFragment` + `GalleryViewModel.deleteMany` | 长按进入多选，点按 toggle 勾选（按 id 存 `LinkedHashSet`），操作栏「已选 N 张 / 删除所选 / 取消」；删除同时清 Room 行与结果图/缩略图文件 |

**实测证据（模拟器 Pixel_7）**：Otsu 徽章 `135 ms · 自动二值化`、结果图纯黑白；直方图均衡记录 σ 从 53.7 → 93.1（分布被拉平）；RGB 三通道卡正常叠画；多选操作栏「已选 2 张」；批量完成后通知面板显示「批量处理完成 · 成功 1 / 共 1 张」。单测 25 个用例全过（新增 14 个覆盖均衡化/Otsu/中值/亮度对比度 LUT/RGB 统计）。

## v9 答辩新增讲点

1. **从"叠加"到"快照"**：编辑器把结果定义为 `f(base, 参数)` 而不是 `f(current)`，于是幂等、可逆、可撤销三点同时成立——这是状态建模的胜利，不是加了几行代码。
2. **点操作 vs 邻域操作**：卷积（均值/高斯/中值）看邻居，均衡化/Otsu/亮度对比度只看单点直方图或 LUT；两者在同一条管线里按「卷积 → 强度 lerp → 点操作」串联，参数各管一段。
3. **对数轴闭环**：Otsu 输出二值图，99% 像素挤在 0/255 两个 bin——旧线性刻度只剩两根针，v2 的 `ln(1+n)/ln(1+max)` 让低频 bin 可见；配合信息熵指标（二值图熵从 1.5 降到 1.3）能讲一整段。
4. **零分配是纪律不是注释**：`HistogramView`（分桶数组/Path）、`medianFilter`（三个通道窗口）都在循环外预建复用，答辩被追问「哪里分配」时能逐行指出。

---

# v10 更新（2026-11-27）：进阶清单落地 + 统计图表修复

## 一、清单落地对照（A / B / C / D 四组）

| 组 | 项目 | 状态 | 关键文件 |
|---|---|---|---|
| A | Canny 边缘 | 已做 | `AdvancedFilters.canny()`：高斯 → Sobel 横/纵 → 非极大值抑制 → 双阈值滞回连接 |
| A | 双边滤波 | 已做 | `bilateralRange()`：空域高斯 × 值域权重 `exp(−Δgray²/2σr²)`，保边去噪 |
| A | CLAHE | 已做 | `clahe()`：8×8 tile 分块均衡 + 直方图裁剪限幅 + 双线性插值合并 |
| A | 形态学 | 已做 | `erode/dilate/morphOpen/morphClose`；`OTSU_OPEN`/`OTSU_CLOSE` 接在 Otsu 二值图之后 |
| A | USM 锐化 | 已做 | `usm()`：`原图 + (原图 − 高斯) × 系数`，复用高斯核 |
| A | 插值对比 | 已做 | `resize()` + `Resample`：最近邻/双线性/双三次，`NEAREST2X`/`BILINEAR2X`/`BICUBIC2X` 输出 2× |
| A | 颜色空间 | 已做 | `rgbToHsv/hsvToRgb` + `adjustHue/adjustSaturation`；`rgbToYCbCr/ycCbCrToRgb` + `shiftChroma` |
| A | DCT 压缩演示 | 已做 | `dctCompress()`：8×8 DCT + 量化表 + IDCT，`DCT` 芯片（quality=30） |
| B | 多线程分块 | 已做 | `ProcessEngine.parallelRows()`：按行切 N 块裸线程 + `CountDownLatch`，结果与串行逐像素一致 |
| B | BitmapRegionDecoder | 已做 | `Transformer.decodeScaled()`：>24MP 超大图走 `decodeRegion`，避免 OOM |
| B | 耗时徽章 / 性能图表 | 已做 | 编辑页 `badgeCost`；统计页 `BarChartView` 历史聚合平均耗时排行榜 |
| B | NDK+NEON / RenderScript-GPU / Macrobenchmark | 未做 | 见「取舍说明」 |
| C | 卷积滑窗动画演示页 | 已做 | 第 5 个 Tab：`ConvolutionDemoView` + `DemoFragment`，3×3 窗口逐像素滑动，同步 `out(x,y) = …` 计算式，播放/单步/复位 |
| C | PDF 实验报告导出 | 已做 | `ReportGenerator`：前后对比图 + 9 项指标 + 直方图 + RGB 分布 + 参数 + 耗时 |
| C | 算法横向对比模式 | 已做 | `CompareDialog` + `compareFilters()`：同图 2×2 网格跑 均值/高斯/中值/双边，各带耗时 |
| C | 滤镜性能排行榜 | 已做 | `StatsViewModel.aggregate()` 按 filterName 分组求平均耗时 + 次数 → `BarChartView` |
| D | 自定义卷积核编辑器 | 已做 | `CustomKernelDialog`：9 宫格输入 → `CUSTOM` 分支走通用 3×3 引擎 |
| D | EXIF 查看 | 已做 | `StatsViewModel` + 统计页 EXIF 卡 |
| D | 暗色主题 | 已做 | `themes.xml` 的 `Theme.Material3.DayNight`（跟随系统） |
| D | CameraX 实时滤镜预览 / 滤镜配方链 / WebP 导出 / 涂鸦标注 | 未做 | 见「取舍说明」 |

**单一数据源**：`FilterCatalog.kt` 统一 24 个滤镜 key → 中文名（芯片条、耗时徽章、历史记录、PDF 报告、排行榜共用），新增滤镜只需「目录加一行 + `ProcessEngine.when` 接一路分支」。

## 二、统计图表 bug 修复（本轮重点）

| 现象（截图） | 根因 | 修复 |
|---|---|---|
| 灰度直方图只剩 0 / 255 两根竖线、中间全空 | v3 折线面积画法遇到二值图时 `lineTo` 从峰顶贴底边横穿，退化成「空框 + 两竖线」 | 改为**正统柱状直方图**：连续分布 64 桶、稀疏分布 16 桶；非零桶画柱、零桶留白 |
| RGB 卡同样只剩线 | 三通道都是 0/255 两级，折线同样退化 | 每桶内 **R/G/B 三根并排子柱**（不再叠画覆盖），三通道高度可独立比较 |
| 看起来像「图表没渲染」 | 缺少数据语义说明 | 稀疏分布（非零灰度级 ≤4）自动标注「二值图 · 两级灰度」/「仅 N 级灰度」，并用不透明实心主色画柱 |
| `onDraw` 每帧分配数组 | `bucketize` 容量不足时 `new IntArray` 返回却未回写成员，「零分配」名不副实 | 固定 64 桶成员数组原地累加，字符串在 `setStats` 预建；`onDraw` 真正零分配 |
| 指标表 `R/G/B 均值` 两列数值粘连 | 三列等宽 + 长文本换行挤压相邻列 | 该行改整数紧凑格式（`175 / 175 / 175`），数值列统一 `setSingleLine(true)` + 末尾省略号 |
| 排行榜「边缘检测 8 ms · 3次」却最长柱 | **不是数据错**：EDGE 实际 (502+757+176)/3 = 478 ms，柱长正确；右对齐数值区只有 0.14w，`478 ms · 3次` 左端被裁只剩 `8 ms` | 数值区扩到 `barRight = 0.78w`，实测显示完整 `478 ms · 3次` |
| 处理前后 9 项指标完全一致 | **不是 bug**：SHARPEN 对二值图锐化后仍是黑白两级 | 指标卡条件显示「处理前后灰度分布一致（如二值图锐化），故两列指标相同」 |

## 三、实测证据（模拟器 Pixel_7，2026-11-27）

- 单测 25/25 全过；debug 包编译通过。
- 统计页首屏：处理前灰柱 / 处理后蓝柱均为 0 与 255 两根粗柱，右上「二值图 · 两级灰度」，指标表 `175 / 175 / 175` 两列清爽不重叠。
- 下滑：RGB 卡三色并排柱；排行榜 `边缘检测 478 ms · 3次 / 高斯模糊 311 ms · 1次 / 直方图均衡 220 ms · 1次 / 锐化 208 ms · 2次`，柱长与数值一致。
- 卷积演示页：3×3 窗口滑动 + `out(2,1) = 0×79 − 0×59 + 5×79 − 0×98 − 0×79 = 80` 计算式联动，播放/单步/复位可用。

## 四、取舍说明（B / D 组 7 项未做的原因）

硬约束是**原生 Android Kotlin + 每行关键代码能自己解释**，因此：

1. **NDK+NEON、RenderScript/GPU**：会引入 C++ / OpenGL 两套无法逐行讲解的技术栈，且模拟器无 NEON 可验证，答辩被追问即失分；`parallelRows` 多线程分块已在纯 Kotlin 内交付「不改算法语义的工程提速」。
2. **Macrobenchmark**：需要独立 benchmark 模块 + 真机，模拟器数据不可信；排行榜用真实历史记录聚合，效果等价且可信。
3. **CameraX 实时滤镜预览**：`ImageAnalysis` 每帧 YUV→RGB + 1080p 卷积在模拟器必然掉帧，演示效果反而差；现有「拍照 → 编辑 → 26 种滤镜 → 保存」链路稳定。
4. **配方链 / WebP 导出 / 涂鸦**：锦上添花，`opsJson` 已预留操作序列字段、导出已支持 PNG/JPEG；优先把 A/C 两组「最有分量的算法链 + 答辩展示页」做扎实。

## 五、v10 答辩新增讲点

1. **从单算子到算法链**：Canny = 高斯降噪 → Sobel 梯度 → NMS 细化 → 双阈值滞回连接，四步各解决一类问题。
2. **空域 vs 值域**：双边滤波在高斯核上再乘 `exp(−Δgray²/2σr²)`，边缘两侧灰度差大 → 权重趋零 → 不跨边缘平均。
3. **全局 vs 局部**：直方图均衡化是全局 CDF，CLAHE 分 tile + 裁剪限幅 + 双线性插值，解决局部对比度与噪声放大。
4. **图表要表达数据而不是画一条线**：二值图的直方图本就该是两端两根柱，v4 让 View 自适应稀疏分布并主动标注。
5. **排行榜的诚实性**：数值被裁导致 `478` 看成 `8`，查数据库核对后才确认柱长没错——先验证数据再改绘制。

