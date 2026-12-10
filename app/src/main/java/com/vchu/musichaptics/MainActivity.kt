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

    private var player: CleanStereoPlayer? = null
    private var selectedUri: Uri? = null
    private var chunks: List<HeChunk> = emptyList()
    private var nextChunkIdx = 0
    private var songDurationMs = 0L
    private var pausedAtMs = 0L
    private var isSeeking = false

    private var mixMode = 0
    private var bassSens = 55
    private var detailSens = 45
    private var strengthAmp = 230
    // Default +35ms lead compensates for AudioTrack + RichTap binder startup latency
    private var syncOffsetMs = 35L

    private lateinit var songTitleText: TextView
    private lateinit var statusText: TextView
    private lateinit var timeText: TextView
    private lateinit var offsetLabel: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPauseBtn: Button

    private val handler = Handler(Looper.getMainLooper())
    private val syncTick = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && p.isPlaying) {
                val pos = p.currentPositionMs
                pausedAtMs = pos
                if (!isSeeking) {
                    seekBar.progress = pos.toInt().coerceIn(0, seekBar.max)
                    timeText.text = "${fmtTime(pos)} / ${fmtTime(songDurationMs)}"
                }

                val targetPos = pos + syncOffsetMs
                while (nextChunkIdx < chunks.size && chunks[nextChunkIdx].startTimeMs < targetPos - 90L) {
                    nextChunkIdx++
                }
                if (nextChunkIdx < chunks.size && chunks[nextChunkIdx].startTimeMs <= targetPos) {
                    val ch = chunks[nextChunkIdx]
                    nextChunkIdx++
                    val err = if (ch.compiled != null) {
                        RichTapBridge.playCompiled(ch.compiled, strengthAmp)
                    } else {
                        RichTapBridge.playHeJson(ch.json, strengthAmp)
                    }
                    if (err != null) statusText.text = "RichTap error: $err"
                }
                handler.postDelayed(this, 8L)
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
            text = "RichTap Music Player (v18 + .he Loader)"
            textSize = 21f
            setPadding(0, 0, 0, 8)
        })

        val rtOk = RichTapBridge.isSupported()
        root.addView(TextView(this).apply {
            text = "MIUI RichTap Engine: ${if (rtOk) "READY" else "NOT FOUND"}"
            textSize = 13f
            setPadding(0, 0, 0, 12)
        })

        root.addView(Button(this).apply {
            text = "Test RichTap Engine (Kick + Snare + Bass Sweep)"
            setOnClickListener {
                val err = RichTapBridge.playHeJson(RichTapBridge.demoHeJson(), strengthAmp)
                statusText.text = err?.let { "Demo error: $it" } ?: "RichTap demo OK!"
            }
        })

        songTitleText = TextView(this).apply {
            text = "\nNo song selected"
            textSize = 15f
            setPadding(0, 8, 0, 12)
        }
        root.addView(songTitleText)

        root.addView(Button(this).apply {
            text = "Pick Any Song (MP3 / FLAC / OGG / M4A)"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                }
                startActivityForResult(intent, 4001)
            }
        })

        root.addView(Button(this).apply {
            text = "Load Pre-Baked .he File (Python / Termux)"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, 4002)
            }
        })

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
                    RichTapBridge.stop()
                    nextChunkIdx = findChunkIndex(newPos + syncOffsetMs)
                    if (player?.isPlaying == true) startFrom(newPos)
                }
            })
        }
        root.addView(seekBar)

        timeText = TextView(this).apply {
            text = "0:00 / 0:00"
            textSize = 13f
            setPadding(0, 0, 0, 12)
        }
        root.addView(timeText)

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        playPauseBtn = Button(this).apply {
            text = "Play"
            isEnabled = false
            setOnClickListener { togglePlayPause() }
        }
        val reanalyzeBtn = Button(this).apply {
            text = "Re-Analyze"
            setOnClickListener { selectedUri?.let { loadAndAnalyze(it) } }
        }
        row.addView(playPauseBtn)
        row.addView(reanalyzeBtn)
        root.addView(row)

        root.addView(TextView(this).apply { text = "\nRichTap Musical Mode (tap Re-Analyze after):"; textSize = 14f })
        val rg = RadioGroup(this)
        listOf(
            "AAC Full Groove (Kicks + Sub Booms + Snares)",
            "Crisp Resonant Taps Only (Freq 45)",
            "Deep Bass & Drops Focus"
        ).forEachIndexed { idx, label ->
            rg.addView(RadioButton(this).apply { id = 900 + idx; text = label })
        }
        rg.check(900)
        rg.setOnCheckedChangeListener { _, checkedId -> mixMode = checkedId - 900 }
        root.addView(rg)

        addSlider(root, "Live Strength (40 - 255)", 215, 190) {
            strengthAmp = 40 + it
            RichTapBridge.updateLiveAmplitude(strengthAmp)
        }
        addSlider(root, "Bass / Kick Sensitivity (Re-Analyze after)", 100, bassSens) { bassSens = it }
        addSlider(root, "Snare / Hi-Hat Detail (Re-Analyze after)", 100, detailSens) { detailSens = it }

        offsetLabel = TextView(this).apply { text = "\nSync Offset: +35 ms (left = later, right = earlier)" }
        root.addView(offsetLabel)
        root.addView(SeekBar(this).apply {
            max = 400
            progress = 235 // +35ms default
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) {
                    syncOffsetMs = (v - 200).toLong()
                    val sign = if (syncOffsetMs >= 0) "+" else ""
                    offsetLabel.text = "\nSync Offset: ${sign}${syncOffsetMs} ms (left = later, right = earlier)"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        statusText = TextView(this).apply {
            textSize = 12f
            setPadding(0, 24, 0, 0)
            setTextIsSelectable(true)
        }
        root.addView(statusText)
        setContentView(ScrollView(this).apply { addView(root) })

        statusText.text = "Device: ${Build.MODEL} (Android ${Build.VERSION.RELEASE}) | Pick a song to analyze with FFT."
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
        if (requestCode == 4001 && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) {}
            selectedUri = uri
            songTitleText.text = "\n" + queryName(uri)
            loadAndAnalyze(uri)
        } else if (requestCode == 4002 && resultCode == RESULT_OK) {
            val heUri = data?.data ?: return
            try { contentResolver.takePersistableUriPermission(heUri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) {}
            loadExternalHe(heUri)
        }
    }

    private fun loadAndAnalyze(uri: Uri) {
        stopPlayback()
        pausedAtMs = 0L
        playPauseBtn.isEnabled = false
        seekBar.isEnabled = false
        statusText.text = "Running 1024-pt FFT & pre-compiling RichTap effects..."

        thread {
            try {
                val res = RichTapAnalyzer.analyze(this, uri, mixMode, bassSens, detailSens)
                val dur = res.durationMs.coerceAtLeast(1000L)
                val p = CleanStereoPlayer(
                    context = this,
                    uri = uri,
                    durationMs = dur,
                    onCompleted = {
                        runOnUiThread {
                            handler.removeCallbacks(syncTick)
                            RichTapBridge.stop()
                            pausedAtMs = 0L
                            nextChunkIdx = 0
                            seekBar.progress = 0
                            playPauseBtn.text = "Play"
                            timeText.text = "0:00 / ${fmtTime(songDurationMs)}"
                        }
                    },
                    onError = { err ->
                        runOnUiThread {
                            handler.removeCallbacks(syncTick)
                            RichTapBridge.stop()
                            playPauseBtn.text = "Play"
                            statusText.text = "Playback error: $err"
                        }
                    }
                )
                runOnUiThread {
                    player = p
                    chunks = res.chunks
                    songDurationMs = dur
                    nextChunkIdx = 0
                    seekBar.max = dur.toInt()
                    seekBar.progress = 0
                    seekBar.isEnabled = true
                    playPauseBtn.isEnabled = true
                    playPauseBtn.text = "Play"
                    timeText.text = "0:00 / ${fmtTime(dur)}"
                    statusText.text = "Ready! ${res.chunks.size} pre-compiled chunks\n" +
                        "AAC Kicks: ${res.kickCount} | Sub Booms: ${res.bassCurveCount} | Snares: ${res.snareCount} | Sparkles: ${res.detailCount}"
                }
            } catch (t: Throwable) {
                runOnUiThread { statusText.text = "Analyze error: ${t.message}" }
            }
        }
    }

    private fun loadExternalHe(heUri: Uri) {
        val heName = queryName(heUri)
        val wasPlaying = player?.isPlaying == true
        if (wasPlaying) togglePlayPause()
        statusText.text = "Loading & compiling $heName..."
        thread {
            try {
                val res = HeFileLoader.load(this, heUri)
                runOnUiThread {
                    chunks = res.chunks
                    nextChunkIdx = findChunkIndex(pausedAtMs + syncOffsetMs)
                    statusText.text = "Loaded .he: $heName\n" +
                        "${res.chunks.size} chunks | ${res.totalEvents} events " +
                        "(Continuous: ${res.continuousCount}, Transient: ${res.transientCount})"
                }
            } catch (t: Throwable) {
                runOnUiThread { statusText.text = ".he load error: ${t.message}" }
            }
        }
    }

    private fun togglePlayPause() {
        val p = player ?: return
        if (p.isPlaying) {
            pausedAtMs = p.currentPositionMs
            p.stop()
            handler.removeCallbacks(syncTick)
            RichTapBridge.stop()
            playPauseBtn.text = "Play"
        } else {
            startFrom(pausedAtMs)
        }
    }

    private fun startFrom(ms: Long) {
        val p = player ?: return
        RichTapBridge.stop()
        nextChunkIdx = findChunkIndex(ms + syncOffsetMs)
        p.start(ms)
        playPauseBtn.text = "Pause"
        handler.removeCallbacks(syncTick)
        handler.post(syncTick)
    }

    private fun stopPlayback() {
        handler.removeCallbacks(syncTick)
        RichTapBridge.stop()
        player?.stop()
        player = null
    }

    private fun findChunkIndex(timeMs: Long): Int {
        var lo = 0
        var hi = chunks.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (chunks[mid].startTimeMs < timeMs) lo = mid + 1 else hi = mid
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
