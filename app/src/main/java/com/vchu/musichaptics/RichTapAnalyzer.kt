package com.vchu.musichaptics

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

enum class AacInstrument {
    KICK_DROP,   // AAC 149ms Freq 50 pitch-drop (0 -> -39) — main beat punch
    SUB_BOOM,    // AAC 240ms Freq 30 deep boom (-30 -> -31 -> -29 -> -30) — heavy drops & bass
    SNARE_TAP,   // AAC transient Freq 45 — resonant crisp snare / rhythm
    HI_SPARKLE   // AAC transient Freq 100 — bright accent / hi-hat
}

data class AacEvent(
    val timeMs: Long,
    val instrument: AacInstrument,
    val intensity: Int, // 30..100
    var durationMs: Int // 0 for transient, 105..240 for continuous (trimmed cleanly before next event)
)

data class HeChunk(
    val startTimeMs: Long,
    val endTimeMs: Long,
    val json: String,
    val compiled: Any?,
    val eventCount: Int
)

data class RichTapTrack(
    val chunks: List<HeChunk>,
    val durationMs: Long,
    val kickCount: Int,
    val snareCount: Int,
    val bassCurveCount: Int,
    val detailCount: Int
)

/**
 * AAC-Calibrated Musical RichTap Analyzer (v16):
 * Uses the exact 4 RichTap curve recipes extracted from AAC's official music1.he / music2.he:
 *   1. KICK_DROP:  149ms continuous, Freq=50, 1ms instant attack + 32ms pitch drop (0 -> -39)
 *   2. SUB_BOOM:   240ms continuous, Freq=30, 1ms instant attack + deep -30 sub sustain
 *   3. SNARE_TAP:  transient, Freq=45 (Xiaomi X-axis resonant sweet spot)
 *   4. HI_SPARKLE: transient, Freq=100 (crisp high accent)
 * Packs 16 events per pre-compiled DynamicEffect chunk (matching music1.he / music2.he)
 * and trims continuous durations cleanly so no two events ever collide.
 */
object RichTapAnalyzer {

    private const val FFT_SIZE = 1024
    private const val HOP_SIZE = 512

    private val hann = FloatArray(FFT_SIZE) { i ->
        (0.5 * (1.0 - cos(2.0 * PI * i / (FFT_SIZE - 1)))).toFloat()
    }

    private fun fftInPlace(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2.0 * PI / len
            val wLenRe = cos(ang).toFloat()
            val wLenIm = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var wRe = 1f
                var wIm = 0f
                val half = len shr 1
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }

