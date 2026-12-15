package com.pixellab.companion.share

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.content.FileProvider
import com.pixellab.companion.R
import com.pixellab.companion.data.PhotoRecord
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * P4 分享 / 导出卡片：把主 App 的处理记录拼成一张 PNG 卡片分享出去。
 *
 * 与伴生 App 的数据来源一致——记录来自 ContentProvider，缩略图也来自 Provider 的
 * openFile，不碰主 App 的私有目录。输出物落在伴生 App 自己的 files/share/，
 * 由伴生 App 的 FileProvider 白名单授权给系统分享面板。
 */
object CardGenerator {

    private const val CARD_W = 1080

    fun buildCard(context: Context, record: PhotoRecord, thumb: Bitmap?): File? {
        val pad = 48
        val titleH = 130
        val imgH = 480
        val metricsH = 230
        val wmH = 90
        val cardH = pad + titleH + imgH + metricsH + wmH

        val card = Bitmap.createBitmap(CARD_W, cardH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(card)
        canvas.drawColor(Color.WHITE)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // 标题
        paint.color = Color.parseColor("#303F9F")
        paint.textSize = 52f
        paint.typeface = Typeface.DEFAULT_BOLD
        canvas.drawText(context.getString(R.string.card_title), pad.toFloat(), (pad + 60).toFloat(), paint)

        // 最近处理图
        val imgTop = pad + titleH
        if (thumb != null) {
            val scale = minOf(980f / thumb.width, (imgH - 20).toFloat() / thumb.height)
            val w = (thumb.width * scale).toInt()
            val h = (thumb.height * scale).toInt()
            val fitted = Bitmap.createScaledBitmap(thumb, w, h, true)
            canvas.drawBitmap(fitted, pad.toFloat(), imgTop.toFloat(), null)
            if (fitted !== thumb) fitted.recycle()
        } else {
            paint.color = Color.parseColor("#E8EAF6")
            canvas.drawRect(pad.toFloat(), imgTop.toFloat(), (CARD_W - pad).toFloat(),
                (imgTop + imgH - 20).toFloat(), paint)
        }
        paint.color = Color.parseColor("#757575")
        paint.textSize = 32f
        paint.typeface = Typeface.DEFAULT
        canvas.drawText("处理前", pad.toFloat(), (imgTop + 44).toFloat(), paint)

        // 参数与指标区
        paint.color = Color.parseColor("#333333")
        paint.textSize = 36f
        val baseY = imgTop + imgH + 30
        val time = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
            .format(Date(record.createdAt))
        canvas.drawText("滤镜：${record.filterName}", pad.toFloat(), baseY.toFloat(), paint)
        canvas.drawText(
            "尺寸：${record.width}×${record.height}    耗时：${record.costMs} ms",
            pad.toFloat(), (baseY + 60).toFloat(), paint
        )
        canvas.drawText("时间：$time", pad.toFloat(), (baseY + 120).toFloat(), paint)

        // 学号姓名水印（录屏/交付要求的标识，卡片上也带一份）
        paint.color = Color.parseColor("#9E9E9E")
        paint.textSize = 30f
        canvas.drawText(
            context.getString(R.string.card_watermark),
            pad.toFloat(), (cardH - 30).toFloat(), paint
        )

        val dir = File(context.filesDir, "share")
        if (!dir.exists()) dir.mkdirs()
        val file = File(dir, "card-${System.currentTimeMillis()}.png")
        val ok = file.outputStream().use { card.compress(Bitmap.CompressFormat.PNG, 100, it) }
        card.recycle()
        return if (ok) file else null
    }

    /** 调起系统分享面板（主线程调用） */
    fun share(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(
            context, "com.pixellab.companion.fileprovider", file
        )
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri)
            // clipData 让系统分享面板能预览缩略图，避免 FileProvider 读取被拒
            clipData = ClipData.newUri(context.contentResolver, "share", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        // 逐一给可处理该 intent 的应用显式授权，兼容不读取 clipData 的目标与系统 UI
        val targets = context.packageManager.queryIntentActivities(
            intent, PackageManager.MATCH_DEFAULT_ONLY
        )
        targets.forEach { info ->
            context.grantUriPermission(
                info.activityInfo.packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        // chooser 自身也要带授权标志，否则系统 UI 读预览时报 Permission Denial
        val chooser = Intent.createChooser(intent, context.getString(R.string.share_chooser))
        chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(chooser)
    }
}
