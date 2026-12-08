package com.pixellab.app.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import com.pixellab.app.PixelLabApp
import com.pixellab.app.R
import com.pixellab.app.image.Transformer
import com.pixellab.app.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * P1 桌面小组件：主屏展示"最近处理的那张图"，点按打开 App。
 *
 * AppWidgetProvider 是 BroadcastReceiver 的子类，onUpdate 跑在主线程——
 * 数据库查询和图片解码都不能在主线程做。旧实现用 runBlocking 阻塞主线程等 IO，
 * 桌面小组件广播期间会卡主屏一瞬；改成 goAsync() 告诉系统"广播会异步完成"，
 * 用独立 scope 在 IO 线程查库 + [Transformer.decodeScaled] 限尺寸解码缩略图
 * （缩略图本就小，限尺寸再兜一层，防止历史遗留的大图撑爆 RemoteViews），
 * 完成后回主线程 updateAppWidget 并 finish()。
 */
class RecentWidgetProvider : AppWidgetProvider() {

    /** 广播生命周期scope：SupervisorJob 让单个 id 失败不影响其它 */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        // goAsync：拿到 PendingResult，广播可在 onUpdate 返回后继续异步执行
        val pending = goAsync()
        val app = context.applicationContext as PixelLabApp
        val mainHandler = Handler(Looper.getMainLooper())
        scope.launch {
            try {
                // 所有 DB 查询 + 解码都在 IO 线程一次做完，避免逐 id 往返
                val latest = app.db.photoDao().getLatest()
                val bmp = latest?.let { Transformer.decodeScaled(it.thumbPath, Transformer.THUMB_MAX_EDGE) }
                // RemoteViews 构建/更新必须在主线程（setImageViewBitmap 等会 marshall 到系统进程）
                mainHandler.post {
                    try {
                        for (id in ids) {
                            val views = RemoteViews(context.packageName, R.layout.widget_recent)
                            if (latest != null && bmp != null) {
                                views.setViewVisibility(R.id.widgetImage, android.view.View.VISIBLE)
                                views.setImageViewBitmap(R.id.widgetImage, bmp)
                                views.setTextViewText(R.id.widgetText, "最近：${latest.width}×${latest.height}")
                            } else {
                                views.setViewVisibility(R.id.widgetImage, android.view.View.GONE)
                                views.setTextViewText(R.id.widgetText, context.getString(R.string.widget_empty))
                            }
                            // PendingIntent：点组件任意位置打开 App 主页
                            val click = android.app.PendingIntent.getActivity(
                                context, 0,
                                Intent(context, MainActivity::class.java),
                                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                            )
                            views.setOnClickPendingIntent(R.id.widgetImage, click)
                            manager.updateAppWidget(id, views)
                        }
                    } finally {
                        pending.finish()   // 必须 finish，否则系统认为广播一直未完成
                    }
                }
            } catch (t: Throwable) {
                pending.finish()
            }
        }
    }

    companion object {
        /**
         * 数据变化时从 App 内"主动戳"一下小组件刷新。
         * updatePeriodMillis 最快 30 分钟，靠它做不到"保存后立刻更新"，
         * 所以保存历史记录后显式发一次更新广播。
         */
        fun notifyDataChanged(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, RecentWidgetProvider::class.java)
            )
            if (ids.isNotEmpty()) {
                context.sendBroadcast(
                    Intent(context, RecentWidgetProvider::class.java).apply {
                        action = AppWidgetManager.ACTION_APPWIDGET_UPDATE
                        putExtra(AppWidgetManager.EXTRA_APPWIDGET_IDS, ids)
                    }
                )
            }
        }
    }
}
