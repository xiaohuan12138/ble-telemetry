package com.pixellab.app.ui.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 标注画布：文字 / 自由涂鸦 / 马赛克 三合一。
 *
 * 设计要点：
 *   1. **坐标统一用位图坐标**。视图只负责把位图等比居中显示，触点先经
 *      `displayMatrix` 的逆矩阵映射回位图坐标再记录；绘制时统一 `concat(displayMatrix)`，
 *      于是"屏幕上看到的位置"和"导出位图里的位置"天然一致，不需要两套坐标换算。
 *   2. **马赛克不逐像素算**。进画布时把整图缩到 1/block 再最近邻放大，得到一张
 *      预计算马赛克位图；涂抹时只沿笔迹逐点 `clipPath(圆)` + `drawBitmap(马赛克图)`。
 *      比每帧对笔刷区域做真马赛克快一个数量级，而且多次涂抹重叠天然一致。
 *   3. **操作为最小撤销单元**。每次抬手把一笔压进 ops，撤销即弹出一笔，
 *      与编辑页"整图重算 + 快照栈"的哲学区分开（标注是有序叠加的，不能重算）。
 */
class AnnotateView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    enum class Mode { TEXT, DRAW, MOSAIC }

    /** 一次标注操作（撤销的最小单元） */
    private sealed class Op {
        class Draw(val pts: MutableList<PointF>, val color: Int, val width: Float) : Op()
        class Text(
            val text: String, val x: Float, val y: Float,
            val color: Int, val size: Float
        ) : Op()

        class Mosaic(val pts: MutableList<PointF>, val radius: Float) : Op()
    }

    /** 当前标注模式 */
    var mode: Mode = Mode.DRAW
        set(value) {
            field = value
            if (value == Mode.MOSAIC) ensureMosaic()   // 切进去就预计算，避免第一笔卡顿
            invalidate()
        }

    /** 涂鸦/文字颜色（马赛克不使用） */
    var inkColor: Int = android.graphics.Color.WHITE
        set(value) {
            field = value
            invalidate()
        }

    /** 文字模式下点了一下画布：把位图坐标抛给宿主弹输入框 */
    var onTextRequest: ((Float, Float) -> Unit)? = null

    private var base: Bitmap? = null

    /** 整图马赛克版本（与 base 同尺寸），懒计算 */
    private var mosaic: Bitmap? = null

    private val ops = ArrayList<Op>()

    /** 视图 ↔ 位图 的显示矩阵 */
    private val displayMatrix = Matrix()

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        // 描边一圈深色底，浅色文字压在白墙上也看得清（手机拍板书是常见场景）
        setShadowLayer(6f, 0f, 0f, 0x99000000.toInt())
    }

    private val clipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    /** 当前正在画的这一笔（抬手才提交进 ops） */
    private var strokePts: MutableList<PointF>? = null

    /** 文字模式待落字的位图坐标 */
    private var pendingX = 0f
    private var pendingY = 0f

    private val tmpPoint = FloatArray(2)
    private val invMatrix = Matrix()

    /** 挂载底图（重复调用同一张则忽略，避免重建马赛克缓存） */
    fun setBitmap(bmp: Bitmap) {
        if (base === bmp) return
        base = bmp
        mosaic?.let { if (!it.isRecycled) it.recycle() }
        mosaic = null
        ops.clear()
        updateMatrix()
        invalidate()
    }

    fun undo() {
        if (ops.isNotEmpty()) {
            ops.removeAt(ops.size - 1)
            invalidate()
        }
    }

    fun clearAll() {
        ops.clear()
        invalidate()
    }

    val canUndo: Boolean get() = ops.isNotEmpty()

    /** 把"文字输入框的返回值"落到刚才点的位置上 */
    fun commitText(text: String) {
        val b = base ?: return
        val t = text.trim()
        if (t.isEmpty()) return
        ops.add(
            Op.Text(
                t, pendingX, pendingY, inkColor,
                size = max(b.width, b.height) * 0.055f
            )
        )
        invalidate()
    }

    /** 渲染出最终位图（未做任何标注时返回原图副本） */
    fun exportBitmap(): Bitmap? {
        val b = base ?: return null
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawBitmap(b, 0f, 0f, null)
        ops.forEach { drawOp(canvas, it) }
        return out
    }

    // ───────────────────────── 绘制 ─────────────────────────

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        updateMatrix()
    }

    private fun updateMatrix() {
        val b = base ?: return
        val vw = width - paddingLeft - paddingRight
        val vh = height - paddingTop - paddingBottom
        if (vw <= 0 || vh <= 0) return
        // 等比缩放 + 居中（centerInside）
        val scale = min(vw.toFloat() / b.width, vh.toFloat() / b.height)
        displayMatrix.reset()
        displayMatrix.postScale(scale, scale)
        displayMatrix.postTranslate(
            paddingLeft + (vw - b.width * scale) / 2f,
            paddingTop + (vh - b.height * scale) / 2f
        )
    }

    override fun onDraw(canvas: Canvas) {
        val b = base ?: return
        canvas.save()
        canvas.concat(displayMatrix)
        canvas.drawBitmap(b, 0f, 0f, null)
        ops.forEach { drawOp(canvas, it) }
        // 正在画的那一笔实时预览
        strokePts?.let { drawPts(canvas, it) }
        canvas.restore()
    }

    private fun drawOp(canvas: Canvas, op: Op) {
        when (op) {
            is Op.Draw -> {
                strokePaint.color = op.color
                strokePaint.strokeWidth = op.width
                drawPts(canvas, op.pts)
            }
            is Op.Mosaic -> {
                val m = ensureMosaic() ?: return
                op.pts.forEach { p ->
                    canvas.save()
                    val path = Path().apply { addCircle(p.x, p.y, op.radius, Path.Direction.CW) }
                    canvas.clipPath(path)
                    canvas.drawBitmap(m, 0f, 0f, null)
                    canvas.restore()
                }
            }
            is Op.Text -> {
                textPaint.color = op.color
                textPaint.textSize = op.size
                canvas.drawText(op.text, op.x, op.y, textPaint)
            }
        }
    }

    /** 笔迹：单点画圆点，多点连线 */
    private fun drawPts(canvas: Canvas, pts: List<PointF>) {
        if (pts.isEmpty()) return
        if (pts.size == 1) {
            clipPaint.color = strokePaint.color
            canvas.drawCircle(pts[0].x, pts[0].y, strokePaint.strokeWidth / 2f, clipPaint)
            return
        }
        val path = Path()
        path.moveTo(pts[0].x, pts[0].y)
        for (i in 1 until pts.size) path.lineTo(pts[i].x, pts[i].y)
        canvas.drawPath(path, strokePaint)
        // 首尾补圆角，避免开放路径端点是方的
        clipPaint.color = strokePaint.color
        canvas.drawCircle(pts[0].x, pts[0].y, strokePaint.strokeWidth / 2f, clipPaint)
        canvas.drawCircle(pts.last().x, pts.last().y, strokePaint.strokeWidth / 2f, clipPaint)
    }

    // ───────────────────────── 交互 ─────────────────────────

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val b = base ?: return false
        val paintSize = max(b.width, b.height).toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (mode == Mode.TEXT) {
                    toBitmapPoint(event.x, event.y)
                    pendingX = tmpPoint[0]
                    pendingY = tmpPoint[1]
                    onTextRequest?.invoke(pendingX, pendingY)
                    return true
                }
                strokePts = mutableListOf()
                toBitmapPoint(event.x, event.y)
                strokePts?.add(PointF(tmpPoint[0], tmpPoint[1]))
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                val pts = strokePts ?: return false
                toBitmapPoint(event.x, event.y)
                // 采样抽稀：两点间距大于笔宽 1/3 才记，减少无意义点（导出时更省）
                val last = pts.last()
                val step = if (mode == Mode.MOSAIC) paintSize * 0.02f else paintSize * 0.003f
                if (hypot(tmpPoint[0] - last.x, tmpPoint[1] - last.y) >= step) {
                    pts.add(PointF(tmpPoint[0], tmpPoint[1]))
                    invalidate()
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val pts = strokePts ?: return false
                strokePts = null
                if (pts.isNotEmpty()) {
                    if (mode == Mode.MOSAIC) {
                        ops.add(Op.Mosaic(pts, radius = paintSize * 0.055f))
                    } else {
                        ops.add(
                            Op.Draw(pts, inkColor, width = paintSize * 0.008f)
                        )
                    }
                }
                invalidate()
                performClick()
            }
        }
        return true
    }

    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    /** 视图坐标 → 位图坐标（写入 tmpPoint） */
    private fun toBitmapPoint(x: Float, y: Float) {
        displayMatrix.invert(invMatrix)
        tmpPoint[0] = x
        tmpPoint[1] = y
        invMatrix.mapPoints(tmpPoint)
    }

    /** 整图马赛克：缩小到 1/block 再最近邻放大 */
    private fun ensureMosaic(): Bitmap? {
        val b = base ?: return null
        mosaic?.let { if (!it.isRecycled) return it }
        val block = max(8, min(b.width, b.height) / 48)
        val sw = max(1, b.width / block)
        val sh = max(1, b.height / block)
        val small = Bitmap.createScaledBitmap(b, sw, sh, false)
        val big = Bitmap.createScaledBitmap(small, b.width, b.height, false)
        if (small !== big) small.recycle()
        mosaic = big
        return big
    }

    /** 首次进入马赛克模式时预计算，避免第一笔卡顿 */
    fun prepareMosaic() {
        ensureMosaic()
    }
}
