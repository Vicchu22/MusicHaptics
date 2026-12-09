package com.vchu.musichaptics

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.*
import android.media.audiofx.HapticGenerator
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
    private var track: AudioTrack? = null
    private var hg: HapticGenerator? = null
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
        run = true; Status.running = true; Status.hitsL = 0; Status.hitsM = 0; Status.hitsH = 0; Status.msg = "Listening..."
        var tr: AudioTrack? = null
        val cfgp = getSharedPreferences("cfg", MODE_PRIVATE)
        if (cfgp.getBoolean("engine", false)) {
            try {
                val ta = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).setHapticChannelsMuted(false).build()
                val tf = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(44100).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
                val tmin = AudioTrack.getMinBufferSize(44100, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
                val t = AudioTrack.Builder().setAudioAttributes(ta).setAudioFormat(tf)
                    .setBufferSizeInBytes(max(tmin * 2, 4096)).setTransferMode(AudioTrack.MODE_STREAM)
                    .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY).build()
                t.setVolume(cfgp.getInt("evol", 0) / 100f)
                val ok = HapticGenerator.isAvailable()
                if (ok) { hg = HapticGenerator.create(t.audioSessionId); hg?.setEnabled(true) }
                t.play(); tr = t; track = t
                Status.msg = "Engine mode (HapticGenerator " + (if (ok) "ON" else "NOT AVAILABLE") + ")"
            } catch (e: Throwable) { Status.msg = "Engine error: $e" }
        }
        th = Thread {
            val prefs = getSharedPreferences("cfg", MODE_PRIVATE)
            val buf = ShortArray(1024)            // 512 stereo frames = ~11.6 ms
            fun co(f: Double) = (1.0 - exp(-2.0 * Math.PI * f / 44100.0)).toFloat()
            val aL = co(150.0); val aM = co(500.0); val aH = co(6000.0)
            var l1 = 0f; var l2 = 0f; var m1 = 0f; var m2 = 0f; var h1 = 0f; var h2 = 0f
            var avgL = 0f; var avgM = 0f; var avgH = 0f; var pL = 0f; var pM = 0f; var pH = 0f
            var lastL = 0L; var lastM = 0L; var lastH = 0L; var blocks = 0
            var sens = 1.9f; var detail = 0; var useMid = false; var style = -1
            var set = EffectSet(this, 0)
            r.startRecording()
            while (run) {
                val n = r.read(buf, 0, buf.size)
                if (n <= 1) continue
                tr?.write(buf, 0, n)
                if (blocks++ % 40 == 0) {
                    sens = 2.6f - 1.4f * (prefs.getInt("sens", 50) / 100f)
                    detail = prefs.getInt("detail", 40); useMid = prefs.getBoolean("mid", false)
                    val st = prefs.getInt("style", 0)
                    if (st != style) { style = st; set = EffectSet(this, st) }
                }
                var sl = 0f; var sm = 0f; var sh = 0f; var k = 0; var i = 0
                while (i + 1 < n) {
                    val x = (buf[i] + buf[i + 1]) / 65536f
                    l1 += aL * (x - l1); l2 += aL * (l1 - l2)
                    m1 += aM * (x - m1); m2 += aM * (m1 - m2)
                    h1 += aH * (x - h1); h2 += aH * (h1 - h2)
                    val lo = l2; val md = m2 - l2; val hi = x - h2
                    sl += lo * lo; sm += md * md; sh += hi * hi; k++; i += 2
                }
                val kk = max(k, 1)
                val eL = sqrt(sl / kk); val eM = sqrt(sm / kk); val eH = sqrt(sh / kk)
                Status.level = eL
                val now = SystemClock.uptimeMillis()
                val sensX = 3.0f - 1.6f * (detail / 100f)
                var band = -1; var tier = 1
                if (tr == null && eL > 0.01f && eL > avgL * sens && eL > pL * 1.05f && now - lastL > 70) {
                    val ratio = eL / max(avgL, 1e-4f)
                    tier = if (ratio > sens * 1.8f) 3 else if (ratio > sens * 1.3f) 2 else 1
                    band = 0; lastL = now; Status.hitsL++
                } else if (tr == null && useMid && eM > 0.006f && eM > avgM * sens * 1.2f && eM > pM * 1.1f && now - lastM > 60 && now - lastL > 55) {
                    tier = if (eM > avgM * sens * 1.9f) 2 else 1
                    band = 1; lastM = now; Status.hitsM++
                } else if (tr == null && detail > 0 && eH > 0.003f && eH > avgH * sensX && eH > pH * 1.1f && now - lastH > 45 && now - lastL > 55) {
                    band = 2; lastH = now; Status.hitsH++
                }
                if (band >= 0) Pulse.play(this, set.get(band, tier))
                avgL = avgL * 0.97f + eL * 0.03f; avgM = avgM * 0.97f + eM * 0.03f; avgH = avgH * 0.97f + eH * 0.03f
                pL = eL; pM = eM; pH = eH
            }
        }.also { it.start() }
    }

    override fun onDestroy() {
        run = false
        try { th?.join(500) } catch (_: Throwable) {}
        try { rec?.stop() } catch (_: Throwable) {}
        try { rec?.release() } catch (_: Throwable) {}
        try { proj?.stop() } catch (_: Throwable) {}
        try { hg?.release() } catch (_: Throwable) {}
        try { track?.stop(); track?.release() } catch (_: Throwable) {}
        Pulse.cancel(this)
        Status.running = false; Status.msg = "Stopped"
        super.onDestroy()
    }
}
