package com.example.shadowlab

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.*

class MainActivity : Activity() {
    private val REQ = 1

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 96, 40, 40)
        }
        setContentView(ScrollView(this).apply { addView(root) })

        root.addView(TextView(this).apply {
            text = "1) Abre primero tu juego.\n2) Vuelve aquí y pulsa Iniciar.\n" +
                "3) En el diálogo elige «Una sola app» y selecciona el juego.\n4) Vuelve al juego."
        })
        root.addView(Button(this).apply {
            text = "Iniciar overlay"; setOnClickListener { start() }
        })
        root.addView(Button(this).apply {
            text = "Detener overlay"
            setOnClickListener { stopService(Intent(this@MainActivity, OverlayService::class.java)) }
        })

        Fx.sliders.forEach { s ->
            root.addView(TextView(this).apply { text = s.label; setPadding(0, 32, 0, 0) })
            root.addView(SeekBar(this).apply {
                max = 100
                progress = ((s.value - s.min) / (s.max - s.min) * 100).toInt()
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: SeekBar?, p: Int, user: Boolean) {
                        s.value = s.min + (s.max - s.min) * p / 100f
                    }
                    override fun onStartTrackingTouch(sb: SeekBar?) {}
                    override fun onStopTrackingTouch(sb: SeekBar?) {}
                })
            })
        }
    }

    private fun start() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            Toast.makeText(this, "Activa el permiso y pulsa Iniciar otra vez", Toast.LENGTH_LONG).show()
            return
        }
        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        val mpm = getSystemService(MediaProjectionManager::class.java)
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == REQ && res == RESULT_OK && data != null) {
            startForegroundService(Intent(this, OverlayService::class.java).apply {
                putExtra("code", res); putExtra("data", data)
            })
        }
    }
}
