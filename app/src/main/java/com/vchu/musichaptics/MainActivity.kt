package com.vchu.musichaptics

import android.app.Activity
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.SystemClock
import android.os.Looper
import android.provider.OpenableColumns
import android.widget.*
import java.io.File
import android.content.ContentValues
import android.provider.MediaStore
import com.appaac.haptic.RichtapGenerator

class MainActivity : Activity() {

    private var mediaPlayer: MediaPlayer? = null
    private var hapticPlayer: RichTapSdk? = null
    private var activeHeFile: File? = null
    private var songDurationMs = 0
    private var isSeeking = false

    private var strengthAmp = 255
    private var syncOffsetMs = 0

    private lateinit var songTitleText: TextView
    private lateinit var heTitleText: TextView
    private lateinit var statusText: TextView
    private lateinit var timeText: TextView
    private lateinit var offsetLabel: TextView
    private lateinit var seekBar: SeekBar
    private lateinit var playPauseBtn: Button

    @Volatile private var lastSyncPos = -1
    @Volatile private var lastSyncAt = 0L
    @Volatile private var syncJumps = 0
    @Volatile private var syncWorst = 0

    private val handler = Handler(Looper.getMainLooper())
    private val uiTick = object : Runnable {
        override fun run() {
            val mp = mediaPlayer
            if (mp != null && mp.isPlaying) {
                val pos = mp.currentPosition
                if (!isSeeking) {
                    seekBar.progress = pos.coerceIn(0, seekBar.max)
                    timeText.text = "${fmtTime(pos)} / ${fmtTime(songDurationMs)}   sync jumps: $syncJumps (worst $syncWorst ms)"
                }
                handler.postDelayed(this, 100L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // (demo app never calls RichTapUtils.init - removed to match it exactly)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 72, 48, 64)
        }

        root.addView(TextView(this).apply {
            text = "RichTap .he Player (v23 SDK v2.0.4)"
            textSize = 21f
            setPadding(0, 0, 0, 8)
        })

        val rtSupported = try {
            RichTapSdk.isSupported(this)
        } catch (_: Throwable) {
            false
        }
        root.addView(TextView(this).apply {
            text = "Engine check (info only): ${if (rtSupported) "SUPPORTED" else "not reported"} | ${Build.MODEL} | built like the demo (targetSdk 32)"
            textSize = 13f
            setPadding(0, 0, 0, 14)
        })

        songTitleText = TextView(this).apply {
            text = "\n1. Song: None selected"
            textSize = 14f
            setPadding(0, 8, 0, 6)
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
                    if (fromUser) timeText.text = "${fmtTime(p)} / ${fmtTime(songDurationMs)}"
                }
                override fun onStartTrackingTouch(sb: SeekBar?) { isSeeking = true }
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    isSeeking = false
                    val newPos = sb?.progress ?: 0
                    mediaPlayer?.seekTo(newPos)
                    try { hapticPlayer?.seekTo(newPos) } catch (_: Throwable) {}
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

        root.addView(TextView(this).apply { text = "\nStrength (40 - 255, applies on Play/Reload)" })
        root.addView(SeekBar(this).apply {
            max = 215
            progress = 215 // 255 full native strength
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) {
                    strengthAmp = 40 + v
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })

        offsetLabel = TextView(this).apply { text = "\nSync Offset: 0 ms (left = later, right = earlier)" }
        root.addView(offsetLabel)
        root.addView(SeekBar(this).apply {
            max = 600
            progress = 300
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, v: Int, u: Boolean) {
                    syncOffsetMs = v - 300
                    val sign = if (syncOffsetMs > 0) "+" else ""
                    offsetLabel.text = "\nSync Offset: ${sign}${syncOffsetMs} ms (left = later, right = earlier)"
                }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })


        // ---- 3. Generate a .he from the loaded song with RichTap's own generator ----
        root.addView(TextView(this).apply {
            text = "\n3. Make a .he from the loaded song (RichTap generator)"
            textSize = 14f; setPadding(0, 16, 0, 6)
        })
        val lenGroup = RadioGroup(this)
        listOf("First 6 s" to 6, "First 30 s" to 30, "Whole song" to 0).forEachIndexed { i, (n, v) ->
            lenGroup.addView(RadioButton(this).apply { text = n; id = 500 + i; tag = v })
        }
        lenGroup.check(500)
        root.addView(lenGroup)
        root.addView(TextView(this).apply { text = "Audio fed to the generator:"; setPadding(0, 10, 0, 0) })
        val prepGroup = RadioGroup(this)
        listOf("8 kHz, channels averaged (Muse recipe)" to 0, "8 kHz, left channel only (Muse recipe)" to 1, "Original quality (old way)" to 2)
            .forEachIndexed { i, (n, v) -> prepGroup.addView(RadioButton(this).apply { text = n; id = 700 + i; tag = v }) }
        prepGroup.check(700)
        root.addView(prepGroup)
        val modeGroup = RadioGroup(this)
        modeGroup.addView(RadioButton(this).apply { text = "Sound mode (audio2vib)"; id = 600; tag = -1 })
        for (m in 0..5) modeGroup.addView(RadioButton(this).apply { text = "Music mode $m"; id = 601 + m; tag = m })
        modeGroup.check(601)
        root.addView(modeGroup)
        root.addView(Button(this).apply {
            text = "Generate .he and load it"
            setOnClickListener {
                val secs = lenGroup.findViewById<RadioButton>(lenGroup.checkedRadioButtonId).tag as Int
                val mode = modeGroup.findViewById<RadioButton>(modeGroup.checkedRadioButtonId).tag as Int
                val prep = prepGroup.findViewById<RadioButton>(prepGroup.checkedRadioButtonId).tag as Int
                val audio = File(filesDir, "current_audio")
                if (!audio.exists()) { statusText.text = "Pick an audio file first (step 1)."; return@setOnClickListener }
                statusText.text = "Generating... (a long song can take a while)"
                Thread {
                    val msg = try {
                        val t0 = System.currentTimeMillis()
                        val dec = Generator.decode(audio, secs)
                        val (pcm, sr) = when (prep) {
                            0 -> Pair(Generator.resample(dec.mono, dec.sr, 8000), 8000)
                            1 -> Pair(Generator.resample(dec.left, dec.sr, 8000), 8000)
                            else -> Pair(dec.mono, dec.sr)
                        }
                        val outFile = File(cacheDir, "generated.he")
                        outFile.delete()
                        val ok = if (mode < 0) RichtapGenerator.audio2vib(pcm, sr, outFile.absolutePath)
                                 else RichtapGenerator.music2vib(mode, pcm, sr, outFile.absolutePath)
                        val ms = System.currentTimeMillis() - t0
                        if (!ok || !outFile.exists()) "Generator returned FALSE (mode ${if (mode < 0) "sound" else mode}, ${pcm.size / sr}s @ ${sr}Hz) - try another mode"
                        else {
                            val j = org.json.JSONObject(outFile.readText()); var tr = 0; var co = 0
                            val pl = j.getJSONArray("PatternList")
                            for (i in 0 until pl.length()) { val pa = pl.getJSONObject(i).getJSONArray("Pattern")
                                for (k in 0 until pa.length()) if (pa.getJSONObject(k).getJSONObject("Event").getString("Type") == "transient") tr++ else co++ }
                            val name = "gen_${(songTitleText.text.toString().substringAfter("Song:").trim()).substringBeforeLast('.').take(20).replace(Regex("[^A-Za-z0-9_-]"), "_")}_${if (mode < 0) "sound" else "m$mode"}_${listOf("r8avg","r8left","orig")[prep]}_${if (secs == 0) "full" else "${secs}s"}.he"
                            val cv = ContentValues().apply {
                                put(MediaStore.Downloads.DISPLAY_NAME, name); put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                                put(MediaStore.Downloads.RELATIVE_PATH, "Download/")
                            }
                            val u = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
                            if (u != null) contentResolver.openOutputStream(u)?.use { it.write(outFile.readBytes()) }
                            runOnUiThread { loadHeFile(Uri.fromFile(outFile)) }
                            "Generated in $ms ms: $tr transient + $co continuous events (${pcm.size / sr}s @ ${sr}Hz, ${if (mode < 0) "sound" else "music $mode"} mode). Saved to Downloads as $name and loaded - press Play."
                        }
                    } catch (t: Throwable) { "Generator error: $t" }
                    runOnUiThread { statusText.text = msg }
                }.start()
            }
        })

        statusText = TextView(this).apply {
            textSize = 12f
            setPadding(0, 24, 0, 0)
            setTextIsSelectable(true)
            text = "Uses AAC's official RichTapPlayer SDK directly—identical engine to RichTapAudioPlayer."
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
            loadHeFile(uri)
        }
    }

    private fun loadAudio(uri: Uri) {
        releasePlayers()
        val name = queryName(uri)
        songTitleText.text = "\n1. Song: $name"
        try {
            val audioFile = File(filesDir, "current_audio")
            contentResolver.openInputStream(uri)?.use { input -> audioFile.outputStream().use { out -> input.copyTo(out) } }
            val mp = MediaPlayer().apply {
                setDataSource(audioFile.absolutePath)
                prepare()
                setOnCompletionListener {
                    handler.removeCallbacks(uiTick)
                    try { hapticPlayer?.stop() } catch (_: Throwable) {}
                    seekBar.progress = 0
                    playPauseBtn.text = "Play"
                    timeText.text = "0:00 / ${fmtTime(songDurationMs)}"
                }
            }
            mediaPlayer = mp
            songDurationMs = mp.duration.coerceAtLeast(1000)
            seekBar.max = songDurationMs
            seekBar.progress = 0
            seekBar.isEnabled = true
            playPauseBtn.isEnabled = true
            playPauseBtn.text = "Play"
            timeText.text = "0:00 / ${fmtTime(songDurationMs)}"
            if (activeHeFile != null) {
                prepareHapticPlayer()
            } else {
                statusText.text = "Audio ready (${fmtTime(songDurationMs)}). Now load a .he / .he.json file."
            }
        } catch (t: Throwable) {
            statusText.text = "Audio load error: ${t.message}"
        }
    }

    private fun loadHeFile(uri: Uri) {
        val heName = queryName(uri)
        heTitleText.text = "\n2. Haptics (.he): $heName"
        try {
            if (mediaPlayer?.isPlaying == true) togglePlayPause()
            val outFile = File(cacheDir, "active.he")
            contentResolver.openInputStream(uri)?.use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            } ?: throw IllegalStateException("Cannot open .he file")
            activeHeFile = outFile
            if (mediaPlayer != null) {
                prepareHapticPlayer()
            } else {
                statusText.text = "Loaded $heName (${outFile.length()} bytes). Now pick the matching audio file."
            }
        } catch (t: Throwable) {
            statusText.text = ".he load error: ${t.message}"
        }
    }

