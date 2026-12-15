package com.pixellab.companion.data

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build

/**
 * 伴生 App 的数据来源：主 App 的 PhotoProvider。
 *
 * 这里没有Room、没有本地数据库副本——所有数据都从主 App 跨进程读取，
 * 这正是「与主 App 的数据打通」：主 App 保存一条记录，伴生 App 立刻能看到。
 * 任何异常（主 App 未安装、权限未授予、Provider 未响应）都收敛成空结果，
 * 由 UI 显示降级提示，绝不崩溃。
 */
data class PhotoRecord(
    val id: Long,
    val filterName: String,
    val width: Int,
    val height: Int,
    val costMs: Long,
    val createdAt: Long,
    val ocrText: String?,
    val starred: Boolean,
    val thumbUri: String
)

object PhotoRepository {

    const val MAIN_PACKAGE = "com.pixellab.app"
    const val ACTION_DATA_CHANGED = "com.pixellab.companion.DATA_CHANGED"

    private val RECORDS_URI: Uri = Uri.parse("content://com.pixellab.app.photos/records")

    fun isMainAppInstalled(context: Context): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageInfo(
                MAIN_PACKAGE, PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(MAIN_PACKAGE, 0)
        }
        true
    } catch (t: Throwable) {
        false
    }

    /** 读最近记录；limit 通过 URI 查询参数传给 Provider */
    fun loadRecent(context: Context, limit: Int = 20): List<PhotoRecord> {
        val uri = RECORDS_URI.buildUpon().appendQueryParameter("limit", limit.toString()).build()
        val cursor = try {
            context.contentResolver.query(uri, null, null, null, null)
        } catch (t: Throwable) {
            null
        } ?: return emptyList()
        return cursor.use { c ->
            val idxId = c.getColumnIndex("_id")
            val idxFilter = c.getColumnIndex("filter_name")
            val idxW = c.getColumnIndex("width")
            val idxH = c.getColumnIndex("height")
            val idxCost = c.getColumnIndex("cost_ms")
            val idxTime = c.getColumnIndex("created_at")
            val idxOcr = c.getColumnIndex("ocr_text")
            val idxStar = c.getColumnIndex("starred")
            val idxThumb = c.getColumnIndex("thumb_uri")
            val out = ArrayList<PhotoRecord>(c.count)
            while (c.moveToNext()) {
                out += PhotoRecord(
                    id = if (idxId >= 0) c.getLong(idxId) else 0L,
                    filterName = if (idxFilter >= 0) c.getString(idxFilter) ?: "" else "",
                    width = if (idxW >= 0) c.getInt(idxW) else 0,
                    height = if (idxH >= 0) c.getInt(idxH) else 0,
                    costMs = if (idxCost >= 0) c.getLong(idxCost) else 0L,
                    createdAt = if (idxTime >= 0) c.getLong(idxTime) else 0L,
                    ocrText = if (idxOcr >= 0) c.getString(idxOcr) else null,
                    starred = idxStar >= 0 && c.getInt(idxStar) == 1,
                    thumbUri = if (idxThumb >= 0) c.getString(idxThumb) ?: "" else ""
                )
            }
            out
        }
    }

    /** 通过 Provider 的 openFile 读缩略图字节流，再限尺寸缩放 */
    fun loadThumb(context: Context, uriString: String, maxEdge: Int = 512): Bitmap? {
        if (uriString.isEmpty()) return null
        return try {
            val stream = context.contentResolver.openInputStream(Uri.parse(uriString))
                ?: return null
            val bmp = stream.use { BitmapFactory.decodeStream(it) } ?: return null
            val long = maxOf(bmp.width, bmp.height)
            if (long <= maxEdge) return bmp
            val scale = maxEdge.toFloat() / long
            val scaled = Bitmap.createScaledBitmap(
                bmp, (bmp.width * scale).toInt().coerceAtLeast(1),
                (bmp.height * scale).toInt().coerceAtLeast(1), true
            )
            if (scaled !== bmp) bmp.recycle()
            scaled
        } catch (t: Throwable) {
            null
        }
    }
}
