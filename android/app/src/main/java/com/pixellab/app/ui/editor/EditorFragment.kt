package com.pixellab.app.ui.editor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.slider.Slider
import com.pixellab.app.PixelLabApp
import com.pixellab.app.R
import com.pixellab.app.databinding.FragmentEditorBinding
import com.pixellab.app.image.FilterCatalog
import com.pixellab.app.share.CardGenerator
import com.pixellab.app.ui.gallery.EditorArgs
import com.pixellab.app.ui.viewer.PhotoViewerDialog
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 编辑页：滤镜/几何变换/OCR/保存/分享。
 * 全部状态来自 EditorViewModel 的 StateFlow，Fragment 只做"渲染 + 转发点击"。
 */
class EditorFragment : Fragment(), CustomKernelDialog.KernelApplier {

    private var _binding: FragmentEditorBinding? = null
    private val binding get() = _binding!!
    private val viewModel: EditorViewModel by viewModels {
        EditorViewModel.Factory(requireContext().applicationContext as PixelLabApp)
    }
    /** "自定义核"芯片不走 selectFilter，而是弹出 9 宫格输入对话框 */
    private val chipAdapter = FilterChipAdapter(
        onSelect = { chip ->
            if (chip.key == "CUSTOM") {
                CustomKernelDialog().show(childFragmentManager, "kernel")
            } else {
                viewModel.selectFilter(chip.key)
            }
        },
        onLongPress = { chip -> togglePin(chip) }
    )

    // ═══ 滤镜浏览器状态：分类折叠 + 关键词 + 常用置顶 ═══
    /** 当前分类（null = 全部） */
    private var activeCategory: com.pixellab.app.image.FilterCatalog.Category? = null
    /** 只看「常用」 */
    private var pinnedOnly = false
    /** 搜索关键词 */
    private var filterQuery = ""
    /** 常用滤镜（置顶顺序，来自 DataStore） */
    private var pinnedKeys: List<String> = emptyList()

