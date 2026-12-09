package com.vchu.musichaptics

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Records the audio other apps (Poweramp) are playing, finds bass/kick hits, and vibrates on them. */
class CaptureService : Service() {
    private var proj: MediaProjection? = null
    private var rec: AudioRecord? = null
    private var th: Thread? = null
    @Volatile private var run = false

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("mh", "Music Haptics", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "mh").setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Music Haptics is running").setContentText("Tap to open").setContentIntent(open).setOngoing(true).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        @Suppress("DEPRECATION")
        val data = i?.getParcelableExtra<Intent>("data")
        val code = i?.getIntExtra("code", 0) ?: 0
        if (data == null) { Status.msg = "No capture permission"; stopSelf(); return START_NOT_STICKY }
        try {
            val p = getSystemService(MediaProjectionManager::class.java).getMediaProjection(code, data)
            p.registerCallback(object : MediaProjection.Callback() { override fun onStop() { stopSelf() } }, Handler(Looper.getMainLooper()))
            proj = p
            startCapture(p)
        } catch (t: Throwable) { Status.msg = "Error: $t"; stopSelf() }
        return START_NOT_STICKY
    }

    private fun startCapture(p: MediaProjection) {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(p)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(44100).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val min = AudioRecord.getMinBufferSize(44100, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val r = AudioRecord.Builder().setAudioFormat(fmt).setAudioPlaybackCaptureConfig(cfg)
            .setBufferSizeInBytes(max(min * 2, 8192)).build()
        rec = r
        run = true; Status.running = true; Status.hits = 0; Status.msg = "Listening..."
        th = Thread {
            val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
            val buf = ShortArray(1024)            // 512 stereo frames = ~11.6 ms
            val a = (1.0 - exp(-2.0 * Math.PI * 150.0 / 44100.0)).toFloat()   // ~150 Hz low-pass
            var y1 = 0f; var y2 = 0f; var avg = 0f; var last = 0L; var blocks = 0
            var sens = 1.9f; var maxScale = 1f
            r.startRecording()
            while (run) {
                val n = r.read(buf, 0, buf.size)
                if (n <= 1) continue
                if (blocks++ % 40 == 0) {
                    sens = 2.6f - 1.4f * (prefs.getInt("sens", 50) / 100f)
                    maxScale = 0.3f + 0.7f * (prefs.getInt("power", 100) / 100f)
                }
                var sum = 0f; var k = 0; var i = 0
                while (i + 1 < n) {
                    val x = (buf[i] + buf[i + 1]) / 65536f
                    y1 += a * (x - y1); y2 += a * (y1 - y2)
                    sum += y2 * y2; k++; i += 2
                }
                val e = sqrt(sum / max(k, 1))
                Status.level = e
                val now = SystemClock.uptimeMillis()
                if (e > 0.01f && e > avg * sens && now - last > 90) {
                    val ratio = e / max(avg, 1e-4f)
                    Pulse.fire(this, min(maxScale, 0.3f + (ratio - sens) * 0.3f))
                    last = now; Status.hits++
                }
                avg = avg * 0.97f + e * 0.03f
            }
        }.also { it.start() }
    }

    override fun onDestroy() {
        run = false
        try { th?.join(500) } catch (_: Throwable) {}
        try { rec?.stop() } catch (_: Throwable) {}
        try { rec?.release() } catch (_: Throwable) {}
        try { proj?.stop() } catch (_: Throwable) {}
        Pulse.cancel(this)
        Status.running = false; Status.msg = "Stopped"
        super.onDestroy()
    }
}
