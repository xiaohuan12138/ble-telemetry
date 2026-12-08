package com.pixellab.app.worker

import android.content.Context
import android.graphics.Bitmap
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.pixellab.app.PixelLabApp
import com.pixellab.app.R
import com.pixellab.app.data.db.PhotoEntity
import com.pixellab.app.image.ProcessEngine
import com.pixellab.app.image.Transformer
import com.pixellab.app.widget.RecentWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 批量处理 Worker（C1 强制点：批量处理 + WorkManager 后台任务）
 *
 * 为什么用 WorkManager 而不是直接开协程：
 *   1. 用户中途退出页面/杀进程，任务链仍会在进程活着时继续跑；
 *   2. 自带进度上报 setProgress，UI 观察即可，不用自己写回调总线；
 *   3. 系统约束（电量/网络）是白送的能力。
 *
 * 输入输出约定：
 *   inputData.paths     —— 待处理图片的绝对路径列表
 *   inputData.filter    —— 滤镜 key
 *   progress.done/total —— 实时进度
 *   outputData.ok       —— 成功张数
 */
class BatchWorker(appContext: Context, params: WorkerParameters) :
    CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as PixelLabApp
        val paths = inputData.getStringArray(KEY_PATHS) ?: emptyArray()
        val filter = inputData.getString(KEY_FILTER) ?: "SHARPEN"
        if (paths.isEmpty()) return Result.failure()

        var ok = 0
        var fail = 0
        for ((index, path) in paths.withIndex()) {
            try {
                // 每张图：解码 → 卷积 → 保存 → 写历史，全部 IO/计算都切到 IO 池
                val done = withContext(Dispatchers.IO) {
                    val bmp = ProcessEngine.loadForEdit(path, Transformer.EDIT_MAX_EDGE)
                        ?: return@withContext false
                    val (filtered, cost) = ProcessEngine.applyFilter(bmp, filter)
                    // makeThumbnail 在 scale>=1 时直接返回 src 本身，故 thumb 可能与 filtered 同引用；
                    // 落盘后统一回收时用引用去重，避免同一 Bitmap 被 recycle 两次（虽幂等但语义清晰）。
                    val thumb = Transformer.makeThumbnail(filtered)
                    try {
                        val resultPath = ProcessEngine.saveBitmap(applicationContext, filtered, "result")
                        val thumbPath = ProcessEngine.saveBitmap(
                            applicationContext, thumb, "thumb", "jpg"
                        )
                        app.db.photoDao().insert(
                            PhotoEntity(
                                sourcePath = path,
                                resultPath = resultPath,
                                thumbPath = thumbPath,
                                filterName = filter,
                                opsJson = ProcessEngine.buildOpsJson("filter" to filter, "batch" to "true"),
                                ocrText = null,
                                width = filtered.width,
                                height = filtered.height,
                                costMs = cost,
                                createdAt = System.currentTimeMillis()
                            )
                        )
                    } finally {
                        // 三张像素图都已落盘（或失败），及时释放：批量处理几十张时
                        // 不回收会累积到 OOM。同引用只回收一次。
                        if (thumb !== filtered) thumb.recycle()
                        filtered.recycle()
                        bmp.recycle()
                    }
                    true
                }
                if (done) ok++
            } catch (e: Exception) {
                // 单张失败不中断整批，但必须留痕："9 张只成功 6 张"时能定位是哪张、为什么
                android.util.Log.e("BatchWorker", "单张处理失败: $path", e)
                fail++
                continue
            }

            // 实时进度给 UI
            setProgress(
                androidx.work.workDataOf(
                    KEY_DONE to (index + 1),
                    KEY_TOTAL to paths.size
                )
            )
        }

        // 批量完成后刷新小组件 + 发系统通知（后台任务闭环：用户离开页面也能知道结果）
        RecentWidgetProvider.notifyDataChanged(applicationContext)
        notifyDone(ok, paths.size)

        return Result.success(
            androidx.work.workDataOf(KEY_OK to ok, KEY_FAIL to fail)
        )
    }

    /**
     * 完成通知：Android 8.0+ 必须挂 NotificationChannel；
     * Android 13+ 通知是运行时权限，没授权就静默跳过（不崩溃、不打扰）。
     */
    private fun notifyDone(ok: Int, total: Int) {
        val ctx = applicationContext
        val manager = androidx.core.app.NotificationManagerCompat.from(ctx)
        val channel = android.app.NotificationChannel(
            CHANNEL_ID,
            ctx.getString(R.string.batch_notify_channel),
            android.app.NotificationManager.IMPORTANCE_DEFAULT
        )
        manager.createNotificationChannel(channel)
        // Android 13+ 通知是运行时权限：未授权就静默跳过（不崩溃、不打扰）
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            androidx.core.app.ActivityCompat.checkSelfPermission(
                ctx, android.Manifest.permission.POST_NOTIFICATIONS
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return

        val notification = androidx.core.app.NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(ctx.getString(R.string.batch_notify_title))
            .setContentText(ctx.getString(R.string.batch_notify_text, ok, total))
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(NOTIFY_ID, notification) }   // 通知失败不影响任务结果
    }

    companion object {
        const val KEY_PATHS = "paths"
        const val KEY_FILTER = "filter"
        const val KEY_DONE = "done"
        const val KEY_TOTAL = "total"
        const val KEY_OK = "ok"
        const val KEY_FAIL = "fail"

        private const val CHANNEL_ID = "batch_done"
        private const val NOTIFY_ID = 1001
    }
}
