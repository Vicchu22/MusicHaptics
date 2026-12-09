package com.vchu.musichaptics

import android.app.Activity
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.*
import android.provider.Settings
import android.widget.*

/**
 * Envelope test: plays a Xiaomi ringtone's AUDIO through our own player, and drives the motor with the
 * ringtone's own haptic envelope using the normal Vibrator API (amplitude control), started in sync.
 */
class MainActivity : Activity() {
    private var mp: MediaPlayer? = null
    private lateinit var logV: TextView
    private val h = Handler(Looper.getMainLooper())
    private var stepMs = 20
    private var gainPct = 150
    private var offsetMs = 0

    private fun log(s: String) { logV.append(s + "\n") }
    private fun safe(name: String, f: () -> Unit) { try { f() } catch (t: Throwable) { log("ERROR in $name: $t") } }
    private fun vib() = (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator

    private fun stopAll() {
        h.removeCallbacksAndMessages(null)
        try { mp?.stop() } catch (_: Throwable) {}
        try { mp?.release() } catch (_: Throwable) {}
        mp = null
        try { vib().cancel() } catch (_: Throwable) {}
    }

    /** 100 Hz envelope bytes -> waveform with the chosen step, gain; identical neighbours merged. */
    private fun buildWave(env: ByteArray): VibrationEffect {
        val per = stepMs / 10
        val t = ArrayList<Long>(); val a = ArrayList<Int>()
        var i = 0
        while (i < env.size) {
            var peak = 0
            for (j in i until minOf(i + per, env.size)) peak = maxOf(peak, env[j].toInt() and 0xFF)
            val amp = if (peak == 0) 0 else (peak * gainPct / 100).coerceIn(1, 255)
            if (a.isNotEmpty() && a.last() == amp) t[t.size - 1] = t.last() + stepMs else { t.add(stepMs.toLong()); a.add(amp) }
            i += per
        }
        log("waveform: ${t.size} segments, step ${stepMs}ms, gain ${gainPct}%")
        return VibrationEffect.createWaveform(t.toLongArray(), a.toIntArray(), -1)
    }

    private fun playMi(name: String) {
        stopAll()
        try {
            val wave = buildWave(assets.open("$name.env").readBytes())
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val m = MediaPlayer()
            m.setAudioAttributes(attrs)
            m.setDataSource("/product/media/audio/ringtones/$name.ogg")
            m.setOnCompletionListener { stopAll(); log("finished") }
            m.prepare(); mp = m
            val va = VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM)
            val go = { try { vib().vibrate(wave, va) } catch (t: Throwable) { log("vibrate error: $t") } }
            if (offsetMs >= 0) { m.start(); h.postDelayed({ go() }, offsetMs.toLong()) }
            else { go(); h.postDelayed({ m.start() }, (-offsetMs).toLong()) }
            log("PLAYING $name (offset ${offsetMs}ms) -> how does it feel?")
        } catch (t: Throwable) { log("FAILED $name: $t") }
    }

    private fun slider(l: LinearLayout, label: String, max: Int, start: Int, onChange: (Int) -> Unit) {
        l.addView(TextView(this).apply { text = "\n$label" })
        l.addView(SeekBar(this).apply {
            this.max = max; progress = start
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) { onChange(v) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        logV = TextView(this).apply { textSize = 12f; setTextIsSelectable(true); setPadding(0, 32, 0, 0) }
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        setContentView(ScrollView(this).apply { addView(l) })
        l.addView(TextView(this).apply { text = "Envelope test"; textSize = 22f })
        safe("crash report") {
            val c = getSharedPreferences("crash", MODE_PRIVATE)
            c.getString("t", null)?.let {
                l.addView(TextView(this).apply { text = "LAST CRASH (send me this):\n" + it.take(1500); textSize = 11f; setTextIsSelectable(true) })
                c.edit().clear().apply()
            }
        }
        l.addView(TextView(this).apply {
            text = "Plays the ringtone sound, and vibrates the motor with that ringtone's own vibration shape " +
                "using the normal vibration API. Volume up, not on silent. Compare it with the feel of the real ringtone preview in Settings."
        })
        listOf("MiHouse", "MiJazz", "MiRemix").forEach { n ->
            l.addView(Button(this).apply { text = "Play $n"; setOnClickListener { playMi(n) } })
        }
        l.addView(Button(this).apply { text = "Stop"; setOnClickListener { stopAll(); log("stopped") } })
        l.addView(TextView(this).apply { text = "\nStep size (smaller = finer, but may be rougher)"; textSize = 14f })
        val rg = RadioGroup(this)
        listOf(10, 20, 40).forEachIndexed { i, ms -> rg.addView(RadioButton(this).apply { text = "$ms ms"; id = 300 + i; tag = ms }) }
        rg.check(301)
        rg.setOnCheckedChangeListener { g, id -> stepMs = g.findViewById<RadioButton>(id).tag as Int }
        l.addView(rg)
        slider(l, "Strength (50% - 400%)", 100, 29) { gainPct = 50 + it * 7 / 2 }
        slider(l, "Sync offset: left = vibration earlier, right = later (-150 to +150 ms)", 300, 150) { offsetMs = it - 150 }
        l.addView(logV)
        safe("phone") { log("Phone: ${Build.MODEL}  Android ${Build.VERSION.RELEASE}") }
        safe("vibrator") { log("vibrator amplitude control: ${vib().hasAmplitudeControl()}") }
        safe("ringer") { log("ringer mode: ${getSystemService(AudioManager::class.java).ringerMode}") }
        log("----")
    }

    override fun onDestroy() { stopAll(); super.onDestroy() }
}
