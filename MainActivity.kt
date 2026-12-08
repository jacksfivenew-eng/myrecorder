package com.myrecorder.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import java.io.File
import android.media.MediaPlayer

class MainActivity : Activity() {
    private lateinit var status: TextView
    private lateinit var list: LinearLayout
    private val requestCapture = 1001
    private var player: MediaPlayer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 18)
            setBackgroundColor(0xFFF4F7F6.toInt())
        }
        val title = TextView(this).apply {
            text = "🎙 ریکوردر من\nMy Recorder"
            textSize = 25f; gravity = Gravity.CENTER; setTextColor(0xFF104C42.toInt())
            setPadding(8, 8, 8, 22)
        }
        status = TextView(this).apply {
            text = "آماده ضبط صدای داخلی گوشی"
            textSize = 16f; gravity = Gravity.CENTER
            setPadding(8, 14, 8, 18)
        }
        val start = Button(this).apply {
            text = "شروع ضبط صدای داخلی"
            setOnClickListener {
                val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
                @Suppress("DEPRECATION")
                startActivityForResult(mgr.createScreenCaptureIntent(), requestCapture)
            }
        }
        val stop = Button(this).apply {
            text = "توقف ضبط"
            setOnClickListener {
                startService(Intent(this@MainActivity, RecorderService::class.java).setAction(RecorderService.ACTION_STOP))
                status.text = "درخواست توقف ارسال شد"
                refreshFiles()
            }
        }
        val refresh = Button(this).apply {
            text = "به‌روزرسانی فهرست ضبط‌ها"
            setOnClickListener { refreshFiles() }
        }
        val heading = TextView(this).apply {
            text = "فایل‌های ضبط‌شده (برای پخش لمس، برای تغییر نام یا حذف نگه‌دارید)"
            textSize = 14f; setPadding(4, 20, 4, 8); setTextColor(0xFF263A36.toInt())
        }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply { addView(list) }
        root.addView(title); root.addView(status); root.addView(start); root.addView(stop)
        root.addView(refresh); root.addView(heading)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        setContentView(root)
        refreshFiles()
    }

    @Deprecated("Deprecated in Android")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == requestCapture) {
            if (resultCode == RESULT_OK && data != null) {
                val i = Intent(this, RecorderService::class.java).apply {
                    action = RecorderService.ACTION_START
                    putExtra(RecorderService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(RecorderService.EXTRA_DATA, data)
                }
                startForegroundService(i)
                status.text = "در حال آماده‌سازی ضبط صدای داخلی…"
            } else status.text = "مجوز ضبط صادر نشد"
        }
    }

    private fun recordingsDir(): File = File(getExternalFilesDir(null), "Recordings").apply { mkdirs() }

    private fun refreshFiles() {
        if (!::list.isInitialized) return
        list.removeAllViews()
        val files = recordingsDir().listFiles()?.filter { it.isFile && it.extension == "m4a" }?.sortedByDescending { it.lastModified() } ?: emptyList()
        if (files.isEmpty()) {
            list.addView(TextView(this).apply { text = "هنوز فایلی ضبط نشده است."; setPadding(8, 12, 8, 12) })
        }
        files.forEach { file ->
            val row = TextView(this).apply {
                text = "♫  ${file.name}\n    ${file.length() / 1024} KB"
                textSize = 15f; setPadding(12, 14, 12, 14); setTextColor(0xFF173D35.toInt())
                setOnClickListener { playFile(file) }
                setOnLongClickListener { showFileMenu(file); true }
            }
            list.addView(row)
            val divider = View(this).apply { setBackgroundColor(0xFFD8E2DE.toInt()) }
            list.addView(divider, LinearLayout.LayoutParams(-1, 1))
        }
    }

    private fun playFile(file: File) {
        try {
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(file.absolutePath)
                setOnCompletionListener { it.release(); player = null }
                prepare(); start()
            }
            status.text = "در حال پخش: ${file.name}"
        } catch (e: Exception) {
            status.text = "پخش فایل ممکن نشد: ${e.message}"
        }
    }

    private fun showFileMenu(file: File) {
        val options = arrayOf("تغییر نام", "حذف")
        AlertDialog.Builder(this).setTitle(file.name).setItems(options) { _, which ->
            if (which == 0) {
                val input = EditText(this).apply { setText(file.nameWithoutExtension) }
                AlertDialog.Builder(this).setTitle("نام جدید").setView(input)
                    .setPositiveButton("ذخیره") { _, _ ->
                        val name = input.text.toString().trim().replace(Regex("[^\\p{L}\\p{N}_ -]"), "")
                        if (name.isNotBlank()) file.renameTo(File(file.parentFile, "$name.m4a"))
                        refreshFiles()
                    }.setNegativeButton("انصراف", null).show()
            } else {
                AlertDialog.Builder(this).setMessage("این فایل حذف شود؟")
                    .setPositiveButton("حذف") { _, _ -> file.delete(); refreshFiles() }
                    .setNegativeButton("انصراف", null).show()
            }
        }.show()
    }

    override fun onDestroy() {
        player?.release(); player = null
        super.onDestroy()
    }
}
