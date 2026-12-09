package com.vchu.musichaptics

import android.app.Activity
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import android.widget.*
import java.io.File

class MainActivity : Activity() {

    private var mp: MediaPlayer? = null
    private var ringtone: Ringtone? = null
    private var selectedUri: Uri? = null
    private var selectedUsage = AudioAttributes.USAGE_NOTIFICATION_RINGTONE

    private lateinit var fileLabel: TextView
    private lateinit var logView: TextView

    private fun log(msg: String) {
        logView.append(msg + "\n")
    }

    private fun stopAll() {
        try { mp?.stop() } catch (_: Throwable) {}
        try { mp?.release() } catch (_: Throwable) {}
        mp = null
        try { ringtone?.stop() } catch (_: Throwable) {}
        ringtone = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 72, 48, 64)
        }

        root.addView(TextView(this).apply {
            text = "Haptic-A MediaPlayer Test (v12)"
            textSize = 21f
            setPadding(0, 0, 0, 12)
        })

        val supported = try { AudioManager.isHapticPlaybackSupported() } catch (_: Throwable) { false }
        val ringerMode = getSystemService(AudioManager::class.java).ringerMode
        root.addView(TextView(this).apply {
            text = "isHapticPlaybackSupported = $supported\nRingerMode = $ringerMode (2=Normal, 1=Vibrate, 0=Silent)\nTurn volume UP and exit Silent mode before testing."
            textSize = 13f
            setPadding(0, 0, 0, 20)
        })

        fileLabel = TextView(this).apply {
            text = "Selected file: (none — pick MiRemix.ogg or MiHouse.ogg)"
            textSize = 14f
            setPadding(0, 0, 0, 12)
        }
        root.addView(fileLabel)

        root.addView(Button(this).apply {
            text = "1. Pick MiRemix.ogg / MiHouse.ogg"
            setOnClickListener {
                val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                }
                startActivityForResult(i, 3001)
            }
        })

        root.addView(TextView(this).apply {
            text = "\nStream Usage (test Ringtone first, then Media):"
            textSize = 14f
        })
        val rg = RadioGroup(this)
        val usages = listOf(
            "Ringtone Stream (USAGE_NOTIFICATION_RINGTONE)" to AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
            "Media Stream (USAGE_MEDIA)" to AudioAttributes.USAGE_MEDIA,
            "Alarm Stream (USAGE_ALARM)" to AudioAttributes.USAGE_ALARM,
            "Notification Stream (USAGE_NOTIFICATION)" to AudioAttributes.USAGE_NOTIFICATION
        )
        usages.forEachIndexed { idx, pair ->
            rg.addView(RadioButton(this).apply {
                id = 800 + idx
                text = pair.first
                tag = pair.second
            })
        }
        rg.check(800)
        rg.setOnCheckedChangeListener { g, checkedId ->
            selectedUsage = g.findViewById<RadioButton>(checkedId).tag as Int
        }
        root.addView(rg)

        root.addView(Button(this).apply {
            text = "2A. Play via MediaPlayer (hapticChannelsMuted=false)"
            setOnClickListener { playWithMediaPlayer() }
        })

        root.addView(Button(this).apply {
            text = "2B. Play via Ringtone API (hapticChannelsMuted=false)"
            setOnClickListener { playWithRingtoneApi() }
        })

        root.addView(Button(this).apply {
            text = "2C. Try Direct System MiRemix.ogg"
            setOnClickListener { playSystemMiRemix() }
        })

        root.addView(Button(this).apply {
            text = "Stop"
            setOnClickListener { stopAll(); log("Stopped.") }
        })

        logView = TextView(this).apply {
            textSize = 12f
            setPadding(0, 24, 0, 0)
            setTextIsSelectable(true)
        }
        root.addView(logView)

        setContentView(ScrollView(this).apply { addView(root) })
        log("Device: ${Build.MODEL} | Android ${Build.VERSION.RELEASE}")
        log("isHapticPlaybackSupported: $supported")
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 3001 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            selectedUri = uri
            val name = queryName(uri)
            fileLabel.text = "Selected file: $name"
            log("Picked: $name")
        }
    }

    private fun buildAttrs(): AudioAttributes {
        return AudioAttributes.Builder()
            .setUsage(selectedUsage)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .setHapticChannelsMuted(false)
            .build()
    }

    private fun playWithMediaPlayer() {
        val uri = selectedUri
        if (uri == null) {
            log("Pick MiRemix.ogg first!")
            return
        }
        stopAll()
        try {
            val attrs = buildAttrs()
            val m = MediaPlayer()
            m.setAudioAttributes(attrs)
            m.setDataSource(this, uri)
            m.setOnErrorListener { _, what, extra ->
                log("MediaPlayer ERROR: what=$what extra=$extra")
                true
            }
            m.setOnCompletionListener { log("MediaPlayer finished.") }
            m.prepare()
            val tracks = try { m.trackInfo.size } catch (_: Throwable) { -1 }
            m.start()
            mp = m
            log("PLAYING MediaPlayer (usage=$selectedUsage, hapticMuted=${attrs.areHapticChannelsMuted()}, tracks=$tracks)")
        } catch (t: Throwable) {
            log("MediaPlayer FAILED: $t")
        }
    }

    private fun playWithRingtoneApi() {
        val uri = selectedUri
        if (uri == null) {
            log("Pick MiRemix.ogg first!")
            return
        }
        stopAll()
        try {
            val attrs = buildAttrs()
            val r = RingtoneManager.getRingtone(this, uri)
            if (r == null) {
                log("RingtoneManager returned null")
                return
            }
            r.audioAttributes = attrs
            r.play()
            ringtone = r
            log("PLAYING Ringtone API (usage=$selectedUsage, hapticMuted=${attrs.areHapticChannelsMuted()})")
        } catch (t: Throwable) {
            log("Ringtone API FAILED: $t")
        }
    }

    private fun playSystemMiRemix() {
        stopAll()
        val paths = listOf(
            "/system/media/audio/ringtones/MiRemix.ogg",
            "/product/media/audio/ringtones/MiRemix.ogg"
        )
        val found = paths.firstOrNull { File(it).exists() }
        if (found == null) {
            log("System MiRemix.ogg not found at standard paths.")
            return
        }
        try {
            val attrs = buildAttrs()
            val m = MediaPlayer()
            m.setAudioAttributes(attrs)
            m.setDataSource(found)
            m.setOnErrorListener { _, what, extra ->
                log("System MP ERROR: what=$what extra=$extra")
                true
            }
            m.setOnCompletionListener { log("System MP finished.") }
            m.prepare()
            m.start()
            mp = m
            log("PLAYING $found (usage=$selectedUsage, hapticMuted=${attrs.areHapticChannelsMuted()})")
        } catch (t: Throwable) {
            log("System MP FAILED: $t")
        }
    }

    private fun queryName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) return c.getString(idx)
        }
        return uri.lastPathSegment ?: "Selected File"
    }

    override fun onDestroy() {
        stopAll()
        super.onDestroy()
    }
}
