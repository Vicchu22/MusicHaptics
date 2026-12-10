package com.vchu.musichaptics

import android.app.Activity
import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.*
import android.view.View
import android.widget.*
import java.io.File

/** Plays a tone through MediaPlayer and drives the motor with a generated RichTap pattern, in sync. */
class MainActivity : Activity() {
    private var mp: MediaPlayer? = null
    private var sdk: RichTapSdk? = null
    private lateinit var logV: TextView
    private lateinit var spinner: Spinner
    private var mode = "balanced"
    private var offsetMs = 0
    private fun log(s: String) { logV.append(s + "\n") }
    private fun safe(n: String, f: () -> Unit) { try { f() } catch (t: Throwable) { log("ERROR in $n: $t") } }

    private fun audioPath(name: String): String? =
        listOf("/product/media/audio/ringtones/$name.ogg", "/system/media/audio/ringtones/$name.ogg")
            .firstOrNull { File(it).exists() }

    private fun stopAll() {
        safe("stop haptics") { sdk?.stop() }
        try { mp?.stop() } catch (_: Throwable) {}
        try { mp?.release() } catch (_: Throwable) {}
        mp = null
    }

    private fun prepare() {
        stopAll()
        val name = spinner.selectedItem as String
        val path = audioPath(name)
        if (path == null) { log("$name: audio file not found on this phone"); return }
        safe("prepare $name") {
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).setHapticChannelsMuted(false).build()
            val m = MediaPlayer(); m.setAudioAttributes(attrs); m.setDataSource(path); m.prepare()
            m.setOnCompletionListener { safe("stop haptics") { sdk?.stop() }; log("finished") }
            mp = m
            val he = File(filesDir, "current.he")
            assets.open("he/${name}_$mode.he").use { i -> he.outputStream().use { o -> i.copyTo(o) } }
            val s = sdk ?: RichTapSdk(this, { (mp?.currentPosition ?: 0) + offsetMs }, { mp?.duration ?: 0 }).also { sdk = it }
            s.reset(); s.setData(he, 255, 0); s.prepare()
            log("ready: $name ($mode)")
        }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        logV = TextView(this).apply { textSize = 12f; setTextIsSelectable(true); setPadding(0, 32, 0, 0) }
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        setContentView(ScrollView(this).apply { addView(l) })
        l.addView(TextView(this).apply { text = "Haptic Player (RichTap)"; textSize = 22f })
        safe("crash report") {
            val c = getSharedPreferences("crash", MODE_PRIVATE)
            c.getString("t", null)?.let {
                l.addView(TextView(this).apply { text = "LAST CRASH (send me this):\n" + it.take(1500); textSize = 11f; setTextIsSelectable(true) })
                c.edit().clear().apply()
            }
        }
        l.addView(TextView(this).apply {
            text = "Pick a tone and a style, tap Load, then Play. Compare with the tone's real preview in Settings. Volume up."
        })
        val names = assets.list("he")!!.map { it.substringBefore("_") }.distinct().sorted()
        spinner = Spinner(this).apply { adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item, names) }
        l.addView(spinner)
        l.addView(TextView(this).apply { text = "\nStyle: Bass = kicks and bass notes. Balanced = + body of the music. Detail = + highs." })
        val rg = RadioGroup(this)
        listOf("bass", "balanced", "detail").forEachIndexed { i, n -> rg.addView(RadioButton(this).apply { text = n; id = 400 + i; tag = n }) }
        rg.check(401)
        rg.setOnCheckedChangeListener { g, id -> mode = g.findViewById<RadioButton>(id).tag as String }
        l.addView(rg)
        fun btn(t: String, f: () -> Unit) = l.addView(Button(this).apply { text = t; setOnClickListener { f() } })
        btn("Load") { prepare() }
        btn("Play") { safe("play") { mp?.start(); sdk?.start() ?: log("tap Load first") } }
        btn("Pause") { safe("pause") { mp?.pause(); sdk?.pause() } }
        btn("Stop") { stopAll(); log("stopped") }
        l.addView(TextView(this).apply { text = "\nSync offset: left = vibration earlier, right = later (-300 to +300 ms). Tap Load after changing." })
        l.addView(SeekBar(this).apply {
            max = 600; progress = 300
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) { offsetMs = v - 300 }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
        l.addView(logV)
        safe("sdk check") {
            val s = RichTapSdk(this, { (mp?.currentPosition ?: 0) + offsetMs }, { mp?.duration ?: 0 })
            sdk = s; log("SDK loaded. RichTap supported by this phone: ${s.supported()}")
        }
        log("----")
    }

    override fun onDestroy() { stopAll(); safe("release") { sdk?.release() }; super.onDestroy() }
}
