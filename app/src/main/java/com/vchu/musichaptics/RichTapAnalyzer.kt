package com.vchu.musichaptics

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

data class HeEvent(
    val timeMs: Long,
    val isContinuous: Boolean,
    val durationMs: Int,
    val intensity: Int,
    val frequency: Int,
    val midFreqShift: Int = 0
)

data class HeChunk(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val json: String,
    val eventCount: Int
)

data class RichTapTrack(
    val chunks: List<HeChunk>,
    val durationMs: Long,
    val transientCount: Int,
    val continuousCount: Int
)

object RichTapAnalyzer {

    fun analyze(
        context: Context,
        uri: Uri,
        mode: Int,
        bassSens: Int,
        detailSens: Int
    ): RichTapTrack {
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)

        var trackIdx = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if ((f.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                trackIdx = i; format = f; break
            }
        }
        if (trackIdx < 0 || format == null) {
            extractor.release()
            throw IllegalArgumentException("No audio track found")
        }

        extractor.selectTrack(trackIdx)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val durationMs = if (format.containsKey(MediaFormat.KEY_DURATION)) {
            format.getLong(MediaFormat.KEY_DURATION) / 1000L
        } else 0L

        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        fun coeff(hz: Double) = (1.0 - exp(-2.0 * PI * hz / sampleRate.toDouble())).toFloat()
        val aBass = coeff(130.0)
        val aMid = coeff(1100.0)
        val aHigh = coeff(5500.0)

        var b1 = 0f; var b2 = 0f
        var m1 = 0f; var m2 = 0f
        var h1 = 0f; var h2 = 0f

        val winSamples = max(1, (sampleRate * 0.020).toInt())
        var sumB = 0f; var sumM = 0f; var sumH = 0f
        var winCount = 0

        val eBass = ArrayList<Float>(4096)
        val eMid = ArrayList<Float>(4096)
        val eHigh = ArrayList<Float>(4096)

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
                            for (c in 0 until channels) mono += shorts.get(s + c)
                            mono /= (channels * 32768f)
                            s += channels

                            b1 += aBass * (mono - b1); b2 += aBass * (b1 - b2)
                            m1 += aMid * (mono - m1); m2 += aMid * (m1 - m2)
                            h1 += aHigh * (mono - h1); h2 += aHigh * (h1 - h2)

                            val lo = b2
                            val md = m2 - b2
                            val hi = mono - h2
                            sumB += lo * lo; sumM += md * md; sumH += hi * hi
                            winCount++

