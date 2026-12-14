package com.vchu.musichaptics

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import java.lang.reflect.Method
import android.os.Vibrator
import android.os.VibrationEffect
import org.json.JSONObject
import android.provider.OpenableColumns
import android.widget.*
import java.io.File
import java.io.IOException

class MainActivity : Activity() {

    private var mediaPlayer: MediaPlayer? = null

    private var activeAudioFile: File? = null
    private var activeHeFile: File? = null
    private var curBuiltInIndex = 0
    private var songDurationMs = 0
    private var isSeeking = false
    private var syncOffsetMs = 0
    private var playSpeed = 1.0f
    private var useSystemFallback = false
    private var miHapticAvailable = false
    private var miHapticError: String? = null
    private data class MiHapticPattern(val timeMs: Int, val player: Any)
    private var miHapticPatterns: List<MiHapticPattern> = emptyList()
    private var nextMiHapticPattern = 0
    private var miStartMethod3: Method? = null
    private var miStartMethod0: Method? = null
    private var miStartModeLabel: String = "start()"
    private val hapticAmplitude = 255
    private var hapticThread: HandlerThread? = null
    private var hapticHandler: Handler? = null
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

    private val miHapticTick = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (miHapticAvailable && !useSystemFallback && mp != null && mp.isPlaying) {
                val now = try { (mp.currentPosition + syncOffsetMs).coerceAtLeast(0) } catch (_: Throwable) { return }
                while (nextMiHapticPattern < miHapticPatterns.size && miHapticPatterns[nextMiHapticPattern].timeMs <= now + 6) {
                    val item = miHapticPatterns[nextMiHapticPattern++]
                    if (item.timeMs >= now - 60) {
                        try {
                            val m3 = miStartMethod3
                            if (m3 != null) {
                                m3.invoke(item.player, 1, 0, hapticAmplitude)
                            } else {
                                (miStartMethod0 ?: item.player.javaClass.getMethod("start")).invoke(item.player)
                            }
                        } catch (t: Throwable) {
                            miHapticAvailable = false
                            miHapticError = rootCause(t).toString()
                            useSystemFallback = true
                            handler.post {
                                statusText.text = "MiHaptic playback failed: $miHapticError. Android fallback active."
                                startFallbackFrom(mp.currentPosition)
                            }
                            break
                        }
                    }
                }
                if (miHapticAvailable && !useSystemFallback) {
                    val nextDelay = if (nextMiHapticPattern < miHapticPatterns.size) {
                        val gap = miHapticPatterns[nextMiHapticPattern].timeMs - now
                        if (gap > 35) 12L else 3L
                    } else 25L
                    (hapticHandler ?: handler).postDelayed(this, nextDelay)
                }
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


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        

        downloadAssets()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(44, 64, 44, 56)
        }

        vibrator = getVibrator()
        val miDynamicClass = findMiHapticClass("android.os.DynamicEffect", "miui.os.DynamicEffect")
        val miPlayerClass = findMiHapticClass("android.os.HapticPlayer", "miui.os.HapticPlayer")
        val miAvailable = miDynamicClass != null && miPlayerClass != null

        hapticThread = HandlerThread("MiHapticSync", Process.THREAD_PRIORITY_URGENT_AUDIO).apply { start() }
        hapticHandler = Handler(hapticThread!!.looper)

        root.addView(TextView(this).apply {
            text = "Music Haptics – MiHaptic v31 (Full 255 Strength)"
            textSize = 20f
            setPadding(0, 0, 0, 6)
        })
        root.addView(TextView(this).apply {
            text = "MiHaptic framework: ${if (miAvailable) "API classes detected" else "not exposed by this firmware"} | ${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE})"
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
                    stopMiHapticPlayers()
                            nextMiHapticPattern = miHapticPatterns.indexOfFirst { it.timeMs >= (newPos + syncOffsetMs).coerceAtLeast(0) }.let { if (it < 0) miHapticPatterns.size else it }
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
        (hapticHandler ?: handler).removeCallbacks(miHapticTick)
        stopMiHapticPlayers()
        try { vibrator?.cancel() } catch (_: Throwable) {}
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
            nextMiHapticPattern = 0
            useSystemFallback = false
            miHapticAvailable = false
            miHapticError = null
            miHapticPatterns = emptyList()
            try {
                miHapticPatterns = buildMiHapticPatterns(heFile)
                miHapticAvailable = miHapticPatterns.isNotEmpty()
                if (!miHapticAvailable) throw IllegalStateException("HE file contains no MiHaptic patterns")
                statusText.text = "MiHaptic ready: ${miHapticPatterns.size} HE pattern groups prepared."
            } catch (miError: Throwable) {
                miHapticError = rootCause(miError).toString()
                useSystemFallback = true
                statusText.text = "MiHaptic unavailable: $miHapticError. Android fallback active."
            }
            statusText.text = "Prepared: ${audioFile.name} + ${heFile.name} | " +
                if (miHapticAvailable) "MiHaptic $miStartModeLabel (${miHapticPatterns.size} HE groups)" else "Android fallback | MiHaptic: ${miHapticError ?: "unavailable"}"
        } catch (t: Throwable) {
            statusText.text = "Prepare error: ${t.message}"
        }
    }