    private fun prepareHapticPlayer() {
        val heFile = activeHeFile ?: return
        try {
            hapticPlayer?.stop()
            hapticPlayer?.release()
        } catch (_: Throwable) {}
        hapticPlayer = null

        try {
            val hp = RichTapSdk.create(this,
                {
                    val p = ((mediaPlayer?.currentPosition ?: 0) + syncOffsetMs).coerceAtLeast(0)
                    val now = SystemClock.uptimeMillis()
                    if (lastSyncPos >= 0 && now - lastSyncAt < 1000) {
                        val dev = p - (lastSyncPos + (now - lastSyncAt).toInt())
                        if (Math.abs(dev) > 60) { syncJumps++; if (Math.abs(dev) > syncWorst) syncWorst = Math.abs(dev) }
                    }
                    lastSyncPos = p; lastSyncAt = now
                    p
                },
                { mediaPlayer?.duration ?: songDurationMs })
            hp.setData(heFile, strengthAmp, 0)
            hp.prepare()
            hapticPlayer = hp
            statusText.text = "RichTapPlayer READY! (Official SDK | Strength=$strengthAmp | ${heFile.length()} bytes)"
        } catch (t: Throwable) {
            statusText.text = "RichTapPlayer prepare error: ${t.message}"
        }
    }