                            if (winCount >= winSamples) {
                                eBass.add(sqrt(sumB / winCount))
                                eMid.add(sqrt(sumM / winCount))
                                eHigh.add(sqrt(sumH / winCount))
                                sumB = 0f; sumM = 0f; sumH = 0f; winCount = 0
                            }
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputDone = true
                }
            }
        } finally {
            try { codec.stop() } catch (_: Throwable) {}
            try { codec.release() } catch (_: Throwable) {}
            try { extractor.release() } catch (_: Throwable) {}
        }

        val totalFrames = eBass.size
        val actualDurMs = if (durationMs > 0L) durationMs else totalFrames * 20L
        if (totalFrames < 5) return RichTapTrack(emptyList(), actualDurMs, 0, 0)

        fun pct95(list: List<Float>): Float {
            val sorted = list.sorted()
            return max(sorted[(sorted.size * 95) / 100], 0.01f)
        }
        val normB = pct95(eBass)
        val normM = pct95(eMid)
        val normH = pct95(eHigh)

        val fluxB = FloatArray(totalFrames)
        val fluxM = FloatArray(totalFrames)
        val fluxH = FloatArray(totalFrames)
        for (i in 1 until totalFrames) {
            fluxB[i] = max(0f, (eBass[i] - eBass[i - 1]) / normB)
            fluxM[i] = max(0f, (eMid[i] - eMid[i - 1]) / normM)
            fluxH[i] = max(0f, (eHigh[i] - eHigh[i - 1]) / normH)
        }

        val bassMult = 2.6f - 1.3f * (bassSens / 100f)
        val detailMult = 3.0f - 1.4f * (detailSens / 100f)

        val events = ArrayList<HeEvent>(512)
        var lastEventEndMs = -200L
        var lastBassMs = -200L
        var i = 2
        while (i < totalFrames - 2) {
            val tMs = i * 20L
            val loIdx = max(0, i - 25)
            val hiIdx = min(totalFrames - 1, i + 25)
            var mFB = 0f; var mFM = 0f; var mFH = 0f
            val span = (hiIdx - loIdx + 1).toFloat()
            for (k in loIdx..hiIdx) {
                mFB += fluxB[k]; mFM += fluxM[k]; mFH += fluxH[k]
            }
            mFB = max(mFB / span, 0.015f)
            mFM = max(mFM / span, 0.015f)
            mFH = max(mFH / span, 0.015f)

            val isPeakB = fluxB[i] > fluxB[i - 1] && fluxB[i] >= fluxB[i + 1]
            val isPeakM = fluxM[i] > fluxM[i - 1] && fluxM[i] >= fluxM[i + 1]
            val isPeakH = fluxH[i] > fluxH[i - 1] && fluxH[i] >= fluxH[i + 1]

            if (isPeakB && fluxB[i] > mFB * bassMult && (eBass[i] / normB) > 0.22f && tMs >= lastEventEndMs + 110L) {
                val intensity = ((eBass[i] / normB) * 90f).toInt().coerceIn(55, 100)
                val freq = if (intensity > 82) 24 else 32
                events.add(HeEvent(tMs, false, 0, intensity, freq))
                lastEventEndMs = tMs + 40L
                lastBassMs = tMs
                i += 4
                continue
            }

            if (mode != 1 && tMs >= lastEventEndMs + 120L && tMs >= lastBassMs + 150L && (eBass[i] / normB) > 0.58f) {
                var j = i + 1
                var peakE = eBass[i] / normB
                while (j < totalFrames && (j - i) * 20 < 460 && (eBass[j] / normB) > 0.45f) {
                    peakE = max(peakE, eBass[j] / normB)
                    if (fluxB[j] > mFB * bassMult * 1.1f) break
                    j++
                }
                val dur = (j - i) * 20
                if (dur >= 180) {
                    val intensity = (peakE * 72f).toInt().coerceIn(38, 82)
                    events.add(HeEvent(tMs, true, dur, intensity, 30, midFreqShift = 8))
                    lastEventEndMs = tMs + dur + 40L
                    i = j
                    continue
                }
            }

            if (mode != 2 && detailSens > 10 && isPeakM && fluxM[i] > mFM * detailMult &&
                (eMid[i] / normM) > 0.28f && tMs >= lastEventEndMs + 110L
            ) {
                val intensity = ((eMid[i] / normM) * 70f).toInt().coerceIn(40, 78)
                events.add(HeEvent(tMs, false, 0, intensity, 56))
                lastEventEndMs = tMs + 35L
                i += 4
                continue
            }

            if (mode != 2 && detailSens > 35 && isPeakH && fluxH[i] > mFH * (detailMult * 1.15f) &&
                (eHigh[i] / normH) > 0.30f && tMs >= lastEventEndMs + 110L
            ) {
                val intensity = ((eHigh[i] / normH) * 48f).toInt().coerceIn(25, 52)
                events.add(HeEvent(tMs, false, 0, intensity, 82))
                lastEventEndMs = tMs + 30L
                i += 3
                continue
            }

            i++
        }

        val chunks = ArrayList<HeChunk>()
        var idx = 0
        while (idx < events.size) {
            val chunkStart = events[idx].timeMs
            val group = ArrayList<HeEvent>(12)
            while (idx < events.size && group.size < 12) {
                val ev = events[idx]
                if (ev.timeMs - chunkStart > 3500L && group.isNotEmpty()) break
                group.add(ev)
                idx++
            }
            val lastEv = group.last()
            val chunkEnd = lastEv.timeMs + if (lastEv.isContinuous) lastEv.durationMs.toLong() else 50L
            chunks.add(HeChunk(chunkStart, chunkEnd, buildHeJson(chunkStart, group), group.size))
        }

        val tCnt = events.count { !it.isContinuous }
        val cCnt = events.count { it.isContinuous }
        return RichTapTrack(chunks, actualDurMs, tCnt, cCnt)
    }

    private fun buildHeJson(baseTimeMs: Long, group: List<HeEvent>): String {
        val sb = StringBuilder(512)
        sb.append("""{"Metadata":{"Version":1,"Created":"2026-01-01","Description":"MH"},"Pattern":[""")
        group.forEachIndexed { idx, ev ->
            if (idx > 0) sb.append(',')
            val rel = (ev.timeMs - baseTimeMs).coerceAtLeast(0L)
            if (ev.isContinuous) {
                val dur = ev.durationMs.coerceAtLeast(100)
                val t1 = dur / 3
                val t2 = (dur * 2) / 3
                sb.append("""{"Event":{"Type":"continuous","RelativeTime":$rel,"Duration":$dur,"Parameters":{"Intensity":${ev.intensity},"Frequency":${ev.frequency},"Curve":[""")
                sb.append("""{"Time":0,"Intensity":0.0,"Frequency":0},""")
                sb.append("""{"Time":$t1,"Intensity":0.9,"Frequency":${ev.midFreqShift}},""")
                sb.append("""{"Time":$t2,"Intensity":0.75,"Frequency":0},""")
                sb.append("""{"Time":$dur,"Intensity":0.0,"Frequency":0}]}}}""")
            } else {
                sb.append("""{"Event":{"Type":"transient","RelativeTime":$rel,"Parameters":{"Intensity":${ev.intensity},"Frequency":${ev.frequency}}}}""")
            }
        }
        sb.append("]}")
        return sb.toString()
    }
}
