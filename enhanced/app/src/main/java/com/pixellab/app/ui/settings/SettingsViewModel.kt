package com.pixellab.app.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pixellab.app.PixelLabApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 设置页状态：历史条数 + 各项配置当前值 */
data class SettingsState(
    val count: Int = 0,
    val defaultFilter: String = "SHARPEN",
    val editEdge: Int = 1280,
    val autoShare: Boolean = false,
    val themeMode: String = "system"
)

class SettingsViewModel(private val app: PixelLabApp) : ViewModel() {

    private val _state = MutableStateFlow(SettingsState())
    val state: StateFlow<SettingsState> = _state.asStateFlow()

    /** 进页面加载当前配置 + 历史条数 */
    fun load() {
        viewModelScope.launch {
            val filter = app.settings.defaultFilter.first()
            val edge = app.settings.editMaxEdge.first()
            val auto = app.settings.autoShare.first()
            val theme = app.settings.themeMode.first()
            val count = withContext(Dispatchers.IO) { app.db.photoDao().count() }
            _state.value = SettingsState(count, filter, edge, auto, theme)
        }
    }

    fun setDefaultFilter(name: String) = viewModelScope.launch {
        app.settings.setDefaultFilter(name)
        _state.value = _state.value.copy(defaultFilter = name)
    }

    fun setEditEdge(edge: Int) = viewModelScope.launch {
        app.settings.setEditMaxEdge(edge)
        _state.value = _state.value.copy(editEdge = edge)
    }

    fun setAutoShare(on: Boolean) = viewModelScope.launch {
        app.settings.setAutoShare(on)
        _state.value = _state.value.copy(autoShare = on)
    }

    /**
     * 主题切换：落盘 + 立即生效。
     * setDefaultNightMode 会让所有已启动的 Activity 重建（系统行为），
     * 所以这里不需要手动 recreate——重建时 values-night 自动接管配色。
     */
    fun setThemeMode(mode: String) = viewModelScope.launch {
        app.settings.setThemeMode(mode)
        _state.value = _state.value.copy(themeMode = mode)
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
            when (mode) {
                "light" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_NO
                "dark" -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES
                else -> androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
        )
    }

    /**
     * 清空历史：删 Room 全表 + 删私有目录下所有图片文件 + 清 share/ 里的导出产物。
     * share/ 里是 PDF 报告与分享卡片，属于历史数据的衍生物，
     * 不清的话文件只进不出（每次导出都新增一个）。
     */
    fun clearAll(onDone: (Int) -> Unit = {}) {
        viewModelScope.launch {
            val count = withContext(Dispatchers.IO) {
                val n = app.db.photoDao().count()
                app.db.photoDao().deleteAll()
                com.pixellab.app.image.ProcessEngine.imageDir(app).listFiles()?.forEach { it.delete() }
                com.pixellab.app.image.ProcessEngine.shareDir(app).listFiles()?.forEach { it.delete() }
                n
            }
            _state.value = _state.value.copy(count = 0)
            onDone(count)
        }
    }

    companion object {
        fun Factory(app: PixelLabApp) = object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = SettingsViewModel(app) as T
        }
    }
}
