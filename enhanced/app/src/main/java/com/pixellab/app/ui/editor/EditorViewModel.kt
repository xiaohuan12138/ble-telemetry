package com.pixellab.app.ui.editor

import android.content.ComponentCallbacks2
import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.pixellab.app.PixelLabApp
import com.pixellab.app.data.db.PhotoEntity
import com.pixellab.app.data.db.RecipeEntity
import com.pixellab.app.image.FilterPreset
import com.pixellab.app.image.PrivacyTools
import com.pixellab.app.image.ProcessEngine
import com.pixellab.app.image.RecipeChain
import com.pixellab.app.image.RecipeStep
import com.pixellab.app.image.Transformer
import com.pixellab.app.widget.RecentWidgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.tasks.await

/**
 * 编辑页状态（参数快照模型）。
 *
 * 关键设计：滤镜效果由 (filterKey, strength, brightness, contrast) 这组参数
 * **完整决定**，每次都基于 base 重算而不是在 current 上叠加——
 *   1. 强度 50% 连按两次 = 一次 100%（幂等，不会越叠越深）；
 *   2. 换滤镜/调参数天然覆盖旧效果，无"不可逆"的叠加历史；
 *   3. 旋转/裁剪后滤镜自动重算，不会因为几何变换而丢失。
 *
 * 三层图像：
 *   source —— 最初打开的原图，永远不动（还原的基准）
 *   base   —— 几何变换（旋转/裁剪）后的底图，滤镜作用对象
 *   current—— base + 滤镜参数重算的结果，展示用
 *
 * Bitmap 放在 ViewModel 里：旋转屏幕重建 Activity/Fragment 时图片不重新解码。
 */
data class EditorState(
    val source: Bitmap? = null,      // 处理前（还原基准）
    val base: Bitmap? = null,        // 几何变换后的底图（滤镜作用对象）
    val current: Bitmap? = null,     // 处理后（base + 参数重算的结果）
    val filterKey: String = "SHARPEN",
    val customKernel: FloatArray? = null, // 自定义卷积核（filterKey == CUSTOM 时生效）
    val strength: Float = 1f,        // 滤镜强度 0~1（lerp 混合系数）
    val brightness: Int = 0,         // 亮度偏移 -100~100
    val contrast: Int = 0,           // 对比度 0~100（增益 0.5~1.5）
    val costMs: Long = 0,            // 最近一次处理耗时
    val recipe: List<RecipeStep> = emptyList(), // 配方链：已组合、待执行的滤镜步骤
    val busy: Boolean = false,       // 卷积/识别进行中
    val ocrText: String? = null,     // ML Kit 识别结果
    val savedId: Long? = null,       // 保存成功后的历史记录 id
    val canUndo: Boolean = false,    // 撤销栈非空
    /** 源图在私有目录里的路径；已落盘就复用，避免每次保存都新写一份 PNG */
    val persistedSourcePath: String? = null,
    /** 保存成功且设置里开了"自动分享"→ 让 UI 弹带分享按钮的提示 */
    val suggestShare: Boolean = false
)

