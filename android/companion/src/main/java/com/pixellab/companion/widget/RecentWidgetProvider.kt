package com.pixellab.companion.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.RemoteViews
import com.pixellab.companion.CompanionActivity
import com.pixellab.companion.R
import com.pixellab.companion.data.PhotoRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * P1 桌面小组件（属于伴生 App 自己，不再是主 App 内嵌的 receiver）。
 *
 * onUpdate 是 BroadcastReceiver 回调、跑在主线程；跨进程查 ContentProvider 和
 * 解码 Bitmap 都不能在这里做。用 goAsync() 延长广播生命周期，
 * IO 线程读数据 → 主线程构建 RemoteViews → finish()。
 */
class RecentWidgetProvider : AppWidgetProvider() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        val mainHandler = Handler(Looper.getMainLooper())
        scope.launch {
            try {
                val latest = PhotoRepository.loadRecent(context, 1).firstOrNull()
                val bmp = latest?.let { PhotoRepository.loadThumb(context, it.thumbUri) }
                mainHandler.post {
                    try {
                        for (id in ids) {
                            val views = RemoteViews(context.packageName, R.layout.widget_recent)
                            if (latest != null && bmp != null) {
                                views.setViewVisibility(R.id.widgetImage, android.view.View.VISIBLE)
                                views.setImageViewBitmap(R.id.widgetImage, bmp)
                                views.setTextViewText(
                                    R.id.widgetText,
                                    "最近：${latest.filterName} · ${latest.width}×${latest.height}"
                                )
                            } else {
                                views.setViewVisibility(R.id.widgetImage, android.view.View.GONE)
                                views.setTextViewText(
                                    R.id.widgetText, context.getString(R.string.widget_empty)
                                )
                            }
                            // 点小组件打开伴生 App 主页（主页里可一键跳主 App）
                            val click = PendingIntent.getActivity(
                                context, 0,
                                Intent(context, CompanionActivity::class.java),
                                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                            )
                            views.setOnClickPendingIntent(R.id.widgetRoot, click)
                            manager.updateAppWidget(id, views)
                        }
                    } finally {
                        pending.finish()
                    }
                }
            } catch (t: Throwable) {
                pending.finish()
            }
        }
    }

    companion object {
        /** 主 App 数据变化广播到达时，主动刷新所有已放置的小组件 */
        fun refreshAll(context: Context) {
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
