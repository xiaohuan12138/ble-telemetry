package com.pixellab.app.ui.camera

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.navigation.fragment.findNavController
import com.pixellab.app.R
import com.pixellab.app.databinding.FragmentCameraBinding
import java.io.File

/**
 * 相机页（CameraX）。
 *
 * 为什么用 CameraX 而不是 Camera2：CameraX 把 Camera2 的状态机、生命周期绑定、
 * 分辨率选择都替你管了——bindToLifecycle 一个调用，页面销毁自动释放相机。
 *
 * 权限降级：进页先查 CAMERA 权限，没有就请求；被拒 → 显示降级 UI，
 * 提供"重新授权"按钮二次申请，绝不让 App 因权限崩溃。
 *
 * 快门健壮性：
 * - 拍摄中禁用按钮，避免连点产生多次 capture；
 * - 8 秒不回调（模拟器/相机异常时会出现）就恢复按钮并提示改用相册，不让界面卡死；
 * - 拍照回调里 navigate 包了 try/catch，导航失败只提示、不崩溃。
 */
class CameraFragment : Fragment() {

    private var _binding: FragmentCameraBinding? = null
    private val binding get() = _binding!!
    private var imageCapture: ImageCapture? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private var capturing = false
    private var timeoutTask: Runnable? = null

    private val requestPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted -> if (granted) startCamera() else showDenied() }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, saved: Bundle?): View {
        _binding = FragmentCameraBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, saved: Bundle?) {
        val granted = ContextCompat.checkSelfPermission(
            requireContext(), Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) startCamera() else requestPermission.launch(Manifest.permission.CAMERA)

        binding.btnShot.setOnClickListener { takePhoto() }
        binding.btnGrant.setOnClickListener {
            requestPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun showDenied() {
        binding.preview.visibility = View.GONE
        binding.deniedState.visibility = View.VISIBLE
        binding.btnShot.isEnabled = false
        binding.btnGrant.visibility = View.VISIBLE
    }

    private fun startCamera() {
        // ProcessCameraProvider：框架级单例，管理相机的打开/释放
        val future = ProcessCameraProvider.getInstance(requireContext())
        future.addListener({
            // 相机初始化是异步的，回来时页面可能已经销毁
            if (!isAdded || _binding == null) return@addListener
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.preview.surfaceProvider)
            }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)   // 拍照快优先
                .build()

            try {
                // 解绑旧的再绑新的；unbindAll 保证重复进入页面不出 "camera in use"
                provider.unbindAll()
                provider.bindToLifecycle(
                    viewLifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture
                )
                binding.deniedState.visibility = View.GONE
                binding.preview.visibility = View.VISIBLE
                binding.btnShot.isEnabled = true
            } catch (e: Exception) {
                // 模拟器摄像头可能被占用/不支持：降级提示而不是崩溃
                showDenied()
            }
        }, ContextCompat.getMainExecutor(requireContext()))
    }

    private fun takePhoto() {
        if (capturing) return                       // 连点保护
        val capture = imageCapture ?: return
        capturing = true
        binding.btnShot.isEnabled = false
        binding.btnShot.text = getString(R.string.camera_capture)

        val dir = File(requireContext().filesDir, "pixellab").apply { mkdirs() }
        val file = File(dir, "cam-${System.currentTimeMillis()}.jpg")
        val opts = ImageCapture.OutputFileOptions.Builder(file).build()

        // 相机一直不出帧时（黑屏、被占用）回调可能永远不来，兜底恢复界面
        val task = Runnable {
            if (!capturing) return@Runnable
            capturing = false
            if (!isAdded || _binding == null) return@Runnable
            binding.btnShot.isEnabled = true
            binding.btnShot.text = getString(R.string.gallery_camera)
            toast(getString(R.string.camera_timeout))
        }
        timeoutTask = task
        mainHandler.postDelayed(task, 8000)

        capture.takePicture(
            opts,
            ContextCompat.getMainExecutor(requireContext()),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(out: ImageCapture.OutputFileResults) {
                    mainHandler.removeCallbacks(task)
                    if (!capturing) return          // 已超时处理过，避免重复跳转
                    capturing = false
                    // 拍照是异步的：回调回来时用户可能已经返回上一页（Fragment 已 detach），
                    // 此时 requireContext()/findNavController() 会抛 IllegalStateException
                    if (!isAdded || _binding == null) return
                    binding.btnShot.isEnabled = true
                    binding.btnShot.text = getString(R.string.gallery_camera)
                    // 拍完直接进编辑页，把照片路径传过去
                    gotoEditor(file.absolutePath)
                }

                override fun onError(e: ImageCaptureException) {
                    mainHandler.removeCallbacks(task)
                    if (!capturing) return
                    capturing = false
                    if (!isAdded || _binding == null) return
                    binding.btnShot.isEnabled = true
                    binding.btnShot.text = getString(R.string.gallery_camera)
                    toast("拍照失败：${e.message}")
                }
            }
        )
    }

    /**
     * 拍照成功 → 编辑页。
     * navigate 本身在导航图缺 action、或 Fragment 状态已保存时会抛异常，
     * 这里吞掉并提示：照片已经落盘，不该因为一次跳转失败把 App 崩掉。
     */
    private fun gotoEditor(path: String) {
        val nav = findNavController()
        if (nav.currentDestination?.id != R.id.camera) return   // 用户已离开，直接放弃
        try {
            nav.navigate(R.id.action_camera_to_editor, bundleOf("path" to path, "id" to -1L))
        } catch (e: Exception) {
            toast(getString(R.string.camera_saved_no_editor))
        }
    }

    private fun toast(msg: String) {
        if (!isAdded) return
        Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
    }

    override fun onDestroyView() {
        timeoutTask?.let { mainHandler.removeCallbacks(it) }
        timeoutTask = null
        capturing = false
        super.onDestroyView()
        _binding = null
    }
}
