package com.pixellab.app.data.provider

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import com.pixellab.app.data.db.AppDatabase
import java.io.File

/**
 * 主 App 的数据出口：把处理历史以标准 ContentProvider 暴露给伴生 App。
 *
 * 伴生模块要求「独立可运行 / 可独立演示」且「读取或操作主 App 的数据」，
 * 因此主 App 不再把小组件内嵌在自己进程里，而是用跨进程的标准接口供数：
 *   - content://com.pixellab.app.photos/records        → 最近记录（Cursor）
 *   - content://com.pixellab.app.photos/thumb/<id>     → 缩略图文件（ParcelFileDescriptor）
 *
 * 权限用自定义 signature 级 READ_PHOTOS：只有与主 App 同签名的伴生 App 可读，
 * 第三方即便声明 uses-permission 也拿不到，内部历史与 OCR 文本不外泄。
 * 只实现读（query/openFile），写操作一律抛异常——历史记录的写入权仍归主 App。
 */
class PhotoProvider : ContentProvider() {

    companion object {
        const val AUTHORITY = "com.pixellab.app.photos"
        const val PERMISSION = "com.pixellab.app.permission.READ_PHOTOS"

        const val PATH_RECORDS = "records"
        const val PATH_THUMB = "thumb"

        val RECORDS_URI: Uri = Uri.parse("content://$AUTHORITY/$PATH_RECORDS")
        fun thumbUri(id: Long): Uri = Uri.parse("content://$AUTHORITY/$PATH_THUMB/$id")

        /** 对外列名：与 Room 实体解耦，伴生 App 只认这一组常量 */
        val COLUMNS = arrayOf(
            "_id", "filter_name", "width", "height", "cost_ms",
            "created_at", "ocr_text", "starred", "thumb_uri"
        )

        private const val CODE_RECORDS = 1
        private const val CODE_THUMB = 2

        private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
            addURI(AUTHORITY, PATH_RECORDS, CODE_RECORDS)
            addURI(AUTHORITY, "$PATH_THUMB/#", CODE_THUMB)
        }
    }

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? {
        if (matcher.match(uri) != CODE_RECORDS) return null
        val ctx = context ?: return null
        val limit = uri.getQueryParameter("limit")?.toIntOrNull()?.coerceIn(1, 100) ?: 30
        // ContentProvider 的 query 跑在 Binder 线程池，不在主线程，同步查 Room 安全
        val rows = try {
            AppDatabase.get(ctx).photoDao().getRecentSync(limit)
        } catch (t: Throwable) {
            emptyList()
        }
        val cols = projection?.takeIf { it.isNotEmpty() } ?: COLUMNS
        val cursor = MatrixCursor(cols, rows.size)
        for (r in rows) {
            val b = cursor.newRow()
            for (col in cols) {
                when (col) {
                    "_id" -> b.add(r.id)
                    "filter_name" -> b.add(r.filterName)
                    "width" -> b.add(r.width)
                    "height" -> b.add(r.height)
                    "cost_ms" -> b.add(r.costMs)
                    "created_at" -> b.add(r.createdAt)
                    "ocr_text" -> b.add(r.ocrText)
                    "starred" -> b.add(if (r.starred) 1 else 0)
                    "thumb_uri" -> b.add(thumbUri(r.id).toString())
                    else -> b.add(null)
                }
            }
        }
        cursor.setNotificationUri(ctx.contentResolver, RECORDS_URI)
        return cursor
    }

    /**
     * 缩略图按 id 供出文件描述符。伴生 App 用 ContentResolver.openInputStream()
     * 就能拿到字节流解码 Bitmap，不必知道主 App 私有目录的绝对路径。
     */
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (matcher.match(uri) != CODE_THUMB) return super.openFile(uri, mode)
        if (mode != "r") return null
        val ctx = context ?: return null
        val id = uri.lastPathSegment?.toLongOrNull() ?: return null
        val row = try {
            AppDatabase.get(ctx).photoDao().getByIdSync(id)
        } catch (t: Throwable) {
            null
        } ?: return null
        val file = File(row.thumbPath)
        if (!file.isFile) return null
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String? = when (matcher.match(uri)) {
        CODE_RECORDS -> "vnd.android.cursor.dir/vnd.$AUTHORITY.photo"
        CODE_THUMB -> "image/*"
        else -> null
    }

    // 伴生模块只读；写仍由主 App 的 Room 负责
    override fun insert(uri: Uri, values: ContentValues?): Uri? =
        throw UnsupportedOperationException("PhotoProvider is read-only")

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("PhotoProvider is read-only")

    override fun update(
        uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?
    ): Int = throw UnsupportedOperationException("PhotoProvider is read-only")
}
