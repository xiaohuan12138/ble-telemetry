package com.pixellab.app.widget

import android.content.Context
import android.content.Intent
import com.pixellab.app.data.provider.PhotoProvider

/**
 * 主 App → 伴生 App 的数据变更通知。
 *
 * 伴生模块现在是独立安装的 App（com.pixellab.companion），小组件在它的进程里，
 * 主 App 无法再用 AppWidgetManager 直接刷新它。改为两条标准跨进程通道：
 *   1. 显式广播 DATA_CHANGED（Android 8+ 限制隐式广播，必须 setPackage 指定接收方），
 *      伴生 App 的 CompanionRefreshReceiver 收到后刷新桌面小组件；
 *   2. ContentResolver.notifyChange，让伴生 App 已注册的 Cursor 观察者收到更新。
 *
 * 伴生 App 未安装时发送广播是空操作，主 App 不受影响。
 */
object CompanionNotifier {

    const val COMPANION_PACKAGE = "com.pixellab.companion"
    const val ACTION_DATA_CHANGED = "com.pixellab.companion.DATA_CHANGED"

    fun notify(context: Context) {
        val intent = Intent(ACTION_DATA_CHANGED).apply {
            setPackage(COMPANION_PACKAGE)
            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
        }
        try {
            context.sendBroadcast(intent)
        } catch (t: Throwable) {
            // 伴生 App 未安装 / 系统限制，都不影响主 App 的保存流程
        }
        try {
            context.contentResolver.notifyChange(PhotoProvider.RECORDS_URI, null)
        } catch (t: Throwable) {
            // 同上
        }
    }
}
