package com.pixellab.app.ui.settings

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import com.pixellab.app.PixelLabApp
import com.pixellab.app.R
import com.pixellab.app.databinding.FragmentSettingsBinding
import com.pixellab.app.image.FilterPreset
import kotlinx.coroutines.launch

/**
 * 设置页：默认滤镜 / 编辑最长边（性能旋钮）/ 自动分享开关 / 清空历史。
 */
class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!
    private val viewModel: SettingsViewModel by viewModels {
        SettingsViewModel.Factory(requireContext().applicationContext as PixelLabApp)
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, saved: Bundle?): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, saved: Bundle?) {
        viewModel.load()

        // 默认滤镜下拉：枚举所有预设 + 灰度
        val filterNames = FilterPreset.entries.map { it.displayName } + "灰度"
        val filterKeys = FilterPreset.entries.map { it.name } + "GRAYSCALE"
        binding.spinnerFilter.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item, filterNames
        )
        binding.spinnerFilter.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                viewModel.setDefaultFilter(filterKeys[pos])
            }
            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }

        // 编辑长边滑条：直接影响卷积耗时（1280 ≈ 4.7MB，640 ≈ 1.2MB）
        binding.sliderEdge.addOnChangeListener { _, value, fromUser ->
            if (fromUser) viewModel.setEditEdge(value.toInt())
        }

        binding.swAutoShare.setOnCheckedChangeListener { _, checked ->
            viewModel.setAutoShare(checked)
        }

        // 深色模式开关：开 = 强制深色，关 = 强制浅色（首启默认跟随系统）
        binding.swDarkMode.setOnCheckedChangeListener { _, checked ->
            viewModel.setThemeMode(if (checked) "dark" else "light")
        }

        // 界面语言：跟随系统 / 中文 / English（AppCompat 的按应用语言 API，系统级生效）
        val langLabels = listOf(
            getString(R.string.lang_system),
            getString(R.string.lang_zh),
            getString(R.string.lang_en)
        )
        binding.spinnerLanguage.adapter = ArrayAdapter(
            requireContext(), android.R.layout.simple_spinner_dropdown_item, langLabels
        )
        binding.spinnerLanguage.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (pos != currentLangIndex()) applyLanguage(pos)
            }

            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }
        binding.spinnerLanguage.setSelection(currentLangIndex(), false)

        binding.btnAbout.setOnClickListener {
            findNavController().navigate(R.id.action_settings_to_about)
        }

        // 清空历史：先弹确认框（防误删），确认后调 ViewModel
        binding.btnClear.setOnClickListener {
            val count = viewModel.state.value.count
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.settings_clear))
                .setMessage(getString(R.string.settings_clear_confirm, count))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    viewModel.clearAll()
                }
                .show()
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.state.collect { s ->
                    binding.tvCount.text = getString(R.string.settings_count, s.count)
                    binding.tvEdgeValue.text = "${s.editEdge} px"
                    binding.sliderEdge.value = s.editEdge.toFloat()
                    binding.swAutoShare.isChecked = s.autoShare
                    // 只有值真的不同才回写，避免"设 → 触发监听 → 再设"的回环
                    val dark = when (s.themeMode) {
                        "dark" -> true
                        "light" -> false
                        else -> isSystemNight()
                    }
                    if (binding.swDarkMode.isChecked != dark) binding.swDarkMode.isChecked = dark
                    val idx = filterKeys.indexOf(s.defaultFilter)
                    if (idx >= 0 && binding.spinnerFilter.selectedItemPosition != idx) {
                        binding.spinnerFilter.setSelection(idx, false)   // false：不触发回调循环
                    }
                }
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    // ─────────── 语言切换 ───────────

    /** 系统当前是否处于深色（themeMode = system 时用来摆开关位置） */
    private fun isSystemNight(): Boolean =
        (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES

    /** 语言下拉的初始选中位（0 跟随系统 / 1 中文 / 2 English） */
    private fun currentLangIndex(): Int {
        val tags = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        return when {
            tags.isBlank() -> 0
            tags.startsWith("en") -> 2
            else -> 1
        }
    }

    /**
     * 切换界面语言：AppCompat 的按应用语言 API。
     * 传空 LocaleList 表示"跟随系统"；设置后系统会自动重建 Activity，
     * values-en 立即接管文案，不需要自己 finish/recreate。
     */
    private fun applyLanguage(pos: Int) {
        val locales = when (pos) {
            1 -> LocaleListCompat.forLanguageTags("zh-CN")
            2 -> LocaleListCompat.forLanguageTags("en")
            else -> LocaleListCompat.getEmptyLocaleList()
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }
}
