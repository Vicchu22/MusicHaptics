package com.vchu.musichaptics

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.HapticGenerator
import android.net.Uri
import android.os.*
import android.provider.Settings
import android.widget.*

/** Haptic-channel playback test: plays a file through our own MediaPlayer with haptic channels UNMUTED. */
class MainActivity : Activity() {
    private var mp: MediaPlayer? = null
    private lateinit var logV: TextView
    private var usage = AudioAttributes.USAGE_NOTIFICATION_RINGTONE

    private fun log(s: String) { logV.append(s + "\n") }

    private fun stopPlayer() { try { mp?.stop() } catch (_: Throwable) {}; try { mp?.release() } catch (_: Throwable) {}; mp = null }

    private fun play(src: Any, name: String) {
        stopPlayer()
        try {
            val attrs = AudioAttributes.Builder().setUsage(usage)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).setHapticChannelsMuted(false).build()
            val m = MediaPlayer()
            m.setAudioAttributes(attrs)
            if (src is String) m.setDataSource(src) else m.setDataSource(this, src as Uri)
            m.setOnErrorListener { _, w, e -> log("player error $w/$e"); true }
            m.isLooping = true
            m.prepare(); m.start(); mp = m
            log("PLAYING $name  (usage=$usage)  -> do you feel vibration?")
        } catch (t: Throwable) { log("FAILED $name: $t") }
    }

    private fun sys(k: String) = Settings.System.getInt(contentResolver, k, -99)

    private fun safe(name: String, f: () -> Unit) {
        try { f() } catch (t: Throwable) { log("ERROR in $name: $t") }
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        logV = TextView(this).apply { textSize = 12f; setTextIsSelectable(true); setPadding(0, 32, 0, 0) }
        val l = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(48, 96, 48, 48) }
        setContentView(ScrollView(this).apply { addView(l) })
        l.addView(TextView(this).apply { text = "Haptic channel test"; textSize = 22f })
        safe("crash report") {
            val c = getSharedPreferences("crash", MODE_PRIVATE)
            val t = c.getString("t", null)
            if (t != null) {
                l.addView(TextView(this).apply { text = "LAST CRASH (send me this):\n" + t.take(1500); textSize = 11f; setTextIsSelectable(true) })
                c.edit().clear().apply()
            }
        }
        fun btn(t: String, f: () -> Unit) = l.addView(Button(this).apply { text = t; setOnClickListener { f() } })
        l.addView(TextView(this).apply {
            text = "Turn the volume up and make sure the phone is not on silent. Pick an audio type, then play a file. " +
                "Tell me if you hear the sound and if you feel the synced vibration."
        })
        safe("audio type") {
            l.addView(TextView(this).apply { text = "\nAudio type"; textSize = 16f })
            val rg = RadioGroup(this)
            listOf("Ringtone" to AudioAttributes.USAGE_NOTIFICATION_RINGTONE, "Alarm" to AudioAttributes.USAGE_ALARM,
                "Media" to AudioAttributes.USAGE_MEDIA, "Game" to AudioAttributes.USAGE_GAME).forEachIndexed { i, (n, u) ->
                rg.addView(RadioButton(this).apply { text = n; id = 200 + i; tag = u })
            }
            rg.check(200)
            rg.setOnCheckedChangeListener { g, id -> usage = g.findViewById<RadioButton>(id).tag as Int }
            l.addView(rg)
        }
        safe("buttons") {
            listOf("MiHouse", "MiJazz", "MiRemix").forEach { n ->
                btn("Play $n (system file)") { play("/product/media/audio/ringtones/$n.ogg", n) }
            }
            btn("Choose my own file") {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { addCategory(Intent.CATEGORY_OPENABLE); type = "audio/*" }, 5)
            }
            btn("Stop") { stopPlayer(); log("stopped") }
        }
        l.addView(logV)
        safe("phone") { log("Phone: ${Build.MODEL}  Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})") }
        safe("haptic playback") { log("haptic playback supported: ${AudioManager.isHapticPlaybackSupported()}") }
        safe("generator") { log("HapticGenerator available: ${HapticGenerator.isAvailable()}") }
        safe("vibrator") {
            val v = (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
            log("vibrator: has=${v.hasVibrator()} amplitude=${v.hasAmplitudeControl()}")
        }
        safe("ringer") { log("ringer mode: ${getSystemService(AudioManager::class.java).ringerMode}  (2=normal 1=vibrate 0=silent)") }
        safe("settings") {
            listOf("vibrate_when_ringing", "ring_vibration_intensity", "alarm_vibration_intensity", "media_vibration_intensity",
                "notification_vibration_intensity", "haptic_feedback_intensity", "hardware_haptic_feedback_intensity")
                .forEach { log("$it = ${sys(it)}") }
        }
        log("----")
    }

    @Deprecated("simple")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        super.onActivityResult(req, res, data)
        if (req == 5 && res == RESULT_OK && data?.data != null) play(data.data!!, "your file")
    }

    override fun onDestroy() { stopPlayer(); super.onDestroy() }
}