class EditorViewModel(private val app: PixelLabApp) :
    ViewModel(), ComponentCallbacks2 {

    init {
        // 注册到 Application：系统内存紧张时能直接回调本 ViewModel 清撤销栈。
        // onCleared 里注销，避免 ViewModel 销毁后回调泄漏。
        app.registerComponentCallbacks(this)
    }

    private val _state = MutableStateFlow(EditorState())
    val state: StateFlow<EditorState> = _state.asStateFlow()

    /** 编辑最长边：设置页可调，默认 1280 */
    private var maxEdge = 1280

    /**
     * 撤销栈：每次修改性操作（应用滤镜/旋转/裁剪/还原）前压入完整快照。
     * 只存 Bitmap 引用和参数副本，不拷贝像素，压栈本身零开销。
     */
    private data class Snapshot(
        val base: Bitmap?,
        val current: Bitmap?,
        val filterKey: String,
        val customKernel: FloatArray?,
        val strength: Float,
        val brightness: Int,
        val contrast: Int
    ) {
        /**
         * 手写参数比较：data class 自动生成的 equals 对 FloatArray 字段是**引用比较**，
         * 自定义核每次都 new 一个新数组 → 内容完全相同也被判为不同，幂等判重对 CUSTOM 失效
         * （连点两次"应用"会重复卷积、重复压栈）。这里对 customKernel 用内容比较。
         * base/current 是 Bitmap 引用比较（同一张底图才算同一快照），与默认一致。
         */
        fun sameParamsAs(o: Snapshot): Boolean =
            base === o.base &&
                    filterKey == o.filterKey &&
                    strength == o.strength &&
                    brightness == o.brightness &&
                    contrast == o.contrast &&
                    (customKernel === o.customKernel ||
                            (customKernel != null && o.customKernel != null &&
                                    customKernel.contentEquals(o.customKernel)))
    }
    private val undoStack = ArrayDeque<Snapshot>(MAX_UNDO)

    /** 最近一次成功"应用"的参数快照（current 置 null）：同参数重复点击直接跳过，幂等零开销 */
    private var lastApplied: Snapshot? = null

    /**
     * 当前正在跑的重算任务。
     * 连点"应用"/快速拖滑块会产生多个全图卷积并发，最后一个赢、前面的全白算；
     * 这里保存句柄，新任务启动前 cancel 旧任务（配合 ProcessEngine.parallelSplit 的
     * 可中断等待 + runInterruptible，取消是真正停算而不是弃结果）。
     */
    private var workJob: Job? = null

    /** 修改操作前压栈；栈满丢最旧的一步 */
    private fun pushUndo(s: EditorState) {
        if (undoStack.size >= MAX_UNDO) undoStack.removeFirst()
        undoStack.addLast(
            Snapshot(s.base, s.current, s.filterKey, s.customKernel, s.strength, s.brightness, s.contrast)
        )
    }

    /** 撤销一步：弹出最近的快照恢复（滤镜参数 + 底图 + 结果图一起回退） */
    fun undo() {
        val snap = undoStack.removeLastOrNull() ?: return
        lastApplied = null   // 回退后允许以相同参数重新应用
        _state.value = _state.value.copy(
            base = snap.base,
            current = snap.current,
            filterKey = snap.filterKey,
            customKernel = snap.customKernel,
            strength = snap.strength,
            brightness = snap.brightness,
            contrast = snap.contrast,
            ocrText = null,
            canUndo = undoStack.isNotEmpty()
        )
    }

    /** 打开一张源图（路径来自图库跳转 / 相机拍摄） */
    fun load(path: String) {
        if (_state.value.source != null) return   // 已加载（旋转屏幕恢复），不重复解码
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            val bmp = withContext(Dispatchers.IO) {
                maxEdge = app.settings.editMaxEdge.first()
                ProcessEngine.loadForEdit(path, maxEdge)
            }
            // 设置页的"默认滤镜"真正生效：进编辑页就是用户选的算法，而不是固定锐化
            val defaultFilter = app.settings.defaultFilter.first()
            undoStack.clear()
            lastApplied = null
            // 图库/相机传进来的路径本身就在私有目录里 —— 直接记下来复用，
            // 保存时不用把同一张源图重新编码落一份新文件
            val reusable = path.takeIf { java.io.File(it).exists() }
            _state.value = EditorState(
                source = bmp, base = bmp, current = bmp,
                filterKey = defaultFilter, persistedSourcePath = reusable
            )
        }
    }

    /** 切换选中滤镜（只改选中态，点"应用"才真算）；切换时清掉自定义核残留 */
    fun selectFilter(key: String) {
        _state.value = _state.value.copy(
            filterKey = key,
            customKernel = if (key == "CUSTOM") _state.value.customKernel else null
        )
    }

    /**
     * 自定义卷积核：用户在 9 宫格对话框输入 9 个数 → 生成新滤镜。
     * 把"通用 3×3 引擎"的通用性真正暴露出来——锐化/边缘/浮雕/模糊
     * 全部只是同一个卷积的不同权重组合，用户改数字就能亲眼验证。
     */
    fun applyCustomKernel(kernel: FloatArray) {
        _state.value = _state.value.copy(filterKey = "CUSTOM", customKernel = kernel)
        applyFilter()
    }

    /** 更新滤镜强度（只记值，松手后由 Fragment 触发重算） */
    fun setStrength(v: Float) {
        _state.value = _state.value.copy(strength = v)
    }

    /** 更新亮度偏移（-100~100，松手后由 Fragment 触发重算） */
    fun setBrightness(v: Int) {
        _state.value = _state.value.copy(brightness = v)
    }

    /** 更新对比度（0~100，松手后由 Fragment 触发重算） */
    fun setContrast(v: Int) {
        _state.value = _state.value.copy(contrast = v)
    }

    // ═══════════════════ 配方链（多滤镜管道） ═══════════════════

    /**
     * 把当前参数 (filterKey, strength, brightness, contrast) 追加为配方链的一步，
     * 然后把参数复位到默认——用户接着挑下一个滤镜继续"调一步、加一步"。
     * lastApplied 置空，保证复位后相同参数也能再次应用（跨步不判重）。
     */
    fun addToRecipe() {
        val s = _state.value
        val step = RecipeStep(s.filterKey, s.strength, s.brightness, s.contrast)
        _state.value = s.copy(
            recipe = s.recipe + step,
            filterKey = "SHARPEN", strength = 1f, brightness = 0, contrast = 0,
            customKernel = null
        )
        lastApplied = null
    }

    /** 撤掉最后加入的一步（加错时的兜底，不动已显示的图像） */
    fun removeLastRecipeStep() {
        val s = _state.value
        if (s.recipe.isEmpty()) return
        _state.value = s.copy(recipe = s.recipe.dropLast(1))
    }

    /** 清空整条配方链 */
    fun clearRecipe() {
        _state.value = _state.value.copy(recipe = emptyList())
    }

    /**
     * 套用风格预设：一次性设置 滤镜+强度+亮度+对比 并重算。
     * 与 applyFilter 的区别是"参数整体替换"而非"沿用当前参数"，
     * 因此自己控撤销栈（压入旧状态）、自己重算，不走 applyFilter 的幂等分支。
     */
    fun applyStylePreset(filterKey: String, strength: Float, brightness: Int, contrast: Int) {
        val s = _state.value
        val base = s.base ?: return
        pushUndo(s)
        lastApplied = Snapshot(base, null, filterKey, null, strength, brightness, contrast)
        _state.value = s.copy(
            filterKey = filterKey, strength = strength,
            brightness = brightness, contrast = contrast, recipe = emptyList()
        )
        workJob?.cancel()
        workJob = viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            val (bmp, cost) = runInterruptible(Dispatchers.Default) {
                ProcessEngine.applyFilter(base, filterKey, strength, brightness, contrast, null)
            }
            _state.value = _state.value.copy(current = bmp, costMs = cost, busy = false, canUndo = true)
        }
    }

    /**
     * 把当前配方链命名存进配方库（Room recipes 表）。
     * 空链不保存，回调 false 让 UI 提示先攒步骤。
     */
    fun saveRecipe(name: String, onDone: (Boolean) -> Unit) {
        val steps = _state.value.recipe
        if (steps.isEmpty() || name.isBlank()) { onDone(false); return }
        viewModelScope.launch {
            app.db.recipeDao().insert(
                RecipeEntity(
                    name = name.trim(),
                    stepsJson = RecipeChain.toJson(steps),
                    createdAt = System.currentTimeMillis()
                )
            )
            onDone(true)
        }
    }

    /** 载入配方库中的一条配方到当前编辑会话（替换现有配方链） */
    fun loadRecipe(stepsJson: String) {
        val steps = RecipeChain.fromJson(stepsJson)
        if (steps.isEmpty()) return
        _state.value = _state.value.copy(recipe = steps)
    }

    /** 配方库列表（编辑页「配方库」对话框用，随数据变化自动刷新） */
    val recipes: StateFlow<List<RecipeEntity>> = app.db.recipeDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 删除一条配方 */
    fun deleteRecipe(id: Long) {
        viewModelScope.launch { app.db.recipeDao().deleteById(id) }
    }

    /**
     * 执行配方链：从 base 出发按顺序跑完全部步骤（RecipeChain.apply 内部
     * 逐步调用 ProcessEngine.applyFilter，复用单步同一条管线）。
     * 压撤销栈——链执行结果同样可以一键回退。
     */
    fun applyRecipe() {
        val s = _state.value
        val base = s.base ?: return
        if (s.recipe.isEmpty()) return
        pushUndo(s)
        lastApplied = null
        workJob?.cancel()   // 旧的重算立即让位
        workJob = viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            val (bmp, cost) = runInterruptible(Dispatchers.Default) {
                RecipeChain.apply(base, s.recipe)
            }
            _state.value = _state.value.copy(
                current = bmp, costMs = cost, busy = false, canUndo = true
            )
        }
    }

    /**
     * 按"base + 完整参数快照"重算结果。
     * Dispatchers.Default：CPU 密集的卷积放到默认并行池（线程数 = CPU 核数），
     * 主线程只收结果更新 UI——图片再大界面也不卡。
     */
    fun applyFilter() {
        val s = _state.value
        val base = s.base ?: return
        // 幂等判重：参数快照与上次应用完全相同且已有结果 → 直接跳过
        // （"强度 50% 连按两次"既不叠加、也不重复卷积/压栈）
        val target = Snapshot(base, null, s.filterKey, s.customKernel, s.strength, s.brightness, s.contrast)
        // 用 sameParamsAs 而非 ==：== 对 customKernel(FloatArray) 是引用比较，
        // 自定义核内容相同但对象不同会被误判为"参数变了"，幂等失效。
        if (lastApplied?.sameParamsAs(target) == true && s.current != null && s.current !== s.base) return
        pushUndo(s)
        lastApplied = target
        workJob?.cancel()   // 拖滑块/连点：只保留最后一次重算
        workJob = viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            val (bmp, cost) = runInterruptible(Dispatchers.Default) {
                ProcessEngine.applyFilter(
                    base, s.filterKey, s.strength, s.brightness, s.contrast, s.customKernel
                )
            }
            _state.value = _state.value.copy(
                current = bmp, costMs = cost, busy = false, canUndo = true
            )
        }
    }

    /**
     * 旋转 90°：先压栈，再更新 base，然后基于新 base 自动重算滤镜结果——
     * 几何变换不会丢掉已调好的滤镜效果（参数快照模型的直接收益）。
     */
    fun rotate() {
        val s = _state.value
        val src = s.base ?: return
        // 几何变换是"从 base 出发"的替换型操作：上一次还没算完就再点，
        // 两次都读同一个 base，第二次会覆盖第一次的结果，但撤销栈压了两格——
        // 用户要按两次才回到原点。直接忽略进行中的重复请求。
        if (workJob?.isActive == true) return
        pushUndo(s)
        workJob = viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)   // 与 applyFilter 一致：几何变换+重算期间显示进度
            val base = withContext(Dispatchers.Default) { ProcessEngine.rotate(src) }
            val (bmp, cost) = runInterruptible(Dispatchers.Default) {
                ProcessEngine.applyFilter(base, s.filterKey, s.strength, s.brightness, s.contrast, s.customKernel)
            }
            _state.value = _state.value.copy(
                base = base, current = bmp, costMs = cost,
                busy = false, ocrText = null, canUndo = true
            )
        }
    }

    /** 居中裁剪：同 rotate，压栈 → 更新 base → 重算 */
    fun crop(ratio: String) {
        val s = _state.value
        val src = s.base ?: return
        if (workJob?.isActive == true) return   // 同 rotate：避免并发几何变换压两格撤销栈
        pushUndo(s)
        workJob = viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)   // 与 rotate/applyFilter 一致：计算期间显示进度
            val base = withContext(Dispatchers.Default) { ProcessEngine.crop(src, ratio) }
            val (bmp, cost) = runInterruptible(Dispatchers.Default) {
                ProcessEngine.applyFilter(base, s.filterKey, s.strength, s.brightness, s.contrast, s.customKernel)
            }
            _state.value = _state.value.copy(
                base = base, current = bmp, costMs = cost,
                busy = false, ocrText = null, canUndo = true
            )
        }
    }

    /**
     * 标注结果回写：标注属于"底图像素级修改"，走与 rotate/crop 完全相同的路径——
     * 压栈 → 新底图 → 在新底图上重算滤镜。
     *
     * 为什么不直接改 current：current 是 base + 参数的派生结果，随时会被下一次
     * 参数调整整张重算覆盖掉；只有写进 base，标注才会真正留下来，并且后续
     * 调滤镜/旋转/裁剪都不会丢。（若写 current 并同时保留参数，下一次重算会
     * 在"已带滤镜的图"上再套一次滤镜——双重处理。）
     *
     * @param annotated 标注画布导出的位图，尺寸须与当前 base 一致
     */
    fun applyAnnotation(annotated: Bitmap) {
        val s = _state.value
        if (s.base == null) return
        if (workJob?.isActive == true) return   // 同 rotate：别在重算途中再压一格撤销栈
        pushUndo(s)
        lastApplied = null
        workJob = viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            val (bmp, cost) = runInterruptible(Dispatchers.Default) {
                ProcessEngine.applyFilter(
                    annotated, s.filterKey, s.strength, s.brightness, s.contrast, s.customKernel
                )
            }
            _state.value = _state.value.copy(
                base = annotated, current = bmp, costMs = cost,
                busy = false, ocrText = null, canUndo = true
            )
        }
    }

    /**
     * 直方图匹配（色调迁移）：把参考图的亮度分布映射到当前底图上。
     *
     * 与滤镜的区别：滤镜是"逐像素统一公式"，直方图匹配是"整图分布对齐"——
     * 拿两张图的 CDF 反查 LUT，低对比的原图可以借参考图的分布把层次拉开。
     * 结果同样写回 base（像素级修改），再按当前参数重算滤镜。
     */
    fun applyHistogramMatch(refPath: String) {
        val s = _state.value
        val base = s.base ?: return
        if (workJob?.isActive == true) return
        pushUndo(s)
        lastApplied = null
        workJob = viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            val matched = withContext(Dispatchers.Default) {
                // 参考图只用来统计分布，缩到 640 解码即可（省内存，分布几乎不变）
                val ref = ProcessEngine.loadForEdit(refPath, 640)
                    ?: return@withContext null
                val result = ProcessEngine.matchHistogram(base, ref).first
                if (ref !== result) ref.recycle()
                result
            }
            if (matched == null) {
                _state.value = _state.value.copy(busy = false)
                return@launch
            }
            val (bmp, cost) = runInterruptible(Dispatchers.Default) {
                ProcessEngine.applyFilter(
                    matched, s.filterKey, s.strength, s.brightness, s.contrast, s.customKernel
                )
            }
            _state.value = _state.value.copy(
                base = matched, current = bmp, costMs = cost,
                busy = false, ocrText = null, canUndo = true
            )
        }
    }

    /**
     * 人脸打码：ML Kit 检测 → 框内马赛克 → 作为新底图重算滤镜。
     * 与标注同一条路径（写 base 而不是 current），保证后续调参不覆盖打码结果。
     * @param onDone 回调检测到的人脸数；0 表示这张图没有人脸
     */
    fun maskFaces(onDone: (Int) -> Unit) {
        val s = _state.value
        val base = s.base ?: return
        if (workJob?.isActive == true) return
        pushUndo(s)
        lastApplied = null
        workJob = viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            // 检测是 ML Kit 的 native 推理，不可中断 → 用 withContext 而非 runInterruptible
            val (masked, count) = withContext(Dispatchers.Default) { PrivacyTools.maskFaces(base) }
            val (bmp, cost) = runInterruptible(Dispatchers.Default) {
                ProcessEngine.applyFilter(
                    masked, s.filterKey, s.strength, s.brightness, s.contrast, s.customKernel
                )
            }
            _state.value = _state.value.copy(
                base = masked, current = bmp, costMs = cost,
                busy = false, ocrText = null, canUndo = true
            )
            onDone(count)
        }
    }

    /** 二维码/条码识别：识别用户当前看到的结果图（预览里有的码才算） */
    fun readCodes(onDone: (List<String>) -> Unit) {
        val src = _state.value.current ?: _state.value.base ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            val codes = withContext(Dispatchers.Default) {
                runCatching { PrivacyTools.readCodes(src) }.getOrDefault(emptyList())
            }
            _state.value = _state.value.copy(busy = false)
            onDone(codes)
        }
    }

    /**
     * ML Kit 中文识别器：真正用到时才创建的懒加载单例。
     *
     * 用可空变量而非 by lazy：by lazy 的委托在 onCleared 里访问 close() 时会
     * **反向触发初始化**——用户全程没点 OCR，退出编辑页反而加载一遍 native
     * 模型再立刻 close，白付几十毫秒和一份 native 内存。可空变量保证只有
     * 真正跑过 OCR 才创建，没用过就是 null，onCleared 什么也不做。
     */
    private var ocrRecognizer: com.google.mlkit.vision.text.TextRecognizer? = null

    private fun requireOcrRecognizer() =
        ocrRecognizer ?: com.google.mlkit.vision.text.TextRecognition.getClient(
            com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions.Builder().build()
        ).also { ocrRecognizer = it }

    /** 释放 ML Kit 识别器的 native 资源（仅当确实加载过才释放） */
    override fun onCleared() {
        app.unregisterComponentCallbacks(this)
        ocrRecognizer?.close()
        ocrRecognizer = null
        trimUndoStack()   // 退出编辑页即释放撤销栈持有的 Bitmap 引用
        super.onCleared()
    }

    // ── 低内存兜底：撤销栈持有全尺寸 Bitmap 引用，紧张时优先释放 ─────────────
    /** 清空撤销栈并同步 UI 的 canUndo（不把 current/base 一起清，画面仍在） */
    private fun trimUndoStack() {
        if (undoStack.isEmpty()) return
        undoStack.clear()
        lastApplied = null
        _state.value = _state.value.copy(canUndo = false)
    }

    override fun onTrimMemory(level: Int) {
        // 系统明确要求回收内存（后台/低水位）时丢弃撤销历史；
        // 仅 TRIM_UI_* 轻度提示不动，避免频繁清栈影响正常使用。
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) trimUndoStack()
    }

    @Suppress("DEPRECATION")   // ComponentCallbacks2 继承的回调
    override fun onLowMemory() = trimUndoStack()

    @Suppress("DEPRECATION")   // 同上：本类不关心配置变化
    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    /** 还原到最初打开的样子（压栈后清空几何与全部参数，还原本身也可撤销） */
    fun reset() {
        val s = _state.value
        pushUndo(s)
        lastApplied = null
        _state.value = s.copy(
            base = s.source, current = s.source,
            filterKey = "SHARPEN", strength = 1f, brightness = 0, contrast = 0,
            recipe = emptyList(),
            ocrText = null, costMs = 0, canUndo = true
        )
    }

    /**
     * ML Kit 中文离线识别。
     * InputImage.fromBitmap 直接喂 Bitmap（不需要再走文件），
     * 模型是 bundled 的，无网可用。
     */
    fun runOcr() {
        val bmp = _state.value.current ?: return
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true)
            val text = withContext(Dispatchers.Default) {
                val image = com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0)
                // Task.await()（来自 coroutines-play-services）把回调转 suspend，避免手写嵌套
                requireOcrRecognizer().process(image).await().text
            }
            _state.value = _state.value.copy(busy = false, ocrText = text.ifBlank { null })
        }
    }

    /**
     * 保存：结果图 + 缩略图落盘 → 写 Room → 通知桌面小组件刷新。
     * @param format 结果图导出格式 "png"/"jpg"/"webp"（保存前由格式对话框选定）；
     *               源图与缩略图固定 PNG/JPEG——源图要无损基准，缩略图只要小。
     * photoId >= 0 表示"在已有记录上继续编辑"，这里统一新增一条记录
     * （处理链的每一步都可追溯，也符合"历史记录"语义）。
     */
    fun save(format: String = "png") {
        val s = _state.value
        val bmp = s.current ?: return
        viewModelScope.launch {
            // 源图已经落过盘就复用原路径——同一张图编辑 5 次不再产生 5 份副本
            val sourcePath = s.persistedSourcePath?.takeIf { java.io.File(it).exists() }
                ?: withContext(Dispatchers.IO) {
                    ProcessEngine.saveBitmap(app, s.source!!, "src")
                }
            val resultPath = withContext(Dispatchers.IO) {
                ProcessEngine.saveBitmap(app, bmp, "result", format)
            }
            val thumbPath = withContext(Dispatchers.IO) {
                val thumb = Transformer.makeThumbnail(bmp)
                ProcessEngine.saveBitmap(app, thumb, "thumb", "jpg")
            }
            val id = app.db.photoDao().insert(
                PhotoEntity(
                    sourcePath = sourcePath,
                    resultPath = resultPath,
                    thumbPath = thumbPath,
                    filterName = s.filterKey,
                    opsJson = buildOpsJsonWithRecipe(s),
                    ocrText = s.ocrText,
                    width = bmp.width,
                    height = bmp.height,
                    costMs = s.costMs,
                    createdAt = System.currentTimeMillis()
                )
            )
            RecentWidgetProvider.notifyDataChanged(app)   // 让内嵌桌面小组件立刻拿到新图
            // "自动分享"不是静默调起分享面板（很骚扰），而是保存后给一个带分享按钮的提示
            val autoShare = app.settings.autoShare.first()
            _state.value = _state.value.copy(
                savedId = id, persistedSourcePath = sourcePath, suggestShare = autoShare
            )
        }
    }

    /** 保存提示展示后清掉标记，避免旋转屏幕重复弹 */
    fun clearSaved() {
        _state.value = _state.value.copy(savedId = null, suggestShare = false)
    }

    /**
     * 操作序列 JSON：单步参数 + 配方链步骤一起落库。
     * 链步骤扁平化成 stepN 项（"CANNY,1.0,0,0"），不往 v 里嵌 JSON——
     * buildOpsJson 不做转义，值必须保持"枚举名和数字"的既有契约。
     */
    private fun buildOpsJsonWithRecipe(s: EditorState): String {
        val ops = mutableListOf(
            "filter" to s.filterKey,
            "strength" to s.strength.toString(),
            "brightness" to s.brightness.toString(),
            "contrast" to s.contrast.toString()
        )
        s.recipe.forEachIndexed { i, st ->
            ops += "step${i + 1}" to "${st.filterKey},${st.strength},${st.brightness},${st.contrast}"
        }
        return ProcessEngine.buildOpsJson(*ops.toTypedArray())
    }

    /** 手工依赖注入的工厂：ViewModelProvider 通过它拿带参构造的 ViewModel */
    companion object {
        /**
         * 撤销深度上限：栈里存的是 Bitmap 引用（不拷像素，压栈零开销），
         * 但引用本身让旧 Bitmap 无法被 GC 回收——10 步 + source/base/current
         * 最坏十几个 5MB 级 Bitmap，低端机接近内存上限；5 步在体验与水位间取平衡。
         */
        private const val MAX_UNDO = 5

        fun Factory(app: PixelLabApp) = object : androidx.lifecycle.ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>): T =
                EditorViewModel(app) as T
        }
    }
}