    private fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            mp.pause()
            handler.removeCallbacks(fallbackTick)
            (hapticHandler ?: handler).removeCallbacks(miHapticTick)
            stopMiHapticPlayers()
            handler.removeCallbacks(uiTick)
            btnStart.text = "Play"
        } else {
            mp.start()
            if (useSystemFallback || !miHapticAvailable) {
                startFallbackFrom(mp.currentPosition)
            } else {
                nextMiHapticPattern = miHapticPatterns.indexOfFirst { it.timeMs >= (mp.currentPosition + syncOffsetMs).coerceAtLeast(0) }.let { if (it < 0) miHapticPatterns.size else it }
                (hapticHandler ?: handler).removeCallbacks(miHapticTick)
                (hapticHandler ?: handler).post(miHapticTick)
                statusText.text = "Playing with Xiaomi MiHaptic (${miHapticPatterns.size} HE groups)."
            }
            btnStart.text = "Pause"
            handler.post(uiTick)
        }
    }

    private fun stopAndReset() {
        handler.removeCallbacks(uiTick)
        handler.removeCallbacks(fallbackTick)
        (hapticHandler ?: handler).removeCallbacks(miHapticTick)
        stopMiHapticPlayers()
        try { vibrator?.cancel() } catch (_: Throwable) {}
        try { mediaPlayer?.stop() } catch (_: Throwable) {}
        prepareForPlayback()
    }

    private fun applySpeed(speed: Float) {
        val mp = mediaPlayer ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                mp.playbackParams = mp.playbackParams.setSpeed(speed)
                val heFile = activeHeFile
                if (heFile != null && miHapticAvailable) {
                    stopMiHapticPlayers()
                    miHapticPatterns = buildMiHapticPatterns(heFile, speed)
                    nextMiHapticPattern = miHapticPatterns.indexOfFirst {
                        it.timeMs >= (mp.currentPosition + syncOffsetMs).coerceAtLeast(0)
                    }.let { if (it < 0) miHapticPatterns.size else it }
                    if (mp.isPlaying) {
                        (hapticHandler ?: handler).removeCallbacks(miHapticTick)
                        (hapticHandler ?: handler).post(miHapticTick)
                    }
                }
            } catch (t: Throwable) {
                statusText.text = "Speed / MiHaptic timing error: ${rootCause(t).message}"
            }
        }
    }

    private fun findMiHapticClass(vararg names: String): Class<*>? {
        for (name in names) {
            try { return Class.forName(name) } catch (_: Throwable) {}
        }
        return null
    }

    /**
     * Xiaomi's documented MiHaptic HE interface accepts one Version-1 HE
     * DynamicEffect with up to 16 events. The bundled Creator Pro files are
     * Version-2 PatternList files; convert each already-grouped PatternList
     * entry to one Version-1 DynamicEffect and schedule it at AbsoluteTime.
     */
    private fun buildMiHapticPatterns(file: File, playbackSpeed: Float = 1.0f): List<MiHapticPattern> {
        val root = JSONObject(file.readText())
        val groups = root.optJSONArray("PatternList")
            ?: throw IllegalArgumentException("Expected RichTap HE v2 PatternList")
        val dynamicClass = findMiHapticClass("android.os.DynamicEffect", "miui.os.DynamicEffect")
            ?: throw ClassNotFoundException("MiHaptic DynamicEffect class is not exposed by this ROM")
        val playerClass = findMiHapticClass("android.os.HapticPlayer", "miui.os.HapticPlayer")
            ?: throw ClassNotFoundException("MiHaptic HapticPlayer class is not exposed by this ROM")
        val create = dynamicClass.getMethod("create", String::class.java)
        val constructor = playerClass.getConstructor(dynamicClass)
        val result = mutableListOf<MiHapticPattern>()

        for (i in 0 until groups.length()) {
            val group = groups.optJSONObject(i) ?: continue
            val events = group.optJSONArray("Pattern") ?: continue
            if (events.length() == 0) continue
            if (events.length() > 16) throw IllegalArgumentException("Pattern group $i has ${events.length()} events; MiHaptic supports at most 16 per HE effect")

            val metadata = JSONObject()
            metadata.put("Version", 1)
            metadata.put("Created", root.optJSONObject("Metadata")?.optString("Created", "2022-03-21") ?: "2022-03-21")
            metadata.put("Description", "MiHaptic converted group $i from RichTap HE v2")
            val cleanEvents = org.json.JSONArray()
            for (j in 0 until events.length()) {
                val wrapper = events.optJSONObject(j) ?: continue
                val sourceEvent = wrapper.optJSONObject("Event") ?: continue
                val cleanEvent = JSONObject(sourceEvent.toString())
                cleanEvent.remove("Index") // RichTap HE2 routing field; not part of MiHaptic HE1 schema.
                val scale = playbackSpeed.coerceIn(0.5f, 2.0f)
                if (cleanEvent.has("RelativeTime")) {
                    cleanEvent.put("RelativeTime", (cleanEvent.optDouble("RelativeTime") / scale).toInt())
                }
                if (cleanEvent.has("Duration")) {
                    cleanEvent.put("Duration", (cleanEvent.optDouble("Duration") / scale).toInt().coerceAtLeast(1))
                }
                val parameters = cleanEvent.optJSONObject("Parameters")
                val curve = parameters?.optJSONArray("Curve")
                if (curve != null) {
                    for (k in 0 until curve.length()) {
                        val point = curve.optJSONObject(k) ?: continue
                        if (point.has("Time")) point.put("Time", (point.optDouble("Time") / scale).toInt())
                    }
                }
                cleanEvents.put(JSONObject().put("Event", cleanEvent))
            }
            if (cleanEvents.length() == 0) continue
            val heV1 = JSONObject().put("Metadata", metadata).put("Pattern", cleanEvents)
            val effect = create.invoke(null, heV1.toString())
                ?: throw IllegalStateException("MiHaptic rejected HE pattern group $i (DynamicEffect.create returned null)")
            val available = playerClass.methods.firstOrNull { it.name == "isAvailable" && it.parameterTypes.isEmpty() }
            if (available != null && available.invoke(null) == false) {
                throw IllegalStateException("MiHaptic HapticPlayer.isAvailable() returned false")
            }
            val player = constructor.newInstance(effect)
            // Fail during preparation rather than at the first musical event
            // if the ROM exposes an incompatible player class.
            miStartMethod3 = try {
                playerClass.getMethod("start", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
            } catch (_: Throwable) { null }
            miStartMethod0 = try { playerClass.getMethod("start") } catch (_: Throwable) { null }
            if (miStartMethod3 == null && miStartMethod0 == null) {
                throw NoSuchMethodException("HapticPlayer has no start() or start(loop, interval, amplitude)")
            }
            miStartModeLabel = if (miStartMethod3 != null) "start(1, 0, $hapticAmplitude)" else "start()"
            playerClass.getMethod("stop")
            result.add(MiHapticPattern(group.optInt("AbsoluteTime", 0).coerceAtLeast(0), player))
        }
        return result.sortedBy { it.timeMs }
    }

    private fun stopMiHapticPlayers() {
        for (item in miHapticPatterns) {
            try { item.player.javaClass.getMethod("stop").invoke(item.player) } catch (_: Throwable) {}
        }
    }

    private fun startFallbackFrom(positionMs: Int) {
        nextFallbackEvent = fallbackEvents.indexOfFirst { it.timeMs >= (positionMs + syncOffsetMs).coerceAtLeast(0) }
            .let { if (it < 0) fallbackEvents.size else it }
        handler.removeCallbacks(fallbackTick)
        handler.post(fallbackTick)
    }

    private fun rootCause(t: Throwable): Throwable {
        var current = t
        while (current.cause != null && current.cause !== current) current = current.cause!!
        return current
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
        hapticHandler?.removeCallbacks(miHapticTick)
        hapticThread?.quitSafely()
        hapticThread = null
        hapticHandler = null
        handler.removeCallbacks(uiTick)
        handler.removeCallbacks(fallbackTick)
        (hapticHandler ?: handler).removeCallbacks(miHapticTick)
        stopMiHapticPlayers()
        try { vibrator?.cancel() } catch (_: Throwable) {}
        try { mediaPlayer?.stop() } catch (_: Throwable) {}
        try { mediaPlayer?.release() } catch (_: Throwable) {}
        super.onDestroy()
    }
}
