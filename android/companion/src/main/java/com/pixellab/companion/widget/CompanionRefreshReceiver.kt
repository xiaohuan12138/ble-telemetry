package com.pixellab.companion.widget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.pixellab.companion.data.PhotoRepository

/**
 * 接收主 App 在保存记录 / 批量完成后的显式广播，立即刷新桌面小组件。
 * 系统 updatePeriodMillis 最快 30 分钟，靠它做不到「保存即刷新」。
 */
class CompanionRefreshReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == PhotoRepository.ACTION_DATA_CHANGED) {
            RecentWidgetProvider.refreshAll(context)
        }
    }
}
