package com.vchu.musichaptics

import android.app.Activity
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.widget.*
import kotlin.concurrent.thread

class MainActivity : Activity() {

    private var mediaPlayer: MediaPlayer? = null
    private var chunks: List<HeChunk> = emptyList()
    private var nextChunkIdx = 0
    private var songDurationMs = 0L
    private var isSeeking = false

    private var strengthAmp = 255
    private var syncOffsetMs = 0L

    private lateinit var songTitleText: TextView
    private lateinit var heTitleText: TextView
    private lateinit var statusText: TextView
    private lateinit var timeText: TextView
    private lateinit var offsetLabel: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPauseBtn: Button

    private val handler = Handler(Looper.getMainLooper())
    private val syncTick = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null && mp.isPlaying) {
                val pos = mp.currentPosition.toLong()
                if (!isSeeking) {
                    seekBar.progress = pos.toInt().coerceIn(0, seekBar.max)
                    timeText.text = "${fmtTime(pos)} / ${fmtTime(songDurationMs)}"
                }

                val targetPos = pos + syncOffsetMs
                while (nextChunkIdx < chunks.size && chunks[nextChunkIdx].startTimeMs < targetPos - 80L) {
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
                handler.postDelayed(this, 6L)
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
            text = "RichTap .he Player (v21 HE 2.0)"
            textSize = 22f
            setPadding(0, 0, 0, 8)
        })

        val rtOk = RichTapBridge.isSupported()
        root.addView(TextView(this).apply {
            text = "MIUI RichTap: ${if (rtOk) "READY" else "NO"} | ${RichTapBridge.engineInfo()}"
            textSize = 13f
            setPadding(0, 0, 0, 14)
        })

        root.addView(Button(this).apply {
            text = "Test RichTap Engine"
            setOnClickListener {
                val err = RichTapBridge.playHeJson(RichTapBridge.demoHeJson(), strengthAmp)
                statusText.text = err?.let { "Demo error: $it" } ?: "RichTap demo OK!"
            }
        })

        songTitleText = TextView(this).apply {
            text = "\n1. Song: None selected"
            textSize = 14f
            setPadding(0, 10, 0, 6)
        }
        root.addView(songTitleText)

        root.addView(Button(this).apply {
            text = "Pick Audio File (MP3 / FLAC / M4A)"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                }
                startActivityForResult(intent, 4001)
            }
        })

        heTitleText = TextView(this).apply {
            text = "\n2. Haptics (.he): None loaded"
            textSize = 14f
            setPadding(0, 10, 0, 6)
        }
        root.addView(heTitleText)

        root.addView(Button(this).apply {
            text = "Load .he / .he.json File"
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
            setPadding(0, 28, 0, 8)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) timeText.text = "${fmtTime(p.toLong())} / ${fmtTime(songDurationMs)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { isSeeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeeking = false
                    val newPos = (sb?.progress ?: 0)
                    RichTapBridge.stop()
                    mediaPlayer?.seekTo(newPos)
                    nextChunkIdx = findChunkIndex(newPos.toLong() + syncOffsetMs)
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

        playPauseBtn = Button(this).apply {
            text = "Play"
            isEnabled = false
            setOnClickListener { togglePlayPause() }
        }
        root.addView(playPauseBtn)

        root.addView(TextView(this).apply { text = "\nLive Strength (40 - 255)" })
        root.addView(SeekBar(this).apply {
            max = 215
            progress = 215
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) {
                    strengthAmp = 40 + v
                    RichTapBridge.updateLiveAmplitude(strengthAmp)
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        offsetLabel = TextView(this).apply { text = "\nSync Offset: 0 ms (left = later, right = earlier)" }
        root.addView(offsetLabel)
        root.addView(SeekBar(this).apply {
            max = 600
            progress = 300 // 0 ms default
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) {
                    syncOffsetMs = (v - 300).toLong()
                    val sign = if (syncOffsetMs > 0) "+" else ""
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
            text = "Pick an audio file and its matching .he / .he.json file, then tap Play."
        }
        root.addView(statusText)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) {}

        if (requestCode == 4001) {
            loadAudio(uri)
        } else if (requestCode == 4002) {
            loadExternalHe(uri)
        }
    }

    private fun loadAudio(uri: Uri) {
        releasePlayer()
        val name = queryName(uri)
        songTitleText.text = "\n1. Song: $name"
        statusText.text = "Loading audio..."
        try {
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
                    RichTapBridge.stop()
                    nextChunkIdx = 0
                    seekBar.progress = 0
                    playPauseBtn.text = "Play"
                    timeText.text = "0:00 / ${fmtTime(songDurationMs)}"
                }
            }
            mediaPlayer = mp
            songDurationMs = mp.duration.toLong().coerceAtLeast(1000L)
            seekBar.max = songDurationMs.toInt()
            seekBar.progress = 0
            seekBar.isEnabled = true
            playPauseBtn.isEnabled = true
            playPauseBtn.text = "Play"
            timeText.text = "0:00 / ${fmtTime(songDurationMs)}"
            nextChunkIdx = findChunkIndex(syncOffsetMs)
            statusText.text = "Audio ready (${fmtTime(songDurationMs)}). ${if (chunks.isEmpty()) "Now load a .he file." else "Ready to Play!"}"
        } catch (t: Throwable) {
            statusText.text = "Audio load error: ${t.message}"
        }
    }

    private fun loadExternalHe(heUri: Uri) {
        val heName = queryName(heUri)
        val mp = mediaPlayer
        if (mp != null && mp.isPlaying) togglePlayPause()
        heTitleText.text = "\n2. Haptics (.he): $heName"
        statusText.text = "Compiling $heName..."
        thread {
            try {
                val res = HeFileLoader.load(this, heUri)
                runOnUiThread {
                    chunks = res.chunks
                    val curPos = mediaPlayer?.currentPosition?.toLong() ?: 0L
                    nextChunkIdx = findChunkIndex(curPos + syncOffsetMs)
                    statusText.text = "Loaded $heName [HE2: ${res.he2CompiledCount}, HE1: ${res.he1FallbackCount}]\n${res.chunks.size} chunks | ${res.totalEvents} events (Continuous: ${res.continuousCount}, Transient: ${res.transientCount})"
                }
            } catch (t: Throwable) {
                runOnUiThread { statusText.text = ".he load error: ${t.message}" }
            }
        }
    }

    private fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            mp.pause()
            handler.removeCallbacks(syncTick)
            RichTapBridge.stop()
            playPauseBtn.text = "Play"
        } else {
            RichTapBridge.stop()
            nextChunkIdx = findChunkIndex(mp.currentPosition.toLong() + syncOffsetMs)
            mp.start()
            playPauseBtn.text = "Pause"
            handler.removeCallbacks(syncTick)
            handler.post(syncTick)
        }
    }

    private fun releasePlayer() {
        handler.removeCallbacks(syncTick)
        RichTapBridge.stop()
        try { mediaPlayer?.stop() } catch (_: Throwable) {}
        try { mediaPlayer?.release() } catch (_: Throwable) {}
        mediaPlayer = null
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
        return uri.lastPathSegment ?: "Selected File"
    }

    private fun fmtTime(ms: Long): String {
        val sec = (ms / 1000L).coerceAtLeast(0L)
        return "%d:%02d".format(sec / 60L, sec % 60L)
    }

    override fun onDestroy() {
        releasePlayer()
        super.onDestroy()
    }
}