    private fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            mp.pause()
            try { hapticPlayer?.pause() } catch (_: Throwable) {}
            handler.removeCallbacks(uiTick)
            playPauseBtn.text = "Play"
        } else {
            if (activeHeFile != null && hapticPlayer == null) {
                prepareHapticPlayer()
            }
            mp.start()
            try { hapticPlayer?.start() } catch (t: Throwable) {
                statusText.text = "RichTapPlayer start error: ${t.message}"
            }
            playPauseBtn.text = "Pause"
            handler.removeCallbacks(uiTick)
            handler.post(uiTick)
        }
    }

    private fun releasePlayers() {
        handler.removeCallbacks(uiTick)
        try { hapticPlayer?.stop() } catch (_: Throwable) {}
        try { hapticPlayer?.release() } catch (_: Throwable) {}
        hapticPlayer = null
        try { mediaPlayer?.stop() } catch (_: Throwable) {}
        try { mediaPlayer?.release() } catch (_: Throwable) {}
        mediaPlayer = null
    }

    private fun queryName(uri: Uri): String {
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && idx >= 0) return c.getString(idx)
        }
        return uri.lastPathSegment ?: "Selected File"
    }

    private fun fmtTime(ms: Int): String {
        val sec = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(sec / 60, sec % 60)
    }

    override fun onDestroy() {
        releasePlayers()
        super.onDestroy()
    }
}
