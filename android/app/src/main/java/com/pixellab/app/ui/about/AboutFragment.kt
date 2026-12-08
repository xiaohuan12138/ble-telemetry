package com.pixellab.app.ui.about

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.pixellab.app.R
import com.pixellab.app.databinding.FragmentAboutBinding

/**
 * 关于页：版本号 / 作者 / 技术栈 / 开源许可。
 *
 * 版本号从 PackageManager 读，不从代码里写死——改 build.gradle 的 versionName
 * 这里自动跟着变，避免"界面写 1.0.0、安装包是 1.0.1"那种答辩现场对不上的尴尬。
 */
class AboutFragment : Fragment() {

    private var _binding: FragmentAboutBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, saved: Bundle?): View {
        _binding = FragmentAboutBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, saved: Bundle?) {
        binding.btnAboutBack.setOnClickListener { findNavController().popBackStack() }

        val pkg = requireContext().packageManager
        val info = runCatching {
            pkg.getPackageInfo(requireContext().packageName, 0)
        }.getOrNull()
        val versionName = info?.versionName ?: "1.0.0"
        val versionCode = if (android.os.Build.VERSION.SDK_INT >= 28) {
            info?.longVersionCode ?: 1L
        } else {
            @Suppress("DEPRECATION")
            (info?.versionCode ?: 1).toLong()
        }
        binding.tvAboutVersion.text = getString(R.string.about_version, versionName, versionCode)

        binding.tvTechStack.text = getString(R.string.about_tech_body)

        binding.btnLicense.setOnClickListener {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.about_license_title)
                .setMessage(R.string.about_license_body)
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