    fun analyze(
        context: Context,
        uri: Uri,
        mode: Int,      // 0 = AAC Full Groove (Kicks + Sub Booms + Snares), 1 = Crisp Taps Only, 2 = Heavy Bass & Drops
        bassSens: Int,  // 0..100
        detailSens: Int // 0..100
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

        val hzPerBin = sampleRate.toFloat() / FFT_SIZE.toFloat()
        fun binFor(hz: Float) = (hz / hzPerBin).toInt().coerceIn(1, FFT_SIZE / 2 - 1)

        val bSubLo = binFor(32f);    val bSubHi = binFor(115f)
        val bBassHi = binFor(210f)
        val bSnareLo = binFor(220f); val bSnareHi = binFor(1700f)
        val bSnapLo = binFor(1700f); val bSnapHi = binFor(5500f)
        val bHatLo = binFor(6500f);  val bHatHi = binFor(13000f)

        val ringBuf = FloatArray(FFT_SIZE)
        var ringFill = 0
        val re = FloatArray(FFT_SIZE)
        val im = FloatArray(FFT_SIZE)
        val prevMag = FloatArray(FFT_SIZE / 2)

        val eTotal = ArrayList<Float>(8192)
        val eSub = ArrayList<Float>(8192)
        val fKick = ArrayList<Float>(8192)
        val fSnare = ArrayList<Float>(8192)
        val fHat = ArrayList<Float>(8192)

        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false

        fun processFrame() {
            var rmsSum = 0f
            for (k in 0 until FFT_SIZE) {
                val x = ringBuf[k]
                rmsSum += x * x
                re[k] = x * hann[k]
                im[k] = 0f
            }
            fftInPlace(re, im)

            var subE = 0f
            var kickFlux = 0f
            var snareBodyFlux = 0f
            var snareSnapFlux = 0f
            var hatFlux = 0f

            for (b in 1 until FFT_SIZE / 2) {
                val mag = sqrt(re[b] * re[b] + im[b] * im[b])
                val diff = max(0f, mag - prevMag[b])
                prevMag[b] = mag

                if (b in bSubLo..bBassHi) subE += mag
                if (b in bSubLo..bSubHi) kickFlux += diff
                if (b in bSnareLo..bSnareHi) snareBodyFlux += diff
                if (b in bSnapLo..bSnapHi) snareSnapFlux += diff
                if (b in bHatLo..bHatHi) hatFlux += diff
            }

            eTotal.add(sqrt(rmsSum / FFT_SIZE))
            eSub.add(subE / max(1, bBassHi - bSubLo + 1))
            fKick.add(kickFlux / max(1, bSubHi - bSubLo + 1))
            val snareScore = sqrt((snareBodyFlux / max(1, bSnareHi - bSnareLo + 1)) *
                (snareSnapFlux / max(1, bSnapHi - bSnapLo + 1)))
            fSnare.add(snareScore)
            fHat.add(hatFlux / max(1, bHatHi - bHatLo + 1))
        }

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

                            ringBuf[ringFill++] = mono
                            if (ringFill == FFT_SIZE) {
                                processFrame()
                                System.arraycopy(ringBuf, HOP_SIZE, ringBuf, 0, FFT_SIZE - HOP_SIZE)
                                ringFill = FFT_SIZE - HOP_SIZE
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

        val nFrames = eTotal.size
        val hopMs = (HOP_SIZE * 1000.0) / sampleRate.toDouble()
        val actualDurMs = if (durationMs > 0L) durationMs else (nFrames * hopMs).toLong()
        if (nFrames < 10) return RichTapTrack(emptyList(), actualDurMs, 0, 0, 0, 0)

        fun pct(list: List<Float>, p: Int): Float {
            val s = list.sorted()
            return max(s[(s.size * p) / 100], 1e-4f)
        }
        val refTotal = pct(eTotal, 95)
        val refSub = pct(eSub, 95)
        val refKick = pct(fKick, 96)
        val refSnare = pct(fSnare, 96)
        val refHat = pct(fHat, 96)

        // Macro song gravity (1.0s window) so loud drops hit full 100 and quiet intros stay gentle
        val gravity = FloatArray(nFrames)
        val gWin = max(1, (500.0 / hopMs).toInt())
        for (i in 0 until nFrames) {
            var sum = 0f
            val lo = max(0, i - gWin)
            val hi = min(nFrames - 1, i + gWin)
            for (k in lo..hi) sum += eTotal[k]
            gravity[i] = ((sum / (hi - lo + 1)) / refTotal).coerceIn(0.20f, 1.15f)
        }

        val kickThresh = 2.35f - 1.15f * (bassSens / 100f)    // 2.35 .. 1.20
        val snareThresh = 2.65f - 1.25f * (detailSens / 100f) // 2.65 .. 1.40
        val hatThresh = 3.10f - 1.30f * (detailSens / 100f)

        val events = ArrayList<AacEvent>(700)
        var lastEventMs = -300L
        val localWin = max(4, (320.0 / hopMs).toInt())

        var i = 2
        while (i < nFrames - 2) {
            val tMs = (i * hopMs).toLong()
            val grav = gravity[i]
            val subNorm = eSub[i] / refSub

            val lo = max(0, i - localWin)
            val hi = min(nFrames - 1, i + localWin)
            var mK = 0f; var mS = 0f; var mH = 0f
            val cnt = (hi - lo + 1).toFloat()
            for (k in lo..hi) { mK += fKick[k]; mS += fSnare[k]; mH += fHat[k] }
            mK = max(mK / cnt, refKick * 0.08f)
            mS = max(mS / cnt, refSnare * 0.08f)
            mH = max(mH / cnt, refHat * 0.08f)

            val pkK = fKick[i] > fKick[i - 1] && fKick[i] >= fKick[i + 1]
            val pkS = fSnare[i] > fSnare[i - 1] && fSnare[i] >= fSnare[i + 1]
            val pkH = fHat[i] > fHat[i - 1] && fHat[i] >= fHat[i + 1]

            // 1. Kick / Bass Hit -> AAC's exact SUB_BOOM (240ms) or KICK_DROP (149ms)!
            if (pkK && fKick[i] > mK * kickThresh && subNorm > 0.16f && tMs - lastEventMs >= 110L) {
                val power = ((fKick[i] / refKick) * 0.50f + subNorm * 0.50f) * (0.50f + 0.60f * grav)
                val intensity = (power * 105f).toInt().coerceIn(55, 100)

                // Check if sub-bass sustains strongly right after the kick -> AAC 240ms SUB_BOOM
                val lookAhead = min(nFrames - 1, i + max(3, (80.0 / hopMs).toInt()))
                val sustainedSub = (eSub[lookAhead] / refSub) > 0.52f && grav > 0.55f

                if (mode == 1) {
                    events.add(AacEvent(tMs, AacInstrument.SNARE_TAP, intensity, 0))
                } else if (sustainedSub || (mode == 2 && intensity >= 82)) {
                    events.add(AacEvent(tMs, AacInstrument.SUB_BOOM, intensity, 240))
                } else {
                    events.add(AacEvent(tMs, AacInstrument.KICK_DROP, intensity, 149))
                }
                lastEventMs = tMs
                i += max(3, (110.0 / hopMs).toInt())
                continue
            }

            // 2. Snare / Clap / Mid Rhythm -> AAC's exact Freq=45 transient!
            if (mode != 2 && detailSens > 10 && pkS && fSnare[i] > mS * snareThresh &&
                (fSnare[i] / refSnare) > 0.20f && tMs - lastEventMs >= 110L
            ) {
                val power = (fSnare[i] / refSnare) * (0.45f + 0.65f * grav)
                val intensity = (power * 100f).toInt().coerceIn(50, 100)
                events.add(AacEvent(tMs, AacInstrument.SNARE_TAP, intensity, 0))
                lastEventMs = tMs
                i += max(3, (105.0 / hopMs).toInt())
                continue
            }

            // 3. Bright Accent / Hi-Hat -> AAC's exact Freq=100 transient!
            if (mode != 2 && detailSens > 45 && pkH && fHat[i] > mH * hatThresh &&
                (fHat[i] / refHat) > 0.28f && tMs - lastEventMs >= 110L
            ) {
                val power = (fHat[i] / refHat) * (0.40f + 0.55f * grav)
                val intensity = (power * 85f).toInt().coerceIn(40, 85)
                events.add(AacEvent(tMs, AacInstrument.HI_SPARKLE, intensity, 0))
                lastEventMs = tMs
                i += max(3, (100.0 / hopMs).toInt())
                continue
            }

            i++
        }

        // Trim continuous durations cleanly before the next event (just like music2.he trims 149ms -> 114ms!)
        for (idx in 0 until events.size - 1) {
            val cur = events[idx]
            if (cur.durationMs > 0) {
                val gap = (events[idx + 1].timeMs - cur.timeMs - 10L).toInt()
                if (gap < cur.durationMs) {
                    cur.durationMs = gap.coerceAtLeast(80)
                }
            }
        }

        // Pack 16 events per chunk (exact music1.he / music2.he PatternList density!) & pre-compile
        val chunks = ArrayList<HeChunk>()
        var idx = 0
        while (idx < events.size) {
            val chunkStart = events[idx].timeMs
            val group = ArrayList<AacEvent>(16)
            while (idx < events.size && group.size < 16) {
                val ev = events[idx]
                if (ev.timeMs - chunkStart > 5500L && group.isNotEmpty()) break
                group.add(ev)
                idx++
            }
            val lastEv = group.last()
            val chunkEnd = lastEv.timeMs + if (lastEv.durationMs > 0) lastEv.durationMs.toLong() else 40L
            val json = buildAacHeJson(chunkStart, group)
            val compiled = RichTapBridge.compileEffect(json)
            chunks.add(HeChunk(chunkStart, chunkEnd, json, compiled, group.size))
        }

        val kickCnt = events.count { it.instrument == AacInstrument.KICK_DROP }
        val boomCnt = events.count { it.instrument == AacInstrument.SUB_BOOM }
        val snareCnt = events.count { it.instrument == AacInstrument.SNARE_TAP }
        val hatCnt = events.count { it.instrument == AacInstrument.HI_SPARKLE }
        return RichTapTrack(chunks, actualDurMs, kickCnt, snareCnt, boomCnt, hatCnt)
    }

    private fun buildAacHeJson(baseTimeMs: Long, group: List<AacEvent>): String {
        val sb = StringBuilder(1024)
        sb.append("""{"Metadata":{"Version":1,"Created":"2026-01-01","Description":"MH"},"Pattern":[""")
        group.forEachIndexed { idx, ev ->
            if (idx > 0) sb.append(',')
            val rel = (ev.timeMs - baseTimeMs).coerceAtLeast(0L)
            when (ev.instrument) {
                AacInstrument.KICK_DROP -> {
                    // AAC exact music1.he / music2.he kick: 1ms attack + 32ms pitch drop (0 -> -39)
                    val dur = ev.durationMs.coerceAtLeast(80)
                    val dropT = min(32, dur - 10)
                    sb.append("""{"Event":{"Type":"continuous","RelativeTime":$rel,"Duration":$dur,"Parameters":{"Intensity":${ev.intensity},"Frequency":50,"Curve":[""")
                    sb.append("""{"Time":0,"Intensity":0,"Frequency":0},""")
                    sb.append("""{"Time":1,"Intensity":1,"Frequency":0},""")
                    sb.append("""{"Time":$dropT,"Intensity":1,"Frequency":-39},""")
                    sb.append("""{"Time":$dur,"Intensity":0,"Frequency":-39}]}}}""")
                }
                AacInstrument.SUB_BOOM -> {
                    // AAC exact music1.he / music2.he heavy bass boom: 1ms attack + deep -30 sub sustain
                    val dur = ev.durationMs.coerceAtLeast(105)
                    val holdT = min(100, dur - 10)
                    sb.append("""{"Event":{"Type":"continuous","RelativeTime":$rel,"Duration":$dur,"Parameters":{"Intensity":${ev.intensity},"Frequency":30,"Curve":[""")
                    sb.append("""{"Time":0,"Intensity":0,"Frequency":-30},""")
                    sb.append("""{"Time":1,"Intensity":1,"Frequency":-31},""")
                    sb.append("""{"Time":$holdT,"Intensity":1,"Frequency":-29},""")
                    sb.append("""{"Time":$dur,"Intensity":0,"Frequency":-30}]}}}""")
                }
                AacInstrument.SNARE_TAP -> {
                    // AAC exact resonant snare/rhythm transient (Freq=45)
                    sb.append("""{"Event":{"Type":"transient","RelativeTime":$rel,"Parameters":{"Intensity":${ev.intensity},"Frequency":45}}}""")
                }
                AacInstrument.HI_SPARKLE -> {
                    // AAC exact bright accent transient (Freq=100)
                    sb.append("""{"Event":{"Type":"transient","RelativeTime":$rel,"Parameters":{"Intensity":${ev.intensity},"Frequency":100}}}""")
                }
            }
        }
        sb.append("]}")
        return sb.toString()
    }
}
