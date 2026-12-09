package com.vchu.musichaptics

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.os.*
import android.view.ViewGroup
import android.widget.*

class MainActivity : Activity() {
    private lateinit var status: TextView
    private val h = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            status.text = "Status: ${Status.msg}\nHits  bass: ${Status.hitsL}   mid: ${Status.hitsM}   high: ${Status.hitsH}\nBass level: ${"%.3f".format(Status.level)}"
            h.postDelayed(this, 250)
        }
    }
    private val prefs by lazy { getSharedPreferences("cfg", Context.MODE_PRIVATE) }

    private fun slider(l: LinearLayout, label: String, key: String, def: Int) {
        l.addView(TextView(this).apply { text = "\n$label" })
        l.addView(SeekBar(this).apply {
            max = 100; progress = prefs.getInt(key, def)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) { prefs.edit().putInt(key, v).apply() }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    private fun preview() {
        val set = EffectSet(this, prefs.getInt("style", 0))
        listOf(0 to 3, 0 to 2, 2 to 1, 2 to 1, 0 to 3, 1 to 2, 2 to 1, 0 to 1).forEachIndexed { i, (b, t) ->
            h.postDelayed({ Pulse.play(this, set.get(b, t)) }, i * 230L)
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        fun btn(t: String, f: () -> Unit) = l.addView(Button(this).apply { text = t; setOnClickListener { f() } })
        l.addView(TextView(this).apply { text = "Music Haptics"; textSize = 22f })
        status = TextView(this).apply { textSize = 14f; setPadding(0, 24, 0, 24) }
        l.addView(status)
        btn("Start") {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS), 1)
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED)
                startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 8)
            else Toast.makeText(this, "Allow the microphone permission, then tap Start again", Toast.LENGTH_LONG).show()
        }
        btn("Stop") { stopService(Intent(this, CaptureService::class.java)) }

        l.addView(CheckBox(this).apply {
            text = "System haptic engine (experimental): let Android's own audio-to-haptics generate the vibration. Stop and Start again after changing."
            isChecked = prefs.getBoolean("engine", false)
            setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean("engine", v).apply() }
        })
        slider(l, "Engine audio volume (0 = silent; raise only if you feel nothing)", "evol", 0)
        l.addView(TextView(this).apply { text = "\nVibration style (used when the engine is off)"; textSize = 16f })
        val rg = RadioGroup(this)
        listOf("Punchy", "Soft", "Springy", "Buzzy").forEachIndexed { i, n -> rg.addView(RadioButton(this).apply { text = n; id = 100 + i }) }
        rg.check(100 + prefs.getInt("style", 0))
        rg.setOnCheckedChangeListener { _, id -> prefs.edit().putInt("style", id - 100).apply() }
        l.addView(rg, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        btn("Preview this style") { preview() }

        slider(l, "Bass sensitivity (right = more hits)", "sens", 50)
        slider(l, "Extra detail: hi-hats, cymbals, shakers (0 = off)", "detail", 40)
        l.addView(CheckBox(this).apply {
            text = "Also react to snare/toms range (may react to voice)"; isChecked = prefs.getBoolean("mid", false)
            setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean("mid", v).apply() }
        })

        l.addView(TextView(this).apply { text = "\nBuilt-in effects on this phone (greyed = unsupported):" })
        listOf(
            "Tick" to android.os.VibrationEffect.EFFECT_TICK, "Click" to android.os.VibrationEffect.EFFECT_CLICK,
            "Heavy click" to android.os.VibrationEffect.EFFECT_HEAVY_CLICK, "Double click" to android.os.VibrationEffect.EFFECT_DOUBLE_CLICK
        ).forEach { (n, id) ->
            l.addView(Button(this).apply {
                text = n; isEnabled = Pulse.effectOk(this@MainActivity, id)
                setOnClickListener { Pulse.play(this@MainActivity, android.os.VibrationEffect.createPredefined(id)) }
            })
        }
        l.addView(TextView(this).apply { text = "\nIf 'Bass level' stays 0.000 while music plays, the player is blocking capture." })
        setContentView(ScrollView(this).apply { addView(l) })
    }

    override fun onResume() { super.onResume(); h.post(tick) }
    override fun onPause() { super.onPause(); h.removeCallbacks(tick) }

    @Deprecated("simple")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 8 && res == RESULT_OK && data != null)
            startForegroundService(Intent(this, CaptureService::class.java).putExtra("code", res).putExtra("data", data))
    }
}
