package com.musichaptics.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Vibrator
import android.os.VibrationEffect
import org.json.JSONObject
import android.provider.OpenableColumns
import android.widget.*
import com.apprichtap.haptic.RichTapPlayer
import com.apprichtap.haptic.RichTapUtils
import com.apprichtap.haptic.base.ApiInfo
import com.apprichtap.haptic.sync.SyncCallback
import java.io.File
import java.io.IOException

class MainActivity : Activity() {

    private var mediaPlayer: MediaPlayer? = null
    private var hapticPlayer: RichTapPlayer? = null

    private var activeAudioFile: File? = null
    private var activeHeFile: File? = null
    private var curBuiltInIndex = 0
    private var songDurationMs = 0
    private var isSeeking = false
    private var syncOffsetMs = 0
    private var playSpeed = 1.0f
    private var useSystemFallback = false
    private var vibrator: Vibrator? = null
    private data class FallbackEvent(val timeMs: Int, val durationMs: Int, val amplitude: Int, val type: String)
    private var fallbackEvents: List<FallbackEvent> = emptyList()
    private var nextFallbackEvent = 0

    private lateinit var sourceFileText: TextView
    private lateinit var heFileText: TextView
    private lateinit var timeText: TextView
    private lateinit var speedLabel: TextView
    private lateinit var offsetLabel: TextView
    private lateinit var statusText: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var btnStart: Button

