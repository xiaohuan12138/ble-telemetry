package com.pixellab.app.ui.gallery

import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.pixellab.app.R
import com.pixellab.app.data.db.PhotoEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 图库列表适配器：ListAdapter + DiffUtil。
 *
 * DiffUtil 只重绘"真的变了"的行（新插入一行，其它行零刷新），
 * 比 notifyDataSetChanged 整页重绘快得多——这也是列表性能优化的标准答案。
 *
 * 多选模式：长按任意一条进入，此后点按变为"选中/取消选中"，
 * 勾选数变化通过 onSelectionChanged 通知 Fragment 更新操作栏。
 * 选中状态按 id 记在 Set 里，DiffUtil 复用行时由 onBindViewHolder 重新渲染。
 */
class PhotoAdapter(
    private val onOpen: (PhotoEntity) -> Unit,
    private val onDelete: (PhotoEntity) -> Unit,
    private val onStar: (PhotoEntity) -> Unit = {},
    private val onSelectionChanged: (Int) -> Unit = {}
) : ListAdapter<PhotoEntity, PhotoAdapter.VH>(DIFF) {

    companion object {
        // DiffUtil 回调：新旧列表逐项比较，areItemsTheSame 用主键，areContentsTheSame 用 data class 的 equals
        private val DIFF = object : DiffUtil.ItemCallback<PhotoEntity>() {
            override fun areItemsTheSame(a: PhotoEntity, b: PhotoEntity) = a.id == b.id
            override fun areContentsTheSame(a: PhotoEntity, b: PhotoEntity) = a == b
        }
        private val TIME_FMT = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA)

        // ═══ 缩略图加载：LruCache + 异步解码（不引 Glide/Coil 的自写轻量方案） ═══
        //
        // 原实现每次 onBindViewHolder 都同步 decodeFile：快速滚动 = 反复磁盘 IO + 解码
        // 同一批文件，还会掉帧。现在三件套：
        //   1. LruCache 按路径缓存解码结果（内存上限 = 最大堆的 1/8，超限自动淘汰最旧）；
        //   2. 解码丢到单线程 Executor，主线程只收结果，滚动零阻塞；
        //   3. 回调前比对 ImageView.tag 是否还是当前条目的路径，防止快速滚动后
        //      "旧图贴到新条目"的错位（RecyclerView 复用的经典坑）。

        /**
         * 常驻双线程解码池：单线程时快速滚动一屏 20+ 张缩略图要串行排队，
         * 后排的图明显晚到。2 线程让 IO 与解码轻度重叠；线程数刻意压到 2 而非
         * CPU 核数——解码吃内存带宽，开多了 OOM 风险上升、收益递减。
         * LruCache 的 get/put 本身 synchronized，可安全并发；每张图解码到独立
         * Bitmap 再 put，不存在共享写竞争。
         */
        private val decodePool = java.util.concurrent.Executors.newFixedThreadPool(2)

        /** 解码完成切回主线程更新 UI 用 */
        private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

        /** 内存缓存：key = 缩略图路径，value = 解码好的 Bitmap；容量按字节计 */
        private val thumbCache = object : android.util.LruCache<String, android.graphics.Bitmap>(cacheSizeBytes()) {
            override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
        }

        /** 缓存上限 = 最大堆内存的 1/8（LruCache 官方推荐比例） */
        private fun cacheSizeBytes(): Int {
            val maxBytes = Runtime.getRuntime().maxMemory()
            return (maxBytes / 8).coerceAtLeast(4 * 1024 * 1024).toInt()
        }

        /**
         * 两次解码限尺寸：先 inJustDecodeBounds 只读宽高（不分配像素），
         * 算出 inSampleSize（2 的幂）再真解码——256px 的缩略图最多省 16 倍内存
         */
        private fun decodeThumb(path: String, target: Int): android.graphics.Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= target && bounds.outHeight / (sample * 2) >= target) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            return BitmapFactory.decodeFile(path, opts)
        }

        /** 异步取缩略图：命中缓存同步回调，未命中后台解码后回主线程贴图（带 tag 防错位） */
        fun loadThumb(view: android.widget.ImageView, path: String, fallbackRes: Int) {
            view.tag = path
            val cached = thumbCache.get(path)
            if (cached != null) {
                view.setImageBitmap(cached)
                return
            }
            view.setImageResource(fallbackRes)
            decodePool.execute {
                // 排队期间这一行可能已被滚走：先判一次再解码，避免"排到时全部丢弃"的白解码
                if (view.tag != path) return@execute
                val bmp = decodeThumb(path, com.pixellab.app.image.Transformer.THUMB_MAX_EDGE) ?: return@execute
                thumbCache.put(path, bmp)
                mainHandler.post {
                    // 复用错位防护：这个 ImageView 已经被滚到别的条目就丢弃结果
                    if (view.tag == path) view.setImageBitmap(bmp)
                }
            }
        }

        /**
         * 删除记录后把对应缩略图从缓存摘掉。
         * 静态 LruCache 会一直持有 Bitmap——文件都删了还占着内存，
         * 既不复用也不释放，长列表越用越紧。
         */
        fun evictThumbs(paths: Collection<String>) {
            paths.forEach { thumbCache.remove(it) }
        }
    }

    class VH(view: View) : RecyclerView.ViewHolder(view) {
        val thumb: ImageView = view.findViewById(R.id.imgThumb)
        val check: View = view.findViewById(R.id.checkIndicator)
        val dot: View = view.findViewById(R.id.dotFilter)
        val filter: TextView = view.findViewById(R.id.tvFilter)
        val meta: TextView = view.findViewById(R.id.tvMeta)
        val time: TextView = view.findViewById(R.id.tvTime)
        val delete: View = view.findViewById(R.id.btnDelete)
        val star: ImageView = view.findViewById(R.id.btnStar)
    }

    /** 是否处于多选模式（长按进入，clearSelection 退出） */
    var selectionMode = false
        private set

    /** 已选中的记录 id 集 */
    val selectedIds = LinkedHashSet<Long>()

    /** 当前选中条目对应的实体（删除时用；随列表刷新自然失效，删除前现取） */
    fun selectedPhotos(): List<PhotoEntity> =
        currentList.filter { it.id in selectedIds }

    /** 退出多选并逐条刷新（比 notifyDataSetChanged 整页重绘少一次全量重绑定） */
    fun clearSelection() {
        if (!selectionMode && selectedIds.isEmpty()) return
        selectionMode = false
        selectedIds.clear()
        refreshAllRows()
        onSelectionChanged(0)
    }

    /**
     * 整表重绘：用 range 版一次声明 [0, itemCount) 全部变化。
     * 原来逐条 notifyItemChanged 会让 200 行同时跑绑定动画，退出多选时肉眼可见地卡一下。
     */
    private fun refreshAllRows() {
        if (itemCount > 0) notifyItemRangeChanged(0, itemCount)
    }

    private fun toggleSelect(photo: PhotoEntity) {
        if (selectedIds.contains(photo.id)) selectedIds.remove(photo.id) else selectedIds.add(photo.id)
        // 全部取消时自动退出多选模式，避免停在"空选择"状态
        if (selectedIds.isEmpty()) {
            selectionMode = false
            refreshAllRows()
        } else {
            val pos = currentList.indexOfFirst { it.id == photo.id }
            if (pos >= 0) notifyItemChanged(pos)
        }
        onSelectionChanged(selectedIds.size)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_photo, parent, false))

    override fun onBindViewHolder(holder: VH, position: Int) {
        val photo = getItem(position)
        // 缩略图走 LruCache + 异步解码（companion object 里的 loadThumb），主线程零磁盘 IO
        loadThumb(holder.thumb, photo.thumbPath, R.drawable.ic_tab_gallery)
        holder.filter.text = com.pixellab.app.image.FilterCatalog.displayName(photo.filterName)
        // 滤镜色标：一眼区分这条记录用了哪类滤镜（色标数据源收拢在 FilterCatalog）
        holder.dot.backgroundTintList =
            ColorStateList.valueOf(com.pixellab.app.image.FilterCatalog.colorOf(photo.filterName))
        holder.meta.text = "${photo.width}×${photo.height} · ${photo.costMs} ms"
        holder.time.text = TIME_FMT.format(Date(photo.createdAt))

        // 星标：点亮 = 实心主色，未点亮 = 淡灰（用 alpha 而非换图标，省一套资源）
        holder.star.alpha = if (photo.starred) 1f else 0.22f

        // 多选勾选指示：选中主色实心，未选透明描边
        if (selectionMode) {
            holder.check.visibility = View.VISIBLE
            holder.check.backgroundTintList = if (photo.id in selectedIds)
                ColorStateList.valueOf(0xFF6366F1.toInt()) else ColorStateList.valueOf(0x00000000)
        } else {
            holder.check.visibility = View.GONE
        }

        // 点击行为随模式切换：普通模式打开，多选模式切换勾选
        holder.itemView.setOnClickListener {
            if (selectionMode) toggleSelect(photo) else onOpen(photo)
        }
        // 长按进入多选并选中当前条目
        holder.itemView.setOnLongClickListener {
            if (!selectionMode) {
                selectionMode = true
                selectedIds.add(photo.id)
                refreshAllRows()
                onSelectionChanged(selectedIds.size)
                true
            } else {
                toggleSelect(photo)
                true
            }
        }
        holder.delete.setOnClickListener { onDelete(photo) }
        holder.star.setOnClickListener { onStar(photo) }
    }
}
