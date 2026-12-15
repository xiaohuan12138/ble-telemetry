package com.pixellab.app.share

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.pixellab.app.data.db.PhotoEntity
import com.pixellab.app.image.FilterCatalog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 批量处理报告（A4 多页 PDF）。
 *
 * 与单图报告（[ReportGenerator]）的分工：
 *   - 单图报告讲"这张图发生了什么"——前后对照图 + 直方图偏移 + 参数；
 *   - 批量报告讲"这一批整体如何"——汇总指标 + 逐条清单 + 分页。
 * 两者共用同一套画布绘制风格（页边距 / 主色 / 字体层级），视觉上像同一份文档。
 *
 * 分页策略：先算好每页可容纳行数，写满一页就 startPage 开新页并重画表头，
 * 这样 30 张图的批量报告仍然可读（不会挤成一页密密麻麻）。
 */
object BatchReportGenerator {

    private const val PAGE_W = 595
    private const val PAGE_H = 842
    private const val MARGIN = 40f
    private const val ROW_H = 22f

    private val indigo = Color.parseColor("#303F9F")
    private val grayText = Color.parseColor("#555555")
    private val lineColor = Color.parseColor("#DDDDDD")
    private val zebra = Color.parseColor("#F7F8FC")

    private val timeFmt = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)

    /**
     * 生成 PDF 并调起系统分享。
     * @param records 按时间倒序（DAO 已排序），最多取前 60 条以控制篇幅
     */
    fun share(context: Context, records: List<PhotoEntity>) {
        if (records.isEmpty()) return
        val file = generate(context, records.take(60))
        ReportGenerator.share(context, file)
    }

    fun generate(context: Context, records: List<PhotoEntity>): File {
        val doc = PdfDocument()
        val now = Date()
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(now)

        var pageNo = 1
        var page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
        var canvas = page.canvas
        var y = drawHeader(canvas, now)

        // ── 汇总指标：总数 / 总耗时 / 平均 / 最快最慢 ──
        val costs = records.map { it.costMs }
        val total = costs.sum()
        val avg = if (costs.isEmpty()) 0 else total / costs.size
        val min = costs.minOrNull() ?: 0
        val max = costs.maxOrNull() ?: 0
        val filters = records.groupingBy { it.filterName }.eachCount()
            .entries.sortedByDescending { it.value }
            .joinToString("，") { "${FilterCatalog.displayName(it.key)} ${it.value} 张" }

        canvas.drawText("批量任务汇总", MARGIN, y, paint(12f, indigo, bold = true)); y += 20f
        canvas.drawText("图片数量：${records.size} 张", MARGIN, y, paint(10.5f, grayText)); y += 16f
        canvas.drawText("总耗时：$total ms（平均 $avg ms/张）", MARGIN, y, paint(10.5f, grayText)); y += 16f
        canvas.drawText("最快 $min ms · 最慢 $max ms", MARGIN, y, paint(10.5f, grayText)); y += 16f
        canvas.drawText("使用滤镜：$filters", MARGIN, y, paint(10.5f, grayText)); y += 22f

        // ── 表格 ──
        canvas.drawText("逐条处理清单", MARGIN, y, paint(12f, indigo, bold = true)); y += 14f
        y = drawTableHeader(canvas, y)

        val bottomLimit = PAGE_H - MARGIN - 24f
        records.forEachIndexed { index, r ->
            if (y + ROW_H > bottomLimit) {
                drawFooter(canvas, pageNo)
                doc.finishPage(page)
                pageNo++
                page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, pageNo).create())
                canvas = page.canvas
                var top = drawHeader(canvas, now)
                top += 20f
                canvas.drawText("逐条处理清单（续）", MARGIN, top, paint(12f, indigo, bold = true))
                top += 14f
                y = drawTableHeader(canvas, top)
            }
            y = drawRow(canvas, y, index + 1, r)
        }

        drawFooter(canvas, pageNo)
        doc.finishPage(page)

        val dir = com.pixellab.app.image.ProcessEngine.shareDir(context)
        val file = File(dir, "batch-report-$stamp.pdf")
        file.outputStream().use { doc.writeTo(it) }
        doc.close()
        return file
    }

    // ───────────────────────── 绘制细节 ─────────────────────────

    private fun drawHeader(canvas: Canvas, date: Date): Float {
        canvas.drawRect(0f, 0f, PAGE_W.toFloat(), 76f, Paint().apply { color = indigo })
        canvas.drawText("PixelLab 批量处理报告", MARGIN, 36f, paint(18f, Color.WHITE, bold = true))
        val when_ = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA).format(date)
        canvas.drawText("生成时间：$when_", MARGIN, 58f, paint(10f, Color.parseColor("#DDE1FF")))
        return 96f
    }

    private fun drawTableHeader(canvas: Canvas, y: Float): Float {
        canvas.drawRect(MARGIN, y, PAGE_W - MARGIN, y + ROW_H, Paint().apply {
            color = Color.parseColor("#EEF0FA")
        })
        val p = paint(9.5f, indigo, bold = true)
        canvas.drawText("#", MARGIN + 6f, y + 15f, p)
        canvas.drawText("滤镜", MARGIN + 32f, y + 15f, p)
        canvas.drawText("尺寸", MARGIN + 170f, y + 15f, p)
        canvas.drawText("耗时", MARGIN + 290f, y + 15f, p)
        canvas.drawText("完成时间", MARGIN + 370f, y + 15f, p)
        return y + ROW_H
    }

    private fun drawRow(canvas: Canvas, y: Float, index: Int, r: PhotoEntity): Float {
        if (index % 2 == 0) {
            canvas.drawRect(MARGIN, y, PAGE_W - MARGIN, y + ROW_H, Paint().apply { color = zebra })
        }
        val p = paint(9.5f, grayText)
        canvas.drawText(index.toString(), MARGIN + 6f, y + 15f, p)
        canvas.drawText(FilterCatalog.displayName(r.filterName), MARGIN + 32f, y + 15f, p)
        canvas.drawText("${r.width}×${r.height}", MARGIN + 170f, y + 15f, p)
        canvas.drawText("${r.costMs} ms", MARGIN + 290f, y + 15f, p)
        canvas.drawText(timeFmt.format(Date(r.createdAt)), MARGIN + 370f, y + 15f, p)
        canvas.drawLine(MARGIN, y + ROW_H, PAGE_W - MARGIN, y + ROW_H, Paint().apply {
            color = lineColor
            strokeWidth = 0.5f
        })
        return y + ROW_H
    }

    private fun drawFooter(canvas: Canvas, pageNo: Int) {
        canvas.drawText(
            "PixelLab · 第 $pageNo 页",
            PAGE_W / 2f - 40f, PAGE_H - 20f, paint(9f, Color.parseColor("#999999"))
        )
    }

    private fun paint(size: Float, color: Int, bold: Boolean = false) =
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            textSize = size
            typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
}
