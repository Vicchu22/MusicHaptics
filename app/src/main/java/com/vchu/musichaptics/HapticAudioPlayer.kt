package com.vchu.musichaptics

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

class HapticAudioPlayer(
    private val context: Context,
    private val uri: Uri,
    private val dsp: HapticDsp,
    private val onInfo: (String) -> Unit,
    private val onCompleted: () -> Unit,
    private val onError: (String) -> Unit
) {
    @Volatile var isPlaying = false
        private set
    @Volatile private var stopRequested = false
    @Volatile var currentPositionMs = 0L
        private set
    @Volatile var durationMs = 0L
        private set

    var usageType: Int = AudioAttributes.USAGE_MEDIA
    private var playThread: Thread? = null

    private val vibrator: Vibrator =
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
    private val vibAttrs = VibrationAttributes.Builder()
        .setUsage(VibrationAttributes.USAGE_TOUCH)
        .build()

    fun probeDuration(): Long {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(context, uri, null)
            for (i in 0 until ex.trackCount) {
                val f = ex.getTrackFormat(i)
                if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                    val d = if (f.containsKey(MediaFormat.KEY_DURATION)) f.getLong(MediaFormat.KEY_DURATION) / 1000L else 0L
                    durationMs = d
                    return d
                }
            }
            0L
        } finally {
            try { ex.release() } catch (_: Throwable) {}
        }
    }

    private fun buildTrack(targetRate: Int, useHapticA: Boolean): Pair<AudioTrack, Boolean> {
        val stereoMin = AudioTrack.getMinBufferSize(
            targetRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (useHapticA) {
            try {
                val hapticMask = try {
                    AudioFormat::class.java.getField("CHANNEL_OUT_HAPTIC_A").getInt(null)
                } catch (_: Throwable) {
                    (1 shl 31)
                }
                val outMask = AudioFormat.CHANNEL_OUT_STEREO or hapticMask
                val t = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(usageType)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .setHapticChannelsMuted(false)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(targetRate)
                            .setChannelMask(outMask)
                            .build()
                    )
                    .setBufferSizeInBytes(max((stereoMin * 3) / 2, 12288))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                t.play()
                return t to true
            } catch (_: Throwable) {
                // Fall back cleanly to 2-ch Stereo + crisp onset vibrator
            }
        }

        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(usageType)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(targetRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build()
            )
            .setBufferSizeInBytes(max(stereoMin * 2, 8192))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.play()
        return t to false
    }

    fun start(fromMs: Long) {
        stop()
        stopRequested = false
        isPlaying = true
        currentPositionMs = fromMs.coerceAtLeast(0L)
        dsp.reset()

        playThread = Thread {
            var extractor: MediaExtractor? = null
            var codec: MediaCodec? = null
            var track: AudioTrack? = null
            try {
                extractor = MediaExtractor().apply { setDataSource(context, uri, null) }
                var trackIdx = -1
                var format: MediaFormat? = null
                for (i in 0 until extractor.trackCount) {
                    val f = extractor.getTrackFormat(i)
                    if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                        trackIdx = i; format = f; break
                    }
                }
                if (trackIdx < 0 || format == null) throw IllegalStateException("No audio track")
                extractor.selectTrack(trackIdx)
                if (fromMs > 0L) extractor.seekTo(fromMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)

                val mime = format.getString(MediaFormat.KEY_MIME)!!
                val srcRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                if (durationMs <= 0L && format.containsKey(MediaFormat.KEY_DURATION)) {
                    durationMs = format.getLong(MediaFormat.KEY_DURATION) / 1000L
                }

                codec = MediaCodec.createDecoderByType(mime).apply {
                    configure(format, null, null, 0)
                    start()
                }

                val targetRate = 48000
                val (builtTrack, hapticAActive) = buildTrack(targetRate, useHapticA = true)
                track = builtTrack
                onInfo(
                    if (hapticAActive) "3-Ch hardware haptic-A ACTIVE! (${srcRate}Hz ${channels}ch)"
                    else "haptic-A blocked by MIUI -> Crisp Spectral-Flux Beat Mode"
                )

                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false

                val step = srcRate.toDouble() / targetRate.toDouble()
                var frac = 0.0
                var prevL = 0f; var prevR = 0f; var prevH = 0f
                val outCh = if (hapticAActive) 3 else 2
                var outBufArr = ShortArray(8192 * outCh)

                // Fallback Spectral-Flux / Onset state (runs at 48 kHz)
                fun coeff(hz: Double) = (1.0 - exp(-2.0 * PI * hz / targetRate.toDouble())).toFloat()
                val aBass = coeff(130.0)
                val aMid = coeff(900.0)
                var b1 = 0f; var b2 = 0f; var m1 = 0f; var m2 = 0f
                var winB = 0f; var winM = 0f; var winCnt = 0
                var prevEB = 0f; var prevEM = 0f
                var avgFluxB = 0.002f; var avgFluxM = 0.002f
                var lastHitMs = -300L
                var lastBuzzMs = -300L

                val hasHeavy = vibrator.areEffectsSupported(VibrationEffect.EFFECT_HEAVY_CLICK)[0] == Vibrator.VIBRATION_EFFECT_SUPPORT_YES
                val hasClick = vibrator.areEffectsSupported(VibrationEffect.EFFECT_CLICK)[0] == Vibrator.VIBRATION_EFFECT_SUPPORT_YES
                val hasTick = vibrator.areEffectsSupported(VibrationEffect.EFFECT_TICK)[0] == Vibrator.VIBRATION_EFFECT_SUPPORT_YES

                while (!stopRequested && !outputDone) {
                    if (!inputDone) {
                        val inIdx = codec.dequeueInputBuffer(10_000)
                        if (inIdx >= 0) {
                            val buf = codec.getInputBuffer(inIdx)!!
                            val read = extractor.readSampleData(buf, 0)
                            if (read < 0) {
                                codec.queueInputBuffer(inIdx, 0, 0, 0L, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, read, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }

                    val outIdx = codec.dequeueOutputBuffer(info, 10_000)
                    if (outIdx >= 0) {
                        val outBuf = codec.getOutputBuffer(outIdx)!!
                        if (info.size > 0 && !stopRequested) {
                            outBuf.order(ByteOrder.LITTLE_ENDIAN)
                            val shorts = outBuf.asShortBuffer()
                            val totalShorts = info.size / 2
                            val inFrames = totalShorts / channels
                            val maxOutFrames = ((inFrames * targetRate) / srcRate) + 16
                            if (outBufArr.size < maxOutFrames * outCh) outBufArr = ShortArray(maxOutFrames * outCh)

                            var outPos = 0
                            var f = 0
                            while (f < inFrames) {
                                val base = f * channels
                                val curL = shorts.get(base) / 32768f
                                val curR = if (channels >= 2) shorts.get(base + 1) / 32768f else curL
                                val curH = if (channels >= 3) shorts.get(base + 2) / 32768f else 0f

                                while (frac < 1.0) {
                                    val l = (prevL + (curL - prevL) * frac.toFloat()).coerceIn(-1f, 1f)
                                    val r = (prevR + (curR - prevR) * frac.toFloat()).coerceIn(-1f, 1f)
                                    val h = (prevH + (curH - prevH) * frac.toFloat()).coerceIn(-1f, 1f)
                                    val mono = (l + r) * 0.5f

                                    outBufArr[outPos++] = (l * 32767f).toInt().toShort()
                                    outBufArr[outPos++] = (r * 32767f).toInt().toShort()
                                    if (hapticAActive) {
                                        outBufArr[outPos++] = dsp.processSample(mono, h)
                                    } else {
                                        // 15ms onset window (720 samples) on mono signal
                                        b1 += aBass * (mono - b1); b2 += aBass * (b1 - b2)
                                        m1 += aMid * (mono - m1); m2 += aMid * (m1 - m2)
                                        val lo = b2
                                        val md = m2 - b2
                                        winB += lo * lo
                                        winM += md * md
                                        winCnt++
                                        if (winCnt >= 720) {
                                            val eB = sqrt(winB / winCnt)
                                            val eM = sqrt(winM / winCnt)
                                            winB = 0f; winM = 0f; winCnt = 0

                                            val fluxB = max(0f, eB - prevEB)
                                            val fluxM = max(0f, eM - prevEM)
                                            prevEB = eB; prevEM = eM

                                            val nowMs = currentPositionMs
                                            val sensFactor = 3.2f - 1.6f * (dsp.sensitivityPct / 100f) // 3.2 .. 1.6
                                            val strengthScale = (dsp.strengthPct / 100f).coerceIn(0.3f, 1.3f)

                                            // Mode 3 on fallback = Ch3 pass-through unavailable; treat as Mode 0
                                            val mode = if (dsp.mode == 3) 0 else dsp.mode

                                            // Keep min 170ms between hits so motor never muddies (~3-4 crisp hits/sec max)
                                            if (nowMs - lastHitMs >= 170L) {
                                                if (fluxB > 0.008f && fluxB > avgFluxB * sensFactor) {
                                                    val eff = if (hasHeavy && fluxB > avgFluxB * sensFactor * 1.4f) {
                                                        VibrationEffect.createPredefined(VibrationEffect.EFFECT_HEAVY_CLICK)
                                                    } else if (hasClick) {
                                                        VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK)
                                                    } else {
                                                        VibrationEffect.createOneShot(24L, (220 * strengthScale).toInt().coerceIn(50, 255))
                                                    }
                                                    vibrator.vibrate(eff, vibAttrs)
                                                    lastHitMs = nowMs
                                                } else if (mode != 2 && fluxM > 0.009f && fluxM > avgFluxM * sensFactor * 1.15f) {
                                                    val eff = if (hasTick) {
                                                        VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK)
                                                    } else {
                                                        VibrationEffect.createOneShot(12L, (150 * strengthScale).toInt().coerceIn(35, 255))
                                                    }
                                                    vibrator.vibrate(eff, vibAttrs)
                                                    lastHitMs = nowMs
                                                } else if (mode != 1 && eB > 0.11f && nowMs - lastBuzzMs >= 210L && nowMs - lastHitMs >= 180L) {
                                                    val amp = (eB * 380f * strengthScale).toInt().coerceIn(40, 200)
                                                    vibrator.vibrate(VibrationEffect.createOneShot(38L, amp), vibAttrs)
                                                    lastBuzzMs = nowMs
                                                    lastHitMs = nowMs
                                                }
                                            }

                                            avgFluxB = avgFluxB * 0.90f + fluxB * 0.10f
                                            avgFluxM = avgFluxM * 0.90f + fluxM * 0.10f
                                        }
                                    }
                                    frac += step
                                }
                                frac -= 1.0
                                prevL = curL; prevR = curR; prevH = curH
                                f++
                            }

                            if (outPos > 0) {
                                track.write(outBufArr, 0, outPos)
                                val headFrames = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                                currentPositionMs = fromMs + (headFrames * 1000L) / targetRate
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outputDone = true
                        }
                    }
                }

                if (!stopRequested) {
                    isPlaying = false
                    onCompleted()
                }
            } catch (t: Throwable) {
                isPlaying = false
                if (!stopRequested) onError(t.message ?: t.toString())
            } finally {
                isPlaying = false
                try { vibrator.cancel() } catch (_: Throwable) {}
                try { track?.stop() } catch (_: Throwable) {}
                try { track?.release() } catch (_: Throwable) {}
                try { codec?.stop() } catch (_: Throwable) {}
                try { codec?.release() } catch (_: Throwable) {}
                try { extractor?.release() } catch (_: Throwable) {}
            }
        }.also { it.start() }
    }

    fun stop() {
        stopRequested = true
        isPlaying = false
        try { vibrator.cancel() } catch (_: Throwable) {}
        try { playThread?.join(350) } catch (_: Throwable) {}
        playThread = null
    }
}
