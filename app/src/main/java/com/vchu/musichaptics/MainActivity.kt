package com.vchu.musichaptics

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.*
import android.widget.*

class MainActivity : Activity() {
    private lateinit var status: TextView
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            status.text = "Status: ${Status.msg}\nHits: ${Status.hits}\nBass level: ${"%.3f".format(Status.level)}"
            h.postDelayed(this, 250)
        }
    }

    private fun slider(l: LinearLayout, label: String, key: String, def: Int) {
        val p = getSharedPreferences("cfg", Context.MODE_PRIVATE)
        l.addView(TextView(this).apply { text = "\n$label" })
        l.addView(SeekBar(this).apply {
            max = 100; progress = p.getInt(key, def)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) { p.edit().putInt(key, v).apply() }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        l.addView(TextView(this).apply { text = "Music Haptics"; textSize = 22f })
        l.addView(TextView(this).apply { text = "Play music in Poweramp (or any app), then start here. The phone will tap to the bass and kick drums." })
        status = TextView(this).apply { textSize = 14f; setPadding(0, 24, 0, 24) }
        l.addView(status)
        l.addView(Button(this).apply {
            text = "Start"
            setOnClickListener {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 8)
                } else Toast.makeText(this@MainActivity, "Allow the microphone permission, then tap Start again", Toast.LENGTH_LONG).show()
            }
        })
        l.addView(Button(this).apply { text = "Stop"; setOnClickListener { stopService(Intent(this@MainActivity, CaptureService::class.java)) } })
        slider(l, "Sensitivity (right = more hits)", "sens", 50)
        slider(l, "Strength (right = stronger taps)", "power", 100)
        l.addView(Button(this).apply { text = "Test one tap"; setOnClickListener { Pulse.fire(this@MainActivity, 1f) } })
        l.addView(TextView(this).apply {
            text = "\nIf 'Bass level' stays at 0.000 while music plays, the player is blocking capture."
        })
        setContentView(ScrollView(this).apply { addView(l) })
    }

    override fun onResume() { super.onResume(); h.post(tick) }
    override fun onPause() { super.onPause(); h.removeCallbacks(tick) }

    @Deprecated("simple")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 8 && res == RESULT_OK && data != null) {
            startForegroundService(Intent(this, CaptureService::class.java).putExtra("code", res).putExtra("data", data))
        }
    }
}
