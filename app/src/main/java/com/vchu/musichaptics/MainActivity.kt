package com.vchu.musichaptics

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.widget.*
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private var streamPlayer: PcmStreamPlayer? = null
    private lateinit var hapticPlayer: HapticPlayer
    private var selectedUri: Uri? = null
    private var songDurationMs = 0L
    private var pausedAtMs = 0L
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
            val sp = streamPlayer
            if (sp != null && sp.isPlaying) {
                val pos = sp.currentPositionMs
                if (!isSeeking) {
                    seekBar.progress = pos.toInt().coerceIn(0, seekBar.max)
                    timeText.text = "${fmtTime(pos)} / ${fmtTime(songDurationMs)}"
                }

                val targetPos = pos + syncOffsetMs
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
                    if (fromUser) timeText.text = "${fmtTime(p.toLong())} / ${fmtTime(songDurationMs)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { isSeeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeeking = false
                    val newPos = (sb?.progress ?: 0).toLong()
                    pausedAtMs = newPos
                    nextEventIdx = findEventIndex(newPos + syncOffsetMs)
                    if (streamPlayer?.isPlaying == true) {
                        startFrom(newPos)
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

        root.addView(TextView(this).apply { text = "\nVibration Mix Mode:"; textSize = 15f })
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

        statusText.text = "Device: ${Build.MODEL} (Android ${Build.VERSION.RELEASE})\n" +
            "Prebaked Heavy=${hapticPlayer.hasPreHeavy} | Click=${hapticPlayer.hasPreClick} | Tick=${hapticPlayer.hasPreTick} | Amp=${hapticPlayer.hasAmplitude}"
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
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: Throwable) {}
            selectedUri = uri
            songTitleText.text = queryName(uri)
            loadAndAnalyze(uri)
        }
    }

    private fun loadAndAnalyze(uri: Uri) {
        stopPlayback()
        pausedAtMs = 0L
        playPauseBtn.isEnabled = false
        seekBar.isEnabled = false
        statusText.text = "Analyzing audio frequencies..."

        thread {
            try {
                val res = SongAnalyzer.analyze(this, uri, mixMode, bassSens, detailSens)
                val dur = if (res.durationMs > 0L) res.durationMs else (res.events.lastOrNull()?.timeMs ?: 30_000L)
                val sp = PcmStreamPlayer(
                    context = this,
                    uri = uri,
                    durationMs = dur,
                    onPositionMs = { pos -> pausedAtMs = pos },
                    onCompleted = {
                        runOnUiThread {
                            handler.removeCallbacks(syncTick)
                            hapticPlayer.cancel()
                            pausedAtMs = 0L
                            nextEventIdx = 0
                            seekBar.progress = 0
                            playPauseBtn.text = "Play"
                            timeText.text = "0:00 / ${fmtTime(songDurationMs)}"
                        }
                    },
                    onError = { err ->
                        runOnUiThread {
                            handler.removeCallbacks(syncTick)
                            hapticPlayer.cancel()
                            playPauseBtn.text = "Play"
                            statusText.text = "Playback error: $err"
                        }
                    }
                )

                val thuds = res.events.count { it.kind == HapticKind.THUD || it.kind == HapticKind.HEAVY }
                val clicks = res.events.count { it.kind == HapticKind.CLICK || it.kind == HapticKind.TICK }
                val buzzes = res.events.count { it.kind == HapticKind.BASS_BUZZ }

                runOnUiThread {
                    streamPlayer = sp
                    songDurationMs = dur
                    events = res.events
                    nextEventIdx = 0
                    seekBar.max = dur.toInt().coerceAtLeast(1000)
                    seekBar.progress = 0
                    seekBar.isEnabled = true
                    playPauseBtn.isEnabled = true
                    playPauseBtn.text = "Play"
                    timeText.text = "0:00 / ${fmtTime(dur)}"
                    statusText.text = "Ready! ${res.events.size} cues (Punchy: $thuds, Detail: $clicks, Buzz: $buzzes)\n" +
                        "Prebaked Heavy=${hapticPlayer.hasPreHeavy}, Click=${hapticPlayer.hasPreClick}, Tick=${hapticPlayer.hasPreTick}, Amp=${hapticPlayer.hasAmplitude}"
                }
            } catch (t: Throwable) {
                runOnUiThread {
                    statusText.text = "Error loading song: ${t.message}"
                }
            }
        }
    }

    private fun togglePlayPause() {
        val sp = streamPlayer ?: return
        if (sp.isPlaying) {
            pausedAtMs = sp.currentPositionMs
            sp.stop()
            handler.removeCallbacks(syncTick)
            hapticPlayer.cancel()
            playPauseBtn.text = "Play"
        } else {
            startFrom(pausedAtMs)
        }
    }

    private fun startFrom(ms: Long) {
        val sp = streamPlayer ?: return
        nextEventIdx = findEventIndex(ms + syncOffsetMs)
        sp.start(ms)
        playPauseBtn.text = "Pause"
        handler.removeCallbacks(syncTick)
        handler.post(syncTick)
    }

    private fun stopPlayback() {
        handler.removeCallbacks(syncTick)
        hapticPlayer.cancel()
        streamPlayer?.stop()
        streamPlayer = null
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
