package com.pixellab.companion

import android.content.ActivityNotFoundException
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.pixellab.companion.data.PhotoRepository
import com.pixellab.companion.databinding.ActivityCompanionBinding
import com.pixellab.companion.share.CardGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 伴生模块的独立启动入口。
 *
 * 它是第二个可独立安装、独立运行的 App：有自己的 launcher、自己的小组件和
 * FileProvider。数据全部从主 App 的 PhotoProvider 跨进程读取，不复制数据库。
 * 三类状态都有明确 UI：主 App 未安装、已安装但无记录、正常列表。
 */
class CompanionActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCompanionBinding
    private var latestRecords: List<com.pixellab.companion.data.PhotoRecord> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCompanionBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.btnRefresh.setOnClickListener { refresh() }
        binding.btnOpenMain.setOnClickListener { openMainApp() }
        binding.btnShare.setOnClickListener { generateCard() }
    }

    override fun onResume() {
        super.onResume()
        refresh()   // 从主 App 切回来时也能看到最新记录
    }

    private fun refresh() {
        lifecycleScope.launch {
            val installed = withContext(Dispatchers.IO) { PhotoRepository.isMainAppInstalled(this@CompanionActivity) }
            val records = withContext(Dispatchers.IO) { PhotoRepository.loadRecent(this@CompanionActivity, 20) }
            latestRecords = records
            binding.tvStatus.text = when {
                !installed -> getString(R.string.status_no_main_app)
                records.isEmpty() -> getString(R.string.status_empty)
                else -> getString(R.string.status_ok, records.size)
            }
            binding.llRecords.removeAllViews()
            binding.tvEmpty.visibility = if (records.isEmpty()) TextView.VISIBLE else TextView.GONE
            val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
            for (r in records) {
                val tv = TextView(this@CompanionActivity).apply {
                    text = "${if (r.starred) "★ " else ""}${r.filterName}  ${r.width}×${r.height}  ${r.costMs}ms  ${fmt.format(Date(r.createdAt))}"
                    textSize = 14f
                    setTextColor(Color.parseColor("#263238"))
                    setPadding(24, 20, 24, 20)
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_card)
                }
                binding.llRecords.addView(tv)
            }
        }
    }

    private fun openMainApp() {
        val intent = packageManager.getLaunchIntentForPackage(PhotoRepository.MAIN_PACKAGE)
        if (intent == null) {
            toast(getString(R.string.status_no_main_app))
            return
        }
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.status_no_main_app))
        }
    }

    private fun generateCard() {
        val rec = latestRecords.firstOrNull()
        if (rec == null) {
            toast(getString(R.string.toast_no_record))
            return
        }
        binding.btnShare.isEnabled = false
        lifecycleScope.launch {
            val file = withContext(Dispatchers.Default) {
                val thumb = PhotoRepository.loadThumb(this@CompanionActivity, rec.thumbUri, 900)
                val f = CardGenerator.buildCard(this@CompanionActivity, rec, thumb)
                thumb?.recycle()
                f
            }
            binding.btnShare.isEnabled = true
            if (file == null) {
                toast(getString(R.string.toast_card_fail))
            } else {
                try {
                    CardGenerator.share(this@CompanionActivity, file)
                } catch (t: Throwable) {
                    toast(getString(R.string.toast_card_fail))
                }
            }
        }
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }
}
