package com.vchu.musichaptics

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sqrt

enum class HapticKind {
    THUD,        // Deep punchy kick
    HEAVY,       // Strong punch
    CLICK,       // Crisp snare/mid accent
    TICK,        // Subtle high-hat/detail
    BASS_BUZZ    // Short warm low-end rumble
}

data class HapticEvent(
    val timeMs: Long,
    val kind: HapticKind,
    val strength: Float // 0.2f .. 1.0f
)

data class AnalysisResult(
    val events: List<HapticEvent>,
    val durationMs: Long,
    val sampleRate: Int
)

object SongAnalyzer {

    /**
     * Decodes any audio URI (MP3, FLAC, OGG, M4A, WAV) to PCM using Android's MediaExtractor + MediaCodec
     * and builds a mixed haptic timeline combining punchy transients + sustained bass rumble.
     */
    fun analyze(
        context: Context,
        uri: Uri,
        mixMode: Int, // 0 = Mixed (Punch + Bass Buzz), 1 = Punchy Hits Only, 2 = Bass Focus
        bassSensitivity: Int,   // 0..100
        detailSensitivity: Int  // 0..100
    ): AnalysisResult {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)

        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            val mime = f.getString(MediaFormat.KEY_MIME) ?: ""
            if (mime.startsWith("audio/")) {
                trackIndex = i
                format = f
                break
            }
        }
        if (trackIndex < 0 || format == null) {
            extractor.release()
            throw IllegalArgumentException("No audio track found in file")
        }

        extractor.selectTrack(trackIndex)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val durationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
            format.getLong(MediaFormat.KEY_DURATION) / 1000L
        } else 0L

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        fun coeff(hz: Double) = (1.0 - exp(-2.0 * Math.PI * hz / sampleRate.toDouble())).toFloat()
        val aLow = coeff(140.0)
        val aMid = coeff(900.0)
        val aHigh = coeff(5000.0)

        var l1 = 0f; var l2 = 0f
        var m1 = 0f; var m2 = 0f
        var h1 = 0f; var h2 = 0f

        var avgL = 0f; var avgM = 0f; var avgH = 0f
        var prevL = 0f; var prevM = 0f; var prevH = 0f

        var lastBassAt = -200L
        var lastMidAt = -200L
        var lastHighAt = -200L
        var lastAnyAt = -200L
        var lastBuzzAt = -200L

        val bassMult = 2.4f - 1.2f * (bassSensitivity / 100f)     // 2.4 .. 1.2
        val detailMult = 2.8f - 1.4f * (detailSensitivity / 100f) // 2.8 .. 1.4

        val frameWindowSamples = max(1, (sampleRate * 0.015).toInt()) // 15ms analysis window
        var sumL = 0f; var sumM = 0f; var sumH = 0f
        var winCount = 0
        var totalFrames = 0L

        val events = ArrayList<HapticEvent>(1024)
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false

        try {
            while (!outputDone) {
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
                    if (info.size > 0) {
                        outBuf.order(ByteOrder.LITTLE_ENDIAN)
                        val shorts = outBuf.asShortBuffer()
                        val totalShorts = info.size / 2
                        var s = 0
                        while (s + channels - 1 < totalShorts) {
                            var mono = 0f
                            for (c in 0 until channels) {
                                mono += shorts.get(s + c)
                            }
                            mono /= (channels * 32768f)
                            s += channels

                            l1 += aLow * (mono - l1); l2 += aLow * (l1 - l2)
                            m1 += aMid * (mono - m1); m2 += aMid * (m1 - m2)
                            h1 += aHigh * (mono - h1); h2 += aHigh * (h1 - h2)

                            val lo = l2
                            val md = m2 - l2
                            val hi = mono - h2

                            sumL += lo * lo
                            sumM += md * md
                            sumH += hi * hi
                            winCount++
                            totalFrames++

                            if (winCount >= frameWindowSamples) {
                                val timeMs = (totalFrames * 1000L) / sampleRate
                                val eL = sqrt(sumL / winCount)
                                val eM = sqrt(sumM / winCount)
                                val eH = sqrt(sumH / winCount)
                                sumL = 0f; sumM = 0f; sumH = 0f; winCount = 0

                                // 1. Kick / Bass transient
                                val isBassHit = eL > 0.015f && eL > avgL * bassMult && eL > prevL * 1.06f
                                if (isBassHit && timeMs - lastBassAt >= 90L) {
                                    val ratio = eL / max(avgL, 1e-4f)
                                    val kind = if (ratio > bassMult * 1.55f) HapticKind.THUD else HapticKind.HEAVY
                                    val strength = ((ratio / (bassMult * 1.8f))).coerceIn(0.45f, 1.0f)
                                    events.add(HapticEvent(timeMs, kind, strength))
                                    lastBassAt = timeMs
                                    lastAnyAt = timeMs
                                } else if (mixMode != 1 && eL > 0.08f && eL > avgL * 1.15f &&
                                    timeMs - lastBassAt >= 110L && timeMs - lastBuzzAt >= 85L
                                ) {
                                    // Sustained bass rumble between kicks (gives the warm buzzy layer)
                                    val strength = (eL * 3.2f).coerceIn(0.25f, 0.75f)
                                    events.add(HapticEvent(timeMs, HapticKind.BASS_BUZZ, strength))
                                    lastBuzzAt = timeMs
                                    lastAnyAt = timeMs
                                } else if (mixMode != 2 && detailSensitivity > 10 &&
                                    eM > 0.012f && eM > avgM * detailMult && eM > prevM * 1.08f &&
                                    timeMs - lastMidAt >= 85L && timeMs - lastAnyAt >= 55L
                                ) {
                                    // 2. Snare / vocal / melody accent
                                    val strength = (eM / max(avgM * detailMult * 1.4f, 1e-4f)).coerceIn(0.35f, 0.85f)
                                    events.add(HapticEvent(timeMs, HapticKind.CLICK, strength))
                                    lastMidAt = timeMs
                                    lastAnyAt = timeMs
                                } else if (mixMode != 2 && detailSensitivity > 30 &&
                                    eH > 0.006f && eH > avgH * (detailMult * 1.15f) && eH > prevH * 1.10f &&
                                    timeMs - lastHighAt >= 70L && timeMs - lastAnyAt >= 50L
                                ) {
                                    // 3. Hi-hat / crisp background detail
                                    val strength = (eH / max(avgH * detailMult * 1.6f, 1e-4f)).coerceIn(0.25f, 0.65f)
                                    events.add(HapticEvent(timeMs, HapticKind.TICK, strength))
                                    lastHighAt = timeMs
                                    lastAnyAt = timeMs
                                }

                                avgL = avgL * 0.94f + eL * 0.06f
                                avgM = avgM * 0.94f + eM * 0.06f
                                avgH = avgH * 0.94f + eH * 0.06f
                                prevL = eL; prevM = eM; prevH = eH
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true
                    }
                }
            }
        } finally {
            try { codec.stop() } catch (_: Throwable) {}
            try { codec.release() } catch (_: Throwable) {}
            try { extractor.release() } catch (_: Throwable) {}
        }

        return AnalysisResult(events, durationMs, sampleRate)
    }
}
