package com.vchu.musichaptics

import android.app.Activity
import android.content.Intent
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.widget.*
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private var player: HapticAudioPlayer? = null
    private val dsp = HapticDsp()
    private var selectedUri: Uri? = null
    private var pausedAtMs = 0L
    private var isSeeking = false

    private lateinit var songTitleText: TextView
    private lateinit var statusText: TextView
    private lateinit var timeText: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPauseBtn: Button

    private val handler = Handler(Looper.getMainLooper())
    private val uiTick = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && p.isPlaying) {
                val pos = p.currentPositionMs
                pausedAtMs = pos
                if (!isSeeking) {
                    seekBar.progress = pos.toInt().coerceIn(0, seekBar.max)
                    timeText.text = "${fmtTime(pos)} / ${fmtTime(p.durationMs)}"
                }
                handler.postDelayed(this, 100L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 72, 48, 64)
        }

        root.addView(TextView(this).apply {
            text = "Music Haptics (3-Ch haptic-A)"
            textSize = 21f
            setPadding(0, 0, 0, 12)
        })

        songTitleText = TextView(this).apply {
            text = "No song selected"
            textSize = 15f
            setPadding(0, 8, 0, 16)
        }
        root.addView(songTitleText)

        root.addView(Button(this).apply {
            text = "Pick Song (MP3 / FLAC / OGG / M4A)"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                }
                startActivityForResult(intent, 2001)
            }
        })

        seekBar = SeekBar(this).apply {
            isEnabled = false
            setPadding(0, 24, 0, 8)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) timeText.text = "${fmtTime(p.toLong())} / ${fmtTime(player?.durationMs ?: 0L)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { isSeeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeeking = false
                    val newPos = (sb?.progress ?: 0).toLong()
                    pausedAtMs = newPos
                    if (player?.isPlaying == true) startFrom(newPos)
                }
            })
        }
        root.addView(seekBar)

        timeText = TextView(this).apply {
            text = "0:00 / 0:00"
            textSize = 13f
            setPadding(0, 0, 0, 16)
        }
        root.addView(timeText)

        playPauseBtn = Button(this).apply {
            text = "Play"
            isEnabled = false
            setOnClickListener { togglePlayPause() }
        }
        root.addView(playPauseBtn)

        root.addView(TextView(this).apply { text = "\nHaptic Mode (changes live):"; textSize = 15f })
        val modeGroup = RadioGroup(this)
        listOf(
            "Punchy Beats + Bass Curve",
            "Crisp Beats Only (Sparse)",
            "Smooth Bass Curve Only",
            "Original File Ch3 (for MiRemix/MiHouse)"
        ).forEachIndexed { idx, label ->
            modeGroup.addView(RadioButton(this).apply { id = 600 + idx; text = label })
        }
        modeGroup.check(600)
        modeGroup.setOnCheckedChangeListener { _, checkedId -> dsp.mode = checkedId - 600 }
        root.addView(modeGroup)

        root.addView(TextView(this).apply { text = "\nAudio Stream (try Ringtone if Media has no buzz):"; textSize = 14f })
        val streamGroup = RadioGroup(this)
        listOf(
            "Media Stream" to AudioAttributes.USAGE_MEDIA,
            "Ringtone Stream" to AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
            "Alarm Stream" to AudioAttributes.USAGE_ALARM
        ).forEachIndexed { idx, pair ->
            streamGroup.addView(RadioButton(this).apply {
                id = 700 + idx
                text = pair.first
                tag = pair.second
            })
        }
        streamGroup.check(700)
        streamGroup.setOnCheckedChangeListener { g, checkedId ->
            val usage = g.findViewById<RadioButton>(checkedId).tag as Int
            player?.usageType = usage
            if (player?.isPlaying == true) startFrom(pausedAtMs)
        }
        root.addView(streamGroup)

        addSlider(root, "Strength (20% - 150%)", 130, 65) { dsp.strengthPct = 20 + it }
        addSlider(root, "Beat Sensitivity (0% - 100%)", 100, 55) { dsp.sensitivityPct = it }

        statusText = TextView(this).apply {
            textSize = 12f
            setPadding(0, 28, 0, 0)
            setTextIsSelectable(true)
        }
        root.addView(statusText)
        setContentView(ScrollView(this).apply { addView(root) })

        statusText.text = "Device: ${Build.MODEL} (Android ${Build.VERSION.RELEASE}) | Ready to pick a song."
    }

    private fun addSlider(parent: LinearLayout, label: String, max: Int, start: Int, onChange: (Int) -> Unit) {
        parent.addView(TextView(this).apply { text = "\n$label" })
        parent.addView(SeekBar(this).apply {
            this.max = max
            progress = start
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) { onChange(v) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 2001 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) {}
            selectedUri = uri
            songTitleText.text = queryName(uri)
            prepareSong(uri)
        }
    }

    private fun prepareSong(uri: Uri) {
        stopPlayback()
        pausedAtMs = 0L
        playPauseBtn.isEnabled = false
        seekBar.isEnabled = false
        statusText.text = "Loading track..."

        thread {
            try {
                val p = HapticAudioPlayer(
                    context = this,
                    uri = uri,
                    dsp = dsp,
                    onInfo = { msg -> runOnUiThread { statusText.text = msg } },
                    onCompleted = {
                        runOnUiThread {
                            handler.removeCallbacks(uiTick)
                            pausedAtMs = 0L
                            seekBar.progress = 0
                            playPauseBtn.text = "Play"
                            timeText.text = "0:00 / ${fmtTime(player?.durationMs ?: 0L)}"
                        }
                    },
                    onError = { err ->
                        runOnUiThread {
                            handler.removeCallbacks(uiTick)
                            playPauseBtn.text = "Play"
                            statusText.text = "Error: $err"
                        }
                    }
                )
                val dur = p.probeDuration().coerceAtLeast(1000L)
                runOnUiThread {
                    player = p
                    seekBar.max = dur.toInt()
                    seekBar.progress = 0
                    seekBar.isEnabled = true
                    playPauseBtn.isEnabled = true
                    playPauseBtn.text = "Play"
                    timeText.text = "0:00 / ${fmtTime(dur)}"
                    statusText.text = "Ready (${fmtTime(dur)}) — tap Play!"
                }
            } catch (t: Throwable) {
                runOnUiThread { statusText.text = "Load error: ${t.message}" }
            }
        }
    }

    private fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying) {
            pausedAtMs = p.currentPositionMs
            p.stop()
            handler.removeCallbacks(uiTick)
            playPauseBtn.text = "Play"
        } else {
            startFrom(pausedAtMs)
        }
    }

    private fun startFrom(ms: Long) {
        val p = player ?: return
        p.start(ms)
        playPauseBtn.text = "Pause"
        handler.removeCallbacks(uiTick)
        handler.post(uiTick)
    }

    private fun stopPlayback() {
        handler.removeCallbacks(uiTick)
        player?.stop()
        player = null
    }

    private fun queryName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) return c.getString(idx)
        }
        return uri.lastPathSegment ?: "Selected Song"
    }

    private fun fmtTime(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(sec / 60L, sec % 60L)
    }

    override fun onDestroy() {
        stopPlayback()
        super.onDestroy()
    }
}
