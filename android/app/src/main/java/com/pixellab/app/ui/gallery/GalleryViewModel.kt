package com.pixellab.app.ui.gallery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pixellab.app.data.db.PhotoEntity
import com.pixellab.app.PixelLabApp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 图库筛选条件（三条件互相独立，可任意组合）。
 * 与 PhotoDao.observeFiltered 的三个参数一一对应——改这里要同步看 SQL。
 */
data class GalleryQuery(
    val filter: String? = null,     // 按滤镜 key 精确筛选，null = 全部滤镜
    val starredOnly: Boolean = false, // 只看星标
    val text: String = ""           // 按滤镜名 / OCR 文本模糊搜索
) {
    val isActive: Boolean get() = filter != null || starredOnly || text.isNotBlank()
}

/**
 * 图库页 ViewModel：观察 Room 的 Flow。
 *
 * stateIn(WhileSubscribed(5000))：页面可见才收集，离开 5 秒后停止，
 * 回来重新订阅——旋转屏幕数据不丢，后台不空耗电，这是协程 + ViewModel
 * 生命周期处理的教科书写法。
 *
 * 筛选链路：query(StateFlow) → debounce（只在打字时等 220ms）→ flatMapLatest
 * （换条件即丢弃上一条查询的收集）→ Room Flow → stateIn。
 * 这样"输入框每敲一个字"不会引发 N 次全表查询，而"点筛选/收藏"是立即生效的
 * （debounce 选择器对空串和筛选变化返回 0）。
 */
@OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
class GalleryViewModel(app: PixelLabApp) : ViewModel() {

    private val dao = app.db.photoDao()

    private val _query = MutableStateFlow(GalleryQuery())
    val query: StateFlow<GalleryQuery> = _query.asStateFlow()

    val photos: StateFlow<List<PhotoEntity>> = _query
        // StateFlow 自带等值去重（新值 == 旧值不发射），无需再 distinctUntilChanged
        .debounce { q -> if (q.text.isBlank()) 0L else 220L }   // 只在打字时节流
        .flatMapLatest { q -> dao.observeFiltered(q.filter, q.starredOnly, q.text.trim()) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 历史里出现过的滤镜（筛选菜单选项） */
    val filterNames: StateFlow<List<String>> = dao.observeFilterNames()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun setFilter(name: String?) = _query.update { it.copy(filter = name) }

    fun setStarredOnly(on: Boolean) = _query.update { it.copy(starredOnly = on) }

    fun setSearchText(text: String) = _query.update { it.copy(text = text) }

    /** 星标开关：写库后由 Room Flow 自动重排（星标置顶） */
    fun toggleStar(photo: PhotoEntity) {
        viewModelScope.launch { dao.setStarred(photo.id, !photo.starred) }
    }

    /** 删除记录 + 磁盘文件（缩略图/结果图，原图不动——可能还在相册里） */
    fun delete(app: PixelLabApp, photo: PhotoEntity) {
        viewModelScope.launch {
            dao.deleteById(photo.id)
            runCatching {
                java.io.File(photo.resultPath).delete()
                java.io.File(photo.thumbPath).delete()
            }
        }
    }

    /** 多选批量删除：Room 行 + 结果图/缩略图文件一起删 */
    fun deleteMany(app: PixelLabApp, photos: List<PhotoEntity>) {
        viewModelScope.launch {
            photos.forEach { photo ->
                dao.deleteById(photo.id)
                runCatching {
                    java.io.File(photo.resultPath).delete()
                    java.io.File(photo.thumbPath).delete()
                }
            }
        }
    }

    companion object {
        fun Factory(app: PixelLabApp) = object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = GalleryViewModel(app) as T
        }
    }
}