    private val handler = Handler(Looper.getMainLooper())
    private val uiTick = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null && mp.isPlaying) {
                val pos = mp.currentPosition
                if (!isSeeking) {
                    seekBar.progress = pos.coerceIn(0, seekBar.max)
                    timeText.text = "${fmtTime(pos)} / ${fmtTime(songDurationMs)}"
                }
                handler.postDelayed(this, 100L)
            }
        }
    }

    private val fallbackTick = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (useSystemFallback && mp != null && mp.isPlaying) {
                val now = (mp.currentPosition + syncOffsetMs).coerceAtLeast(0)
                while (nextFallbackEvent < fallbackEvents.size && fallbackEvents[nextFallbackEvent].timeMs <= now + 8) {
                    val event = fallbackEvents[nextFallbackEvent++]
                    if (event.timeMs >= now - 35) playFallbackEvent(event)
                }
                handler.postDelayed(this, 8L)
            }
        }
    }

    private val syncCallback = object : SyncCallback {
        override fun getCurrentPosition(): Int {
            val pos = mediaPlayer?.currentPosition ?: 0
            return (pos + syncOffsetMs).coerceAtLeast(0)
        }

        override fun getDuration(): Int {
            return mediaPlayer?.duration ?: songDurationMs
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        

        downloadAssets()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 64, 44, 56)
        }

        try {
            RichTapUtils.getInstance().init(this, null)
            RichTapUtils.enableDebugLog(true)
        } catch (_: Throwable) {}
        vibrator = getVibrator()
        val rtVersion = try { ApiInfo.VERSION_NAME } catch (_: Throwable) { "3.0.0" }
        val rtSupported = try { RichTapUtils.getInstance().isSupportedRichTap() } catch (_: Throwable) { false }
        val rtMajor = try { RichTapPlayer.getRichTapCoreMajorVersion(this) } catch (_: Throwable) { -1 }

        root.addView(TextView(this).apply {
            text = "RichTapAudioPlayer Mod (v28 - SDK 3.0.0)"
            textSize = 20f
            setPadding(0, 0, 0, 6)
        })
        root.addView(TextView(this).apply {
            text = "RichTap SDK: $rtVersion | Core: v$rtMajor | Supported: $rtSupported (${Build.MODEL})"
            textSize = 12f
            setPadding(0, 0, 0, 14)
        })

        sourceFileText = TextView(this).apply {
            text = "Audio: music1.mp3 (Built-in)"
            textSize = 14f
        }
        root.addView(sourceFileText)

        heFileText = TextView(this).apply {
            text = "Haptics: music1.he (Built-in)"
            textSize = 14f
            setPadding(0, 4, 0, 12)
        }
        root.addView(heFileText)

        seekBar = SeekBar(this).apply {
            setPadding(0, 12, 0, 6)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (fromUser) timeText.text = "${fmtTime(p)} / ${fmtTime(songDurationMs)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { isSeeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeeking = false
                    val newPos = sb?.progress ?: 0
                    mediaPlayer?.seekTo(newPos)
                    try { hapticPlayer?.seekTo(newPos) } catch (_: Throwable) {}
                    nextFallbackEvent = fallbackEvents.indexOfFirst { it.timeMs >= (newPos + syncOffsetMs).coerceAtLeast(0) }.let { if (it < 0) fallbackEvents.size else it }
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

        val btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnStart = Button(this).apply {
            text = "Play"
            setOnClickListener { togglePlayPause() }
        }
        val btnStop = Button(this).apply {
            text = "Stop"
            setOnClickListener { stopAndReset() }
        }
        val btnNext = Button(this).apply {
            text = "Built-in 1/2"
            setOnClickListener {
                curBuiltInIndex = if (curBuiltInIndex == 0) 1 else 0
                loadBuiltIn(curBuiltInIndex)
            }
        }
        btnRow.addView(btnStart)
        btnRow.addView(btnStop)
        btnRow.addView(btnNext)
        root.addView(btnRow)

        val pickRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 14, 0, 8)
        }
        pickRow.addView(Button(this).apply {
            text = "Pick Audio"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "audio/*"
                }
                startActivityForResult(intent, 4001)
            }
        })
        pickRow.addView(Button(this).apply {
            text = "Pick .he / .he.json"
            setOnClickListener {
                val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = "*/*"
                }
                startActivityForResult(intent, 4002)
            }
        })
        root.addView(pickRow)

        speedLabel = TextView(this).apply { text = "\nSpeed: 1.0x" }
        root.addView(speedLabel)
        root.addView(SeekBar(this).apply {
            max = 15 // 0.5x to 2.0x in 0.1x steps
            progress = 5
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) {
                    playSpeed = (5 + v) / 10f
                    speedLabel.text = "\nSpeed: ${playSpeed}x"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {
                    applySpeed(playSpeed)
                }
            })
        })

        offsetLabel = TextView(this).apply { text = "\nOffset (ms): 0" }
        root.addView(offsetLabel)
        root.addView(SeekBar(this).apply {
            max = 2000
            progress = 1000
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) {
                    syncOffsetMs = v - 1000
                    offsetLabel.text = "\nOffset (ms): $syncOffsetMs"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        statusText = TextView(this).apply {
            textSize = 12f
            setPadding(0, 18, 0, 0)
            setTextIsSelectable(true)
            text = "Ready."
        }
        root.addView(statusText)
        setContentView(ScrollView(this).apply { addView(root) })

        loadBuiltIn(0)
    }

    private fun downloadAssets() {
        listOf("music1.mp3", "music1.he", "music2.mp3", "music2.he").forEach { name ->
            val f = getFileStreamPath(name)
            if (!f.exists()) {
                try {
                    assets.open(name).use { input ->
                        openFileOutput(name, Context.MODE_PRIVATE).use { output ->
                            input.copyTo(output)
                        }
                    }
                } catch (e: IOException) {
                    e.printStackTrace()
                }
            }
        }
    }

    private fun loadBuiltIn(idx: Int) {
        val n = if (idx == 0) 1 else 2
        activeAudioFile = getFileStreamPath("music$n.mp3")
        activeHeFile = getFileStreamPath("music$n.he")
        sourceFileText.text = "Audio: music$n.mp3 (Built-in)"
        heFileText.text = "Haptics: music$n.he (Built-in)"
        prepareForPlayback()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Throwable) {}

        val name = queryName(uri)
        if (requestCode == 4001) {
            try {
                val out = File(cacheDir, "picked_audio")
                contentResolver.openInputStream(uri)?.use { it.copyTo(out.outputStream()) }
                    ?: throw IllegalStateException("Cannot open audio")
                activeAudioFile = out
                sourceFileText.text = "Audio: $name"
                prepareForPlayback()
            } catch (t: Throwable) {
                statusText.text = "Audio error: ${t.message}"
            }
        } else if (requestCode == 4002) {
            try {
                val out = File(cacheDir, "picked.he")
                contentResolver.openInputStream(uri)?.use { it.copyTo(out.outputStream()) }
                    ?: throw IllegalStateException("Cannot open .he")
                activeHeFile = out
                heFileText.text = "Haptics: $name"
                prepareForPlayback()
            } catch (t: Throwable) {
                statusText.text = ".he error: ${t.message}"
            }
        }
    }

    private fun prepareForPlayback() {
        handler.removeCallbacks(uiTick)
        handler.removeCallbacks(fallbackTick)
        try { vibrator?.cancel() } catch (_: Throwable) {}
        try { hapticPlayer?.stop() } catch (_: Throwable) {}
        try { mediaPlayer?.stop() } catch (_: Throwable) {}
        try { mediaPlayer?.release() } catch (_: Throwable) {}
        mediaPlayer = null

        val audioFile = activeAudioFile ?: return
        val heFile = activeHeFile ?: return

        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(audioFile.absolutePath)
                prepare()
                setOnCompletionListener { stopAndReset() }
            }
            mediaPlayer = mp
            songDurationMs = mp.duration.coerceAtLeast(1000)
            seekBar.max = songDurationMs
            seekBar.progress = 0
            btnStart.text = "Play"
            timeText.text = "0:00 / ${fmtTime(songDurationMs)}"

            fallbackEvents = parseHeFallback(heFile)
            nextFallbackEvent = 0
            val richTapSupported = try { RichTapUtils.getInstance().isSupportedRichTap() } catch (_: Throwable) { false }

            // Always attempt the RichTap player first, including on POCO F5.
            // isSupportedRichTap() is diagnostic only: some vendor builds expose
            // the playback backend even when this capability probe is unreliable.
            useSystemFallback = false
            try {
                if (hapticPlayer == null) hapticPlayer = RichTapPlayer.create(this) else hapticPlayer?.reset()
                hapticPlayer?.setDataSource(heFile, 255, 0, syncCallback)
                hapticPlayer?.prepare()
            } catch (rtError: Throwable) {
                useSystemFallback = true
                statusText.text = "RichTap prepare failed (${rtError.javaClass.simpleName}: ${rtError.message}); Android fallback active. Probe=$richTapSupported"
            }
            val mode = if (useSystemFallback) "Android fallback (${fallbackEvents.size} HE events)" else "RichTap Core"
            statusText.text = "Prepared: ${audioFile.name} + ${heFile.name} | $mode | RichTap probe=$richTapSupported"
        } catch (t: Throwable) {
            statusText.text = "Prepare error: ${t.message}"
        }
    }

    private fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            mp.pause()
            try { hapticPlayer?.pause() } catch (_: Throwable) {}
            handler.removeCallbacks(fallbackTick)
            handler.removeCallbacks(uiTick)
            btnStart.text = "Play"
        } else {
            mp.start()
            if (useSystemFallback) {
                nextFallbackEvent = fallbackEvents.indexOfFirst { it.timeMs >= (mp.currentPosition + syncOffsetMs).coerceAtLeast(0) }.let { if (it < 0) fallbackEvents.size else it }
                handler.removeCallbacks(fallbackTick)
                handler.post(fallbackTick)
            } else {
                try { hapticPlayer?.start() } catch (t: Throwable) {
                    useSystemFallback = true
                    nextFallbackEvent = fallbackEvents.indexOfFirst { it.timeMs >= (mp.currentPosition + syncOffsetMs).coerceAtLeast(0) }.let { if (it < 0) fallbackEvents.size else it }
                    statusText.text = "RichTap start failed (${t.message}); Android vibration fallback active."
                    handler.removeCallbacks(fallbackTick)
                    handler.post(fallbackTick)
                }
            }
            btnStart.text = "Pause"
            handler.post(uiTick)
        }
    }

    private fun stopAndReset() {
        handler.removeCallbacks(uiTick)
        handler.removeCallbacks(fallbackTick)
        try { vibrator?.cancel() } catch (_: Throwable) {}
        try { hapticPlayer?.stop() } catch (_: Throwable) {}
        try { mediaPlayer?.stop() } catch (_: Throwable) {}
        prepareForPlayback()
    }

    private fun applySpeed(speed: Float) {
        val mp = mediaPlayer ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                if (!mp.isPlaying) togglePlayPause()
                mp.playbackParams = mp.playbackParams.setSpeed(speed)
                hapticPlayer?.setSpeed(speed)
            } catch (t: Throwable) {
                statusText.text = "Speed error: ${t.message}"
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getVibrator(): Vibrator? = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator

    private fun parseHeFallback(file: File): List<FallbackEvent> {
        val result = mutableListOf<FallbackEvent>()
        val root = JSONObject(file.readText())
        val patterns = root.optJSONArray("PatternList") ?: return emptyList()
        for (i in 0 until patterns.length()) {
            val pattern = patterns.optJSONObject(i) ?: continue
            val base = pattern.optInt("AbsoluteTime", 0)
            val events = pattern.optJSONArray("Pattern") ?: continue
            for (j in 0 until events.length()) {
                val event = events.optJSONObject(j)?.optJSONObject("Event") ?: continue
                val params = event.optJSONObject("Parameters") ?: continue
                val type = event.optString("Type", "transient").lowercase()
                val intensity = params.optInt("Intensity", 70).coerceIn(0, 100)
                val duration = if (type == "continuous") event.optInt("Duration", 100).coerceIn(20, 500) else 32
                val time = base + event.optInt("RelativeTime", 0)
                result.add(FallbackEvent(time, duration, (intensity * 2.55f).toInt().coerceIn(1, 255), type))
            }
        }
        return result.sortedBy { it.timeMs }
    }

    private fun playFallbackEvent(event: FallbackEvent) {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                vibrator?.vibrate(VibrationEffect.createOneShot(event.durationMs.toLong(), event.amplitude))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(event.durationMs.toLong())
            }
        } catch (_: Throwable) { }
    }

    private fun queryName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && c.moveToFirst()) return c.getString(idx) ?: "file"
        }
        return uri.lastPathSegment ?: "file"
    }

    private fun fmtTime(ms: Int): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    override fun onDestroy() {
        handler.removeCallbacks(uiTick)
        handler.removeCallbacks(fallbackTick)
        try { vibrator?.cancel() } catch (_: Throwable) {}
        try { hapticPlayer?.stop() } catch (_: Throwable) {}
        try { hapticPlayer?.release() } catch (_: Throwable) {}
        try { mediaPlayer?.stop() } catch (_: Throwable) {}
        try { mediaPlayer?.release() } catch (_: Throwable) {}
        super.onDestroy()
    }
}
