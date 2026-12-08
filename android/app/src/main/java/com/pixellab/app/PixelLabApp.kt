package com.pixellab.app

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.pixellab.app.data.SettingsRepository
import com.pixellab.app.data.db.AppDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking

/**
 * Application 入口：持有全 App 级的单例依赖。
 *
 * 项目规模小，不引 Hilt/Dagger，用"App 里存单例 + ViewModel 拿 Application 转型"
 * 的手工依赖注入——依赖关系一目了然，答辩时也更好解释"这些东西在哪创建的"。
 */
class PixelLabApp : Application() {

    lateinit var db: AppDatabase
        private set
    lateinit var settings: SettingsRepository
        private set

    override fun onCreate() {
        super.onCreate()
        db = AppDatabase.get(this)
        settings = SettingsRepository(this)
        // 主题必须在任何 Activity 创建之前定下来，否则会先亮后暗闪一下。
        // 这里读一次 DataStore（几十字节的偏好文件，毫秒级），用 runBlocking 换"零闪烁"。
        val mode = runBlocking { settings.themeMode.first() }
        AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                "dark" -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }
}
