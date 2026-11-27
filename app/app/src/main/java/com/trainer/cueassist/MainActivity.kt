package com.trainer.cueassist

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.*

class MainActivity : Activity() {
    private val reqCapture = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        root.addView(TextView(this).apply {
            text = "CueAssist — продление линии, отскоки и удар по шару.\n" +
                    "1) Нажми «Старт» и разреши показ поверх других окон и запись экрана.\n" +
                    "2) Открой игру (в горизонтали) и целься — оверлей нарисует траекторию.\n" +
                    "Остановить: кнопка «Стоп» в шторке уведомлений."
        })
        fun slider(title: String, key: String): Array<android.view.View> {
            val lbl = TextView(this)
            val sb = SeekBar(this).apply { max = 200; progress = prefs.getInt(key, 100) }
            fun upd() {
                val pct = (sb.progress - 100) / 10f
                lbl.text = "$title: ${if (pct >= 0) "+$pct" else "$pct"}% (от -10% до +10%)"
            }
            upd()
            sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
                    prefs.edit().putInt(key, p).apply(); upd()
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
            return arrayOf(lbl, sb)
        }
        for (v in slider("Борт слева/справа", "cx")) root.addView(v)
        for (v in slider("Борт сверху/снизу", "cy")) root.addView(v)
        val cb = CheckBox(this).apply {
            text = "Отладка (показать найденные шары и границы)"
            isChecked = prefs.getBoolean("dbg", false)
            setOnCheckedChangeListener { _, c -> prefs.edit().putBoolean("dbg", c).apply() }
        }
        val start = Button(this).apply {
            text = "Старт"
            setOnClickListener { startFlow() }
        }
        val stop = Button(this).apply {
            text = "Стоп"
            setOnClickListener { stopService(Intent(this@MainActivity, OverlayService::class.java)) }
        }
        root.addView(cb); root.addView(start); root.addView(stop)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun startFlow() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Разреши «Поверх других окон» и нажми Старт ещё раз", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 2)
        }
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), reqCapture)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == reqCapture && resultCode == RESULT_OK && data != null) {
            val i = Intent(this, OverlayService::class.java)
            i.putExtra("code", resultCode)
            i.putExtra("data", data)
            startForegroundService(i)
            Toast.makeText(this, "Запущено. Открой игру", Toast.LENGTH_SHORT).show()
            moveTaskToBack(true)
        }
    }
}
