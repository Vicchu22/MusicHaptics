package com.vchu.musichaptics

import android.app.Activity
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.audiofx.HapticGenerator
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.View
import android.widget.*
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private var mediaPlayer: MediaPlayer? = null
    private lateinit var hapticPlayer: HapticPlayer
    private var selectedUri: Uri? = null
    private var events: List<HapticEvent> = emptyList()
    private var nextEventIdx = 0
    private var isSeeking = false

    private var mixMode = 0
    private var bassSens = 55
    private var detailSens = 50
    private var masterGain = 1.0f
    private var syncOffsetMs = 0L

    private lateinit var songTitleText: TextView
    private lateinit var statusText: TextView
    private lateinit var timeText: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPauseBtn: Button

    private val handler = Handler(Looper.getMainLooper())
    private val syncTick = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null && mp.isPlaying) {
                val pos = mp.currentPosition.toLong()
                if (!isSeeking) {
                    seekBar.progress = pos.toInt()
                    timeText.text = "${fmtTime(pos)} / ${fmtTime(mp.duration.toLong())}"
                }

                val targetPos = pos + syncOffsetMs
                // Catch up if needed without firing stale bursts
                while (nextEventIdx < events.size && events[nextEventIdx].timeMs < targetPos - 45L) {
                    nextEventIdx++
                }
                if (nextEventIdx < events.size && events[nextEventIdx].timeMs <= targetPos) {
                    val ev = events[nextEventIdx]
                    hapticPlayer.fire(ev.kind, ev.strength, masterGain)
                    nextEventIdx++
                }
                handler.postDelayed(this, 10L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hapticPlayer = HapticPlayer(this)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 72, 48, 64)
        }

        root.addView(TextView(this).apply {
            text = "Music Haptics Player"
            textSize = 22f
            setPadding(0, 0, 0, 12)
        })

        songTitleText = TextView(this).apply {
            text = "No song selected"
            textSize = 15f
            setPadding(0, 8, 0, 16)
        }
        root.addView(songTitleText)

        val pickBtn = Button(this).apply {
            text = "Pick Song (MP3 / FLAC / OGG / M4A)"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                }
                startActivityForResult(intent, 2001)
            }
        }
        root.addView(pickBtn)

        seekBar = SeekBar(this).apply {
            isEnabled = false
            setPadding(0, 24, 0, 8)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) timeText.text = "${fmtTime(p.toLong())} / ${fmtTime(sb?.max?.toLong() ?: 0L)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { isSeeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeeking = false
                    mediaPlayer?.let { mp ->
                        val p = sb?.progress ?: 0
                        mp.seekTo(p)
                        nextEventIdx = findEventIndex(p.toLong() + syncOffsetMs)
                    }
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

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        playPauseBtn = Button(this).apply {
            text = "Play"
            isEnabled = false
            setOnClickListener { togglePlayPause() }
        }
        val reanalyzeBtn = Button(this).apply {
            text = "Re-Analyze"
            setOnClickListener { selectedUri?.let { loadAndAnalyze(it) } }
        }
        btnRow.addView(playPauseBtn)
        btnRow.addView(reanalyzeBtn)
        root.addView(btnRow)

        // Mix Mode selector
        root.addView(TextView(this).apply { text = "
Vibration Mix Mode:"; textSize = 15f })
        val rg = RadioGroup(this)
        listOf("Mixed (Punchy + Bass Buzz)", "Punchy Beats Only", "Bass Focus").forEachIndexed { idx, label ->
            rg.addView(RadioButton(this).apply {
                id = 500 + idx
                text = label
            })
        }
        rg.check(500)
        rg.setOnCheckedChangeListener { _, checkedId -> mixMode = checkedId - 500 }
        root.addView(rg)

        addSlider(root, "Strength (30% - 100%)", 70, 70) { masterGain = (30 + it) / 100f }
        addSlider(root, "Bass Sensitivity (tap Re-Analyze after)", 100, bassSens) { bassSens = it }
        addSlider(root, "Detail / Melody Sensitivity (tap Re-Analyze after)", 100, detailSens) { detailSens = it }
        addSlider(root, "Sync Offset (-150 ms to +150 ms)", 300, 150) { syncOffsetMs = (it - 150).toLong() }

        statusText = TextView(this).apply {
            textSize = 12f
            setPadding(0, 28, 0, 0)
            setTextIsSelectable(true)
        }
        root.addView(statusText)

        setContentView(ScrollView(this).apply { addView(root) })

        val hgOk = try { HapticGenerator.isAvailable() } catch (_: Throwable) { false }
        statusText.text = "Device: ${Build.MODEL} (Android ${Build.VERSION.RELEASE})
" +
            "HapticGenerator: $hgOk | Thud: ${hapticPlayer.hasThud} | Click: ${hapticPlayer.hasClick} | Amp: ${hapticPlayer.hasAmplitude}"
    }

    private fun addSlider(parent: LinearLayout, label: String, max: Int, start: Int, onChange: (Int) -> Unit) {
        parent.addView(TextView(this).apply { text = "
$label" })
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
            selectedUri = uri
            songTitleText.text = queryName(uri)
            loadAndAnalyze(uri)
        }
    }

    private fun loadAndAnalyze(uri: Uri) {
        stopPlayback()
        playPauseBtn.isEnabled = false
        seekBar.isEnabled = false
        statusText.text = "Analyzing audio frequencies..."

        thread {
            try {
                val res = SongAnalyzer.analyze(this, uri, mixMode, bassSens, detailSens)
                val mp = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    setDataSource(this@MainActivity, uri)
                    prepare()
                    setOnCompletionListener {
                        handler.removeCallbacks(syncTick)
                        hapticPlayer.cancel()
                        playPauseBtn.text = "Play"
                        seekBar.progress = 0
                        nextEventIdx = 0
                    }
                }

                val thuds = res.events.count { it.kind == HapticKind.THUD || it.kind == HapticKind.HEAVY }
                val clicks = res.events.count { it.kind == HapticKind.CLICK || it.kind == HapticKind.TICK }
                val buzzes = res.events.count { it.kind == HapticKind.BASS_BUZZ }

                runOnUiThread {
                    mediaPlayer = mp
                    events = res.events
                    nextEventIdx = 0
                    seekBar.max = mp.duration
                    seekBar.progress = 0
                    seekBar.isEnabled = true
                    playPauseBtn.isEnabled = true
                    playPauseBtn.text = "Play"
                    timeText.text = "0:00 / ${fmtTime(mp.duration.toLong())}"
                    statusText.text = "Ready! ${res.events.size} haptic cues " +
                        "(Punchy: $thuds, Detail: $clicks, Bass Buzz: $buzzes)
" +
                        "Thud=${hapticPlayer.hasThud}, Click=${hapticPlayer.hasClick}, Amp=${hapticPlayer.hasAmplitude}"
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    statusText.text = "Error loading song: ${t.message}"
                }
            }
        }
    }

    private fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            mp.pause()
            handler.removeCallbacks(syncTick)
            hapticPlayer.cancel()
            playPauseBtn.text = "Play"
        } else {
            nextEventIdx = findEventIndex(mp.currentPosition.toLong() + syncOffsetMs)
            mp.start()
            playPauseBtn.text = "Pause"
            handler.post(syncTick)
        }
    }

    private fun stopPlayback() {
        handler.removeCallbacks(syncTick)
        hapticPlayer.cancel()
        try { mediaPlayer?.stop() } catch (_: Throwable) {}
        try { mediaPlayer?.release() } catch (_: Throwable) {}
        mediaPlayer = null
    }

    private fun findEventIndex(timeMs: Long): Int {
        var lo = 0
        var hi = events.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (events[mid].timeMs < timeMs) lo = mid + 1 else hi = mid
        }
        return lo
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