    /** 最近一次已展示的"处理后"位图（crossfade 判重用） */
    private var lastAfterShown: android.graphics.Bitmap? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, saved: Bundle?): View {
        _binding = FragmentEditorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, saved: Bundle?) {
        // 从跳转参数拿图片路径并加载（ViewModel 里做了"已加载不重复"保护）
        val args = EditorArgs.from(arguments)
        viewModel.load(args.sourcePath)

        binding.chipRow.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.chipRow.adapter = chipAdapter
        setupFilterBrowser()

        binding.btnApply.setOnClickListener { viewModel.applyFilter() }
        binding.btnReset.setOnClickListener { viewModel.reset() }
        binding.btnUndo.setOnClickListener { viewModel.undo() }
        binding.btnRotate.setOnClickListener { viewModel.rotate() }
        binding.btnCrop11.setOnClickListener { viewModel.crop("1:1") }
        binding.btnCrop43.setOnClickListener { viewModel.crop("4:3") }
        binding.btnCrop169.setOnClickListener { viewModel.crop("16:9") }
        binding.btnOcr.setOnClickListener { viewModel.runOcr() }
        // 保存前先选导出格式：PNG 无损 / JPEG 兼容 / WebP 最小体积
        binding.btnSave.setOnClickListener { showExportFormatDialog() }
        binding.btnRecipeAdd.setOnClickListener {
            val s = viewModel.state.value
            viewModel.addToRecipe()
            val n = viewModel.state.value.recipe.size
            Snackbar.make(
                binding.root,
                getString(R.string.editor_recipe_added, n, FilterCatalog.displayName(s.filterKey)),
                Snackbar.LENGTH_SHORT
            ).show()
        }
        binding.btnRecipeApply.setOnClickListener { viewModel.applyRecipe() }
        binding.tvRecipeChain.setOnLongClickListener { viewModel.removeLastRecipeStep(); true }
        binding.btnCompare.setOnClickListener {
            val base = viewModel.state.value.base ?: return@setOnClickListener
            CompareDialog.newInstance(base).show(childFragmentManager, "compare")
        }
        binding.btnPdf.setOnClickListener { exportPdf() }

        // OCR 结果导出：复制到剪贴板 / 导出为 TXT 并调起分享
        binding.btnOcrCopy.setOnClickListener { copyOcrText() }
        binding.btnOcrExport.setOnClickListener { exportOcrText() }

        // 风格预设：一键套用"滤镜+强度+亮度+对比"组合
        binding.btnStylePreset.setOnClickListener { showStylePresetDialog() }

        // 保存当前配方链到配方库（命名后入库，供任意图复用）
        binding.btnRecipeSave.setOnClickListener { showRecipeSaveDialog() }

        // 图片标注：文字 / 涂鸦 / 马赛克（在底图上叠加像素级修改）
        binding.btnAnnotate.setOnClickListener { showAnnotateDialog() }

        // 配方库：把存过的配方再取回来用（跨图复用，闭环）
        binding.btnRecipeLib.setOnClickListener { showRecipeLibrary() }

        // 九宫格切图：裁方 → 切 3×3 → 一次分享 9 张
        binding.btnNineGrid.setOnClickListener { shareNineGrid() }

        // ML Kit 扩展：人脸隐私打码 / 二维码识别
        binding.btnMaskFaces.setOnClickListener {
            viewModel.maskFaces { count ->
                val msg = if (count == 0) getString(R.string.mask_faces_none)
                else getString(R.string.mask_faces_done, count)
                Snackbar.make(binding.root, msg, Snackbar.LENGTH_SHORT).show()
            }
        }
        binding.btnQrCode.setOnClickListener { scanQrCode() }

        // 色调迁移：选一张参考图，把它的灰度分布迁到当前图（直方图匹配）
        binding.btnHistMatch.setOnClickListener {
            pickReference.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }

        // 滤镜强度：拖动实时显示百分比，松手才触发一次重算（避免连续卷积掉帧）
        binding.sliderStrength.addOnChangeListener { _, v, fromUser ->
            if (fromUser) binding.tvStrengthVal.text = "${(v * 100).toInt()}%"
        }
        binding.sliderStrength.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                viewModel.setStrength(slider.value)
                viewModel.applyFilter()
            }
        })

        // 亮度 / 对比度：线性点操作 y = a·x + b，与滤镜一起在重算管线里生效
        binding.sliderBrightness.addOnChangeListener { _, v, fromUser ->
            if (fromUser) binding.tvBrightnessVal.text = "${v.toInt()}"
        }
        binding.sliderBrightness.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                viewModel.setBrightness(slider.value.toInt())
                viewModel.applyFilter()
            }
        })
        binding.sliderContrast.addOnChangeListener { _, v, fromUser ->
            if (fromUser) binding.tvContrastVal.text = "${v.toInt()}"
        }
        binding.sliderContrast.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: Slider) {}
            override fun onStopTrackingTouch(slider: Slider) {
                viewModel.setContrast(slider.value.toInt())
                viewModel.applyFilter()
            }
        })

        // 点击前后图 → 全屏微信式查看器（捏合缩放 / 双击放大）
        binding.imgAfter.setOnClickListener {
            val s = viewModel.state.value
            val bmp = s.current ?: return@setOnClickListener
            PhotoViewerDialog.newInstance(
                bmp, getString(R.string.editor_viewer_caption,
                    getString(R.string.label_after), filterDisplayName(s.filterKey))
            ).show(childFragmentManager, "viewer_after")
        }
        binding.imgBefore.setOnClickListener {
            val s = viewModel.state.value
            val bmp = s.base ?: return@setOnClickListener
            PhotoViewerDialog.newInstance(
                bmp, getString(R.string.editor_viewer_caption,
                    getString(R.string.label_before), getString(R.string.editor_cost_idle))
            ).show(childFragmentManager, "viewer_before")
        }

        // P4：用"处理前 + 处理后 + 参数"生成对比卡片并调起系统分享
        binding.btnShare.setOnClickListener {
            val s = viewModel.state.value
            val source = s.base ?: return@setOnClickListener
            val result = s.current ?: return@setOnClickListener
            // 卡片生成 = 两次缩放 + 直方图 + 1080×1400 Canvas + PNG 压缩，中端机 200~800ms，
            // 放主线程必掉帧；挪到 Default 池，生成完回主线程调分享面板
            viewLifecycleOwner.lifecycleScope.launch {
                val ready = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    CardGenerator.buildResultCard(requireContext(), source, result, s.filterKey, s.costMs)
                } ?: return@launch
                Snackbar.make(binding.root, R.string.editor_share_ready, Snackbar.LENGTH_SHORT).show()
                CardGenerator.share(requireContext(), ready)
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { s ->
                    // "处理前"对比基准 = base（几何变换后的底图），
                    // 对比滑块左右才是同一张图、同一个坐标系下的前后差异
                    binding.imgBefore.setImageBitmap(s.base)

                    // 结果图 crossfade：只在 Bitmap 真的换了时淡入，重复 collect 不闪
                    if (s.current !== lastAfterShown) {
                        lastAfterShown = s.current
                        binding.imgAfter.setImageBitmap(s.current)
                        binding.imgAfter.alpha = 0f
                        binding.imgAfter.animate().alpha(1f).setDuration(240).start()
                    }

                    // 滑动对比卡：两层像素级对齐，分割线由手势控制
                    binding.compareSlider.setImages(s.base, s.current)

                    binding.progress.visibility = if (s.busy) View.VISIBLE else View.GONE
                    binding.btnUndo.isEnabled = s.canUndo

                    // 横幅参数徽章：尺寸 / 耗时 / 滤镜名
                    val w = s.current?.width ?: 0
                    val h = s.current?.height ?: 0
                    binding.badgeSize.text = if (w > 0) "$w×$h" else "--×--"
                    binding.badgeCost.text =
                        if (s.costMs > 0) getString(R.string.editor_cost_format, s.costMs)
                        else getString(R.string.editor_cost_idle)
                    binding.badgeFilter.text = filterDisplayName(s.filterKey)

                    chipAdapter.selectedKey = s.filterKey

                    // 撤销/还原后把三个滑块与状态快照同步（fromUser=false 不触发重算，避免回环）
                    if (binding.sliderStrength.value != s.strength) binding.sliderStrength.value = s.strength
                    if (binding.sliderBrightness.value != s.brightness.toFloat())
                        binding.sliderBrightness.value = s.brightness.toFloat()
                    if (binding.sliderContrast.value != s.contrast.toFloat())
                        binding.sliderContrast.value = s.contrast.toFloat()
                    binding.tvStrengthVal.text = "${(s.strength * 100).toInt()}%"
                    binding.tvBrightnessVal.text = "${s.brightness}"
                    binding.tvContrastVal.text = "${s.contrast}"

                    // OCR 结果卡：有文字就展开，识别过但没文字显示"空"
                    if (s.ocrText != null) {
                        binding.ocrCard.visibility = View.VISIBLE
                        binding.tvOcr.text = s.ocrText
                    } else {
                        binding.ocrCard.visibility = View.GONE
                    }

                    // 配方链摘要：空链给引导文案，非空显示 "第1步 → 第2步 → …"
                    binding.tvRecipeChain.text = if (s.recipe.isEmpty()) {
                        getString(R.string.editor_recipe_empty)
                    } else {
                        getString(R.string.editor_recipe_chain, s.recipe.size) +
                                com.pixellab.app.image.RecipeChain.summary(s.recipe)
                    }

                    s.savedId?.let {
                        viewModel.clearSaved()
                        // 设置里开了"自动分享"：不静默调面板，而是给一个带"分享"按钮的提示，
                        // 用户点才生成卡片，提示消失后自动回图库
                        if (s.suggestShare && s.base != null && s.current != null) {
                            val shareBase = s.base
                            val shareResult = s.current
                            val bar = Snackbar.make(binding.root, R.string.editor_saved, Snackbar.LENGTH_LONG)
                            bar.setAction(R.string.editor_share_action) {
                                viewLifecycleOwner.lifecycleScope.launch {
                                    val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                                        CardGenerator.buildResultCard(
                                            requireContext(), shareBase, shareResult, s.filterKey, s.costMs
                                        )
                                    } ?: return@launch
                                    CardGenerator.share(requireContext(), file)
                                }
                            }
                            bar.addCallback(object : Snackbar.Callback() {
                                override fun onDismissed(t: Snackbar?, event: Int) {
                                    if (isAdded && view != null) findNavController().popBackStack()
                                }
                            })
                            bar.show()
                        } else {
                            Snackbar.make(binding.root, R.string.editor_saved, Snackbar.LENGTH_SHORT).show()
                            // 保存后回图库（历史上的"编辑已完成"闭环）
                            findNavController().popBackStack()
                        }
                    }
                }
            }
        }
    }

    /** 导出格式三选一：选定后走 save(format)，结果图按所选格式编码落盘 */
    private fun showExportFormatDialog() {
        val choices = arrayOf(
            getString(R.string.export_format_png) to "png",
            getString(R.string.export_format_jpg) to "jpg",
            getString(R.string.export_format_webp) to "webp"
        )
        com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.export_format_title)
            .setItems(choices.map { it.first }.toTypedArray()) { _, which ->
                viewModel.save(choices[which].second)
            }
            .show()
    }

    /** 自定义核对话框回调：拿到 9 个权重直接进管线重算 */
    override fun applyKernel(kernel: FloatArray) {
        viewModel.applyCustomKernel(kernel)
    }

    /**
     * 导出 PDF 实验报告：处理前后对比图 + 参数 + 耗时 + 直方图 + 全套指标一键成文。
     * 统计和 PDF 绘制都在 IO/Default 池跑，主线程只收文件句柄调起分享。
     */
    private fun exportPdf() {
        val s = viewModel.state.value
        val before = s.base ?: return
        val after = s.current ?: return
        binding.progress.visibility = View.VISIBLE
        viewLifecycleOwner.lifecycleScope.launch {
            val file = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                com.pixellab.app.share.ReportGenerator.generate(
                    requireContext(), before, after,
                    s.filterKey, s.strength, s.brightness, s.contrast, s.costMs
                )
            }
            binding.progress.visibility = View.GONE
            Snackbar.make(binding.root, R.string.pdf_ready, Snackbar.LENGTH_SHORT).show()
            // 直接分享刚生成的这一份；不要再调 sharePdfReport（它内部会重新 generate 一份孤儿文件）
            com.pixellab.app.share.ReportGenerator.share(requireContext(), file)
        }
    }

    /** 滤镜显示名：统一走 FilterCatalog（芯片/徽章/历史/PDF 一处维护） */
    private fun filterDisplayName(key: String?): String = FilterCatalog.displayName(key)

    /** OCR 文本复制到系统剪贴板 */
    private fun copyOcrText() {
        val text = viewModel.state.value.ocrText
        if (text.isNullOrBlank()) {
            Toast.makeText(requireContext(), R.string.editor_ocr_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("PixelLab OCR", text))
        Toast.makeText(requireContext(), R.string.ocr_copied, Toast.LENGTH_SHORT).show()
    }

    /**
     * OCR 文本导出为 TXT：写入私有 share/ 目录后经 FileProvider 调起分享。
     * 答辩演示"现场识别 → 一键导出 TXT"闭环；写盘/分享在主线程外完成。
     */
    private fun exportOcrText() {
        val text = viewModel.state.value.ocrText
        if (text.isNullOrBlank()) {
            Toast.makeText(requireContext(), R.string.editor_ocr_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val dir = com.pixellab.app.image.ProcessEngine.shareDir(requireContext())
        val file = java.io.File(dir, "ocr-${System.currentTimeMillis()}.txt")
        viewLifecycleOwner.lifecycleScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                file.writeText(text)
            }
            val uri = FileProvider.getUriForFile(requireContext(), "com.pixellab.app.fileprovider", file)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            Toast.makeText(requireContext(), R.string.ocr_exported, Toast.LENGTH_SHORT).show()
            startActivity(Intent.createChooser(intent, getString(R.string.share_via)))
        }
    }

    /** 风格预设对话框：列出内置组合，选中即套用 */
    private fun showStylePresetDialog() {
        val presets = com.pixellab.app.image.StylePreset.presets
        com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.style_preset_title)
            .setItems(presets.map { it.name }.toTypedArray()) { _, which ->
                val p = presets[which]
                viewModel.applyStylePreset(p.filterKey, p.strength, p.brightness, p.contrast)
                Snackbar.make(
                    binding.root,
                    getString(R.string.style_preset_applied, p.name),
                    Snackbar.LENGTH_SHORT
                ).show()
            }
            .show()
    }

    /** 保存配方对话框：输入名称后入库 */
    private fun showRecipeSaveDialog() {
        if (viewModel.state.value.recipe.isEmpty()) {
            Snackbar.make(binding.root, R.string.recipe_save_empty, Snackbar.LENGTH_SHORT).show()
            return
        }
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.recipe_save_hint)
            setSingleLine()
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.recipe_save_title)
            .setView(input)
            .setPositiveButton(R.string.action_recipe_save) { _, _ ->
                val name = input.text.toString().trim().ifBlank { "配方 ${System.currentTimeMillis() % 10000}" }
                viewModel.saveRecipe(name) { ok ->
                    val msg = if (ok) getString(R.string.recipe_saved, name) else getString(R.string.recipe_save_empty)
                    Snackbar.make(binding.root, msg, Snackbar.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ─────────── 滤镜浏览器：分类标签 / 搜索 / 长按置顶 ───────────

    /** 分类标签的数据项（category=null 且 pinnedOnly=true 表示「常用」） */
    private data class CatChip(
        val label: String,
        val category: com.pixellab.app.image.FilterCatalog.Category?,
        val pinnedOnly: Boolean
    )

    private val catChips = mutableListOf<Pair<CatChip, android.widget.TextView>>()

    private fun setupFilterBrowser() {
        buildCategoryChips()
        binding.etFilterSearch.doAfterTextChanged {
            filterQuery = it?.toString().orEmpty()
            refreshChipList()
        }
        val app = requireContext().applicationContext as PixelLabApp
        // DataStore 里的置顶列表：改了就重排芯片条（用户自定义排序落盘）
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.settings.pinnedFilters.collect { list ->
                    pinnedKeys = list
                    refreshChipList()
                }
            }
        }
    }

    /** 生成分类标签：全部 / 常用 / 各算法分组（只列真正有滤镜的分组） */
    private fun buildCategoryChips() {
        val row = binding.categoryRow
        row.removeAllViews()
        catChips.clear()
        val dm = resources.displayMetrics.density
        val present = com.pixellab.app.image.FilterCatalog.byCategory().keys
        val entries = ArrayList<CatChip>()
        entries.add(CatChip(getString(R.string.filter_cat_all), null, false))
        entries.add(CatChip(getString(R.string.filter_cat_pinned), null, true))
        com.pixellab.app.image.FilterCatalog.categoryOrder
            .filter { it in present }
            .forEach { entries.add(CatChip(it.label, it, false)) }

        entries.forEach { c ->
            val tv = android.widget.TextView(requireContext()).apply {
                text = c.label
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                setPadding((14 * dm).toInt(), (6 * dm).toInt(), (14 * dm).toInt(), (6 * dm).toInt())
                layoutParams = android.widget.LinearLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (8 * dm).toInt() }
                setOnClickListener {
                    activeCategory = c.category
                    pinnedOnly = c.pinnedOnly
                    styleCategoryChips()
                    refreshChipList()
                }
            }
            row.addView(tv)
            catChips.add(c to tv)
        }
        styleCategoryChips()
    }

    private fun styleCategoryChips() {
        catChips.forEach { (c, v) ->
            val on = c.category == activeCategory && c.pinnedOnly == pinnedOnly
            v.setBackgroundResource(if (on) R.drawable.bg_chip_on else R.drawable.bg_chip)
            v.setTextColor(
                ContextCompat.getColor(
                    requireContext(),
                    if (on) android.R.color.white else R.color.text_secondary
                )
            )
        }
    }

    /**
     * 按「分类 + 关键词 + 置顶」重组芯片列表。
     * 排序策略：常用（按用户置顶顺序）在前，其余保持目录顺序——
     * 既让常用随手可点，又不会打乱算法分组的教学顺序。
     */
    private fun refreshChipList() {
        val items = com.pixellab.app.image.FilterCatalog.search(filterQuery)
            .filter { activeCategory == null || it.category == activeCategory }
            .filter { !pinnedOnly || it.key in pinnedKeys }
        val ordered = items.sortedBy {
            val idx = pinnedKeys.indexOf(it.key)
            if (idx < 0) Int.MAX_VALUE else idx
        }
        chipAdapter.submitList(
            ordered.map { item ->
                FilterChip(item.key, if (item.key in pinnedKeys) "★ ${item.label}" else item.label)
            }
        )
        binding.tvFilterEmpty.visibility = if (ordered.isEmpty()) View.VISIBLE else View.GONE
    }

    /** 长按芯片：置顶 / 取消置顶 */
    private fun togglePin(chip: FilterChip) {
        val app = requireContext().applicationContext as PixelLabApp
        val key = chip.key
        val wasPinned = key in pinnedKeys
        val name = chip.label.removePrefix("★ ").trim()
        viewLifecycleOwner.lifecycleScope.launch {
            app.settings.togglePinnedFilter(key)
            Snackbar.make(
                binding.root,
                getString(if (wasPinned) R.string.filter_pin_off else R.string.filter_pin_on, name),
                Snackbar.LENGTH_SHORT
            ).show()
        }
    }

    /**
     * 标注对话框：在底图上叠加文字/涂鸦/马赛克。
     *
     * 作用对象是 base（几何变换后的底图）而不是 current（显示用的滤镜结果）——
     * 标注是像素级修改，必须落在"被重算的源头"上，否则下一次调参数就会被覆盖。
     * 应用后由 ViewModel 在新底图上重算滤镜，与 rotate/crop 同一条路径。
     */
    private fun showAnnotateDialog() {
        val s = viewModel.state.value
        val base = s.base ?: return
        if (s.busy) {
            Snackbar.make(binding.root, R.string.editor_busy, Snackbar.LENGTH_SHORT).show()
            return
        }
        val view = layoutInflater.inflate(R.layout.dialog_annotate, null)
        val canvas = view.findViewById<AnnotateView>(R.id.annotateView)
        canvas.setBitmap(base)
        // 文字模式：点一下画布 → 弹输入框 → 落字到刚才的位置
        canvas.onTextRequest = { _, _ -> promptAnnotateText(canvas) }

        val toggle = view.findViewById<MaterialButtonToggleGroup>(R.id.toggleAnnotateMode)
        toggle.check(R.id.btnModeDraw)
        canvas.mode = AnnotateView.Mode.DRAW
        toggle.addOnButtonCheckedListener { _, id, checked ->
            if (!checked) return@addOnButtonCheckedListener
            canvas.mode = when (id) {
                R.id.btnModeText -> AnnotateView.Mode.TEXT
                R.id.btnModeMosaic -> AnnotateView.Mode.MOSAIC
                else -> AnnotateView.Mode.DRAW
            }
        }

        view.findViewById<View>(R.id.btnAnnotateUndo).setOnClickListener { canvas.undo() }
        buildInkPalette(view.findViewById(R.id.colorRow), canvas)

        com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setView(view)
            .setPositiveButton(R.string.annotate_apply) { _, _ ->
                if (!canvas.canUndo) {
                    Snackbar.make(binding.root, R.string.annotate_empty, Snackbar.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val out = canvas.exportBitmap()
                if (out != null) {
                    viewModel.applyAnnotation(out)
                    Snackbar.make(binding.root, R.string.annotate_applied, Snackbar.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 文字输入框（自定义 View 里套一层带内边距的容器，避免贴着对话框边缘） */
    private fun promptAnnotateText(canvas: AnnotateView) {
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.annotate_text_hint)
            setSingleLine()
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val wrap = android.widget.FrameLayout(requireContext()).apply {
            setPadding(pad, pad / 2, pad, 0)
            addView(
                input,
                android.widget.FrameLayout.LayoutParams(
                    android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                    android.view.ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.annotate_mode_text)
            .setView(wrap)
            .setPositiveButton(R.string.annotate_apply) { _, _ ->
                canvas.commitText(input.text.toString())
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 墨色圆点：选中项描粗环，未选中留一圈极淡的边（白点在白底上也看得见） */
    private fun buildInkPalette(row: android.widget.LinearLayout, canvas: AnnotateView) {
        val palette = intArrayOf(
            0xFFFFFFFF.toInt(), 0xFFFF3B30.toInt(), 0xFFFFCC00.toInt(),
            0xFF34C759.toInt(), 0xFF0A84FF.toInt()
        )
        val dm = resources.displayMetrics.density
        val size = (30 * dm).toInt()
        val gap = (14 * dm).toInt()
        val ring = (3 * dm).toInt()
        val dots = ArrayList<View>()
        palette.forEachIndexed { i, color ->
            val dot = View(requireContext())
            dot.layoutParams = android.widget.LinearLayout.LayoutParams(size, size).apply { marginEnd = gap }
            dot.setOnClickListener {
                canvas.inkColor = color
                dots.forEachIndexed { j, v -> paintDot(v, palette[j], j == i, ring) }
            }
            row.addView(dot)
            dots.add(dot)
            paintDot(dot, color, i == 0, ring)
        }
        canvas.inkColor = palette[0]
    }

    private fun paintDot(v: View, color: Int, selected: Boolean, ring: Int) {
        v.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(color)
            if (selected) setStroke(ring, 0xFF7A7A7A.toInt())
            else setStroke(maxOf(1, ring / 3), 0x33000000)
        }
    }

    /**
     * 配方库：列出已保存的配方，点选即载入当前配方链（之后再点「执行配方」）。
     * 列表来自 Room Flow，删完自动变空；"清空"要二次确认——配方是用户手攒的，不能误删。
     */
    private fun showRecipeLibrary() {
        val list = viewModel.recipes.value
        if (list.isEmpty()) {
            Snackbar.make(binding.root, R.string.recipe_lib_empty, Snackbar.LENGTH_SHORT).show()
            return
        }
        val labels = list.map { r ->
            getString(
                R.string.recipe_steps_fmt,
                r.name,
                com.pixellab.app.image.RecipeChain.fromJson(r.stepsJson).size
            )
        }.toTypedArray()
        com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.recipe_lib_title)
            .setItems(labels) { _, which ->
                val r = list[which]
                viewModel.loadRecipe(r.stepsJson)
                Snackbar.make(
                    binding.root,
                    getString(R.string.recipe_lib_loaded, r.name),
                    Snackbar.LENGTH_SHORT
                ).show()
            }
            .setNeutralButton(R.string.recipe_lib_clear) { _, _ -> confirmClearRecipes(list.size) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmClearRecipes(count: Int) {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.recipe_lib_clear)
            .setMessage(getString(R.string.recipe_lib_clear_confirm, count))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                viewModel.recipes.value.forEach { viewModel.deleteRecipe(it.id) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 九宫格切图分享：拿当前显示结果裁方切 9 块 → 写进 share/ 子目录 → 一次分享 9 张。
     * 用 ACTION_SEND_MULTIPLE：微信/相册都能一次收下 9 张，用户发朋友圈时按顺序挑即可。
     */
    private fun shareNineGrid() {
        val src = viewModel.state.value.current ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val ctx = requireContext()
            val uris = withContext(kotlinx.coroutines.Dispatchers.Default) {
                val cells = com.pixellab.app.image.NineGrid.split(src)
                if (cells.isEmpty()) return@withContext emptyList<android.net.Uri>()
                val dir = java.io.File(
                    com.pixellab.app.image.ProcessEngine.shareDir(ctx),
                    "nine-${System.currentTimeMillis()}"
                ).apply { mkdirs() }
                cells.mapIndexedNotNull { i, bmp ->
                    runCatching {
                        val f = java.io.File(dir, "grid-${i + 1}.jpg")
                        f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 92, it) }
                        bmp.recycle()
                        FileProvider.getUriForFile(ctx, "com.pixellab.app.fileprovider", f)
                    }.getOrNull()
                }
            }
            if (uris.isEmpty()) {
                Snackbar.make(binding.root, R.string.nine_grid_failed, Snackbar.LENGTH_SHORT).show()
                return@launch
            }
            val intent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            startActivity(Intent.createChooser(intent, getString(R.string.nine_grid_chooser)))
        }
    }

    /** 色调迁移的参考图选择器（系统照片选择器，不需要存储权限） */
    private val pickReference = registerForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val ctx = requireContext()
        viewLifecycleOwner.lifecycleScope.launch {
            val path = withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val dir = com.pixellab.app.image.ProcessEngine.imageDir(ctx)
                    val f = java.io.File(dir, "ref-" + System.currentTimeMillis() + ".jpg")
                    ctx.contentResolver.openInputStream(uri)?.use { input ->
                        f.outputStream().use { output -> input.copyTo(output) }
                    }
                    f.absolutePath
                }.getOrNull()
            } ?: return@launch
            viewModel.applyHistogramMatch(path)
            Snackbar.make(binding.root, R.string.hist_match_done, Snackbar.LENGTH_SHORT).show()
        }
    }

    /**
     * 二维码识别结果：弹窗列出全部内容，点「复制内容」进剪贴板。
     * 一个画面里可能有多张码（海报、名片），所以用列表而不是只取第一条。
     */
    private fun scanQrCode() {
        viewModel.readCodes { codes ->
            if (!isAdded) return@readCodes
            if (codes.isEmpty()) {
                Snackbar.make(binding.root, R.string.qr_none, Snackbar.LENGTH_SHORT).show()
                return@readCodes
            }
            val body = codes.joinToString("\n\n")
            com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.qr_result_title)
                .setMessage(body)
                .setPositiveButton(R.string.qr_copy) { _, _ ->
                    val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("qrcode", body))
                    Toast.makeText(requireContext(), R.string.qr_copied, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
