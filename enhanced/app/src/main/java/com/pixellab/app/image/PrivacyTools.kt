package com.pixellab.app.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlinx.coroutines.tasks.await
import kotlin.math.max
import kotlin.math.min

/**
 * 隐私与码识别工具（ML Kit 扩展：人脸检测 + 条码/二维码）。
 *
 * 两个能力共用一套"检测 → 在像素上做文章"的套路：
 *   - 人脸打码：检测框外扩 → 框内做马赛克（缩到 1/block 再最近邻放大）；
 *   - 二维码：识别出字符串给用户复制/展示。
 *
 * 客户端都是懒加载单例：ML Kit 的 detector 内部持有 native 句柄，
 * 每次新建再 close 会重复付模型加载开销（与编辑页 OCR 的处理一致）。
 */
object PrivacyTools {

    /** 快速模式 + 不取关键点/轮廓：打码只需要框，开这些只会变慢 */
    private val faceClient by lazy {
        FaceDetection.getClient(
            FaceDetectorOptions.Builder()
                .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
                .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
                .setContourMode(FaceDetectorOptions.CONTOUR_MODE_NONE)
                .build()
        )
    }

    private val codeClient by lazy { BarcodeScanning.getClient() }

    /**
     * 人脸打码：返回（打码后的图, 检测到的人脸数）。
     * 没有检测到人脸时原样返回同一张 Bitmap（引用相同，调用方可据此跳过重算）。
     */
    suspend fun maskFaces(src: Bitmap): Pair<Bitmap, Int> {
        val faces = faceClient.process(InputImage.fromBitmap(src, 0)).await()
        if (faces.isEmpty()) return src to 0

        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = false }

        faces.forEach { face ->
            val box = face.boundingBox
            // 外扩 15%：只糊正脸框会把耳朵、发际线留在外面，隐私打码要"打干净"
            val padX = (box.width() * 0.15f).toInt()
            val padY = (box.height() * 0.15f).toInt()
            val r = Rect(
                (box.left - padX).coerceAtLeast(0),
                (box.top - padY).coerceAtLeast(0),
                (box.right + padX).coerceAtMost(out.width),
                (box.bottom + padY).coerceAtMost(out.height)
            )
            if (r.width() <= 0 || r.height() <= 0) return@forEach

            // 块大小随脸的大小自适应：脸越大块越大，观感一致
            val block = (min(r.width(), r.height()) / 12).coerceAtLeast(4)
            val region = Bitmap.createBitmap(out, r.left, r.top, r.width(), r.height())
            val tiny = Bitmap.createScaledBitmap(
                region, max(1, r.width() / block), max(1, r.height() / block), false
            )
            val big = Bitmap.createScaledBitmap(tiny, r.width(), r.height(), false)
            canvas.drawBitmap(big, r.left.toFloat(), r.top.toFloat(), paint)

            // 及时释放：多张人脸连续处理时不回收会累积
            if (big !== tiny) tiny.recycle()
            big.recycle()
            region.recycle()
        }
        return out to faces.size
    }

    /** 识别图中的条码/二维码，返回去重后的字符串（优先 rawValue，退回显示值） */
    suspend fun readCodes(src: Bitmap): List<String> {
        val codes = codeClient.process(InputImage.fromBitmap(src, 0)).await()
        return codes.mapNotNull { it.rawValue ?: it.displayValue }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    }
}
