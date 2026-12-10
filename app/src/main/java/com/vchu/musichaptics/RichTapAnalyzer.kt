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

data class CurvePt(
    val timeMs: Int,
    val intensity: Float, // 0.0..1.0
    val freqOffset: Int   // -30..30
)

data class HeEvent(
    val timeMs: Long,
    val isContinuous: Boolean,
    val durationMs: Int,
    val intensity: Int,   // 1..100
    val frequency: Int,   // 0..100
    val curve: List<CurvePt> = emptyList()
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
 * Musical FFT + Dynamic-Gravity RichTap Analyzer:
 * - Uses 1024-point Hann-windowed FFT (512-sample hop, ~11ms resolution)
 * - Preserves true song loudness ("gravity"): quiet intros stay delicate, chorus drops hit heavy
 * - Separates percussive broadband attacks (kick, snare, hi-hat) from sustained bass/808 swells
 * - Shapes continuous RichTap curves directly from the real bass amplitude envelope
 * - Pre-compiles every chunk into a native DynamicEffect for < 1ms playback trigger latency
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
        mode: Int,      // 0 = Full Musical Mix, 1 = Crisp Percussion Only, 2 = Deep Bass & Drops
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

        val bSubLo = binFor(35f);   val bSubHi = binFor(120f)    // Kick + 808 sub
        val bBassHi = binFor(220f)                                // Bass body
        val bSnareLo = binFor(220f); val bSnareHi = binFor(1800f) // Snare body
        val bSnapLo = binFor(1800f); val bSnapHi = binFor(5500f)  // Snare crack / clap
        val bHatLo = binFor(6000f);  val bHatHi = binFor(13000f)  // Hi-hats / sparkle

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
            // True snare/clap has BOTH body and upper crack (ignores smooth vocals!)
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

        // Smooth macro loudness ("gravity") over ~1.2s so chorus drops feel massive & verses stay subtle
        val gravity = FloatArray(nFrames)
        val gWin = max(1, (600.0 / hopMs).toInt())
        for (i in 0 until nFrames) {
            var sum = 0f
            val lo = max(0, i - gWin)
            val hi = min(nFrames - 1, i + gWin)
            for (k in lo..hi) sum += eTotal[k]
            gravity[i] = ((sum / (hi - lo + 1)) / refTotal).coerceIn(0.15f, 1.15f)
        }

        val kickThresh = 2.55f - 1.25f * (bassSens / 100f)    // 2.55 .. 1.30
        val snareThresh = 2.85f - 1.35f * (detailSens / 100f) // 2.85 .. 1.50
        val hatThresh = 3.20f - 1.40f * (detailSens / 100f)

        val events = ArrayList<HeEvent>(600)
        var kickCnt = 0; var snareCnt = 0; var bassCnt = 0; var detailCnt = 0
        var lastEventEndMs = -200L
        var lastKickMs = -200L

        val localWin = max(4, (350.0 / hopMs).toInt())
        var i = 2
        while (i < nFrames - 2) {
            val tMs = (i * hopMs).toLong()
            val grav = gravity[i]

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

            // 1. Kick drum (deep resonant punch scaled by song gravity!)
            val subNorm = eSub[i] / refSub
            if (pkK && fKick[i] > mK * kickThresh && subNorm > 0.18f && tMs >= lastEventEndMs + 95L) {
                val rawPower = ((fKick[i] / refKick) * 0.55f + subNorm * 0.45f) * (0.45f + 0.65f * grav)
                val intensity = (rawPower * 95f).toInt().coerceIn(32, 100)
                val freq = if (intensity > 78) 20 else if (intensity > 55) 28 else 36
                events.add(HeEvent(tMs, false, 0, intensity, freq))
                kickCnt++
                lastEventEndMs = tMs + 35L
                lastKickMs = tMs
                i += max(3, (95.0 / hopMs).toInt())
                continue
            }

            // 2. Real envelope-following sustained bass / 808 curve (Mixed or Bass Focus)
            if (mode != 1 && tMs >= lastEventEndMs + 100L && tMs >= lastKickMs + 130L && subNorm > 0.52f && grav > 0.35f) {
                var j = i + 1
                var peakS = subNorm
                val maxFrames = (480.0 / hopMs).toInt()
                while (j < nFrames && (j - i) < maxFrames && (eSub[j] / refSub) > 0.38f) {
                    peakS = max(peakS, eSub[j] / refSub)
                    if (fKick[j] > mK * kickThresh * 1.05f) break // Cut cleanly before next kick
                    j++
                }
                val durMs = ((j - i) * hopMs).toInt()
                if (durMs >= 160) {
                    val baseInt = (peakS * (0.45f + 0.6f * grav) * 78f).toInt().coerceIn(28, 86)
                    // Build 4-point curve directly from the song's real bass contour
                    val idx1 = i + (j - i) / 3
                    val idx2 = i + ((j - i) * 2) / 3
                    val p1 = ((eSub[idx1] / refSub) / max(peakS, 0.01f)).coerceIn(0.3f, 1.0f)
                    val p2 = ((eSub[idx2] / refSub) / max(peakS, 0.01f)).coerceIn(0.25f, 1.0f)
                    val curve = listOf(
                        CurvePt(0, 0.0f, 0),
                        CurvePt(durMs / 3, p1, 6),
                        CurvePt((durMs * 2) / 3, p2, -6),
                        CurvePt(durMs, 0.0f, 0)
                    )
                    events.add(HeEvent(tMs, true, durMs, baseInt, 28, curve))
                    bassCnt++
                    lastEventEndMs = tMs + durMs.toLong() + 35L
                    i = j
                    continue
                }
            }

            // 3. Snare / Clap (crisp mid-high snap, scaled by song gravity)
            if (mode != 2 && detailSens > 10 && pkS && fSnare[i] > mS * snareThresh &&
                (fSnare[i] / refSnare) > 0.22f && tMs >= lastEventEndMs + 95L
            ) {
                val power = (fSnare[i] / refSnare) * (0.4f + 0.65f * grav)
                val intensity = (power * 80f).toInt().coerceIn(28, 84)
                events.add(HeEvent(tMs, false, 0, intensity, 56))
                snareCnt++
                lastEventEndMs = tMs + 30L
                i += max(3, (90.0 / hopMs).toInt())
                continue
            }

            // 4. Delicate hi-hat / percussion sparkle (like RichTapBounce light taps)
            if (mode != 2 && detailSens > 40 && pkH && fHat[i] > mH * hatThresh &&
                (fHat[i] / refHat) > 0.25f && tMs >= lastEventEndMs + 90L
            ) {
                val power = (fHat[i] / refHat) * (0.35f + 0.55f * grav)
                val intensity = (power * 46f).toInt().coerceIn(18, 46)
                events.add(HeEvent(tMs, false, 0, intensity, 84))
                detailCnt++
                lastEventEndMs = tMs + 25L
                i += max(2, (80.0 / hopMs).toInt())
                continue
            }

            i++
        }

        // Pack into tight, non-overlapping HE 1.0 chunks (<= 10 events, <= 2200ms) & pre-compile DynamicEffects!
        val chunks = ArrayList<HeChunk>()
        var idx = 0
        while (idx < events.size) {
            val chunkStart = events[idx].timeMs
            val group = ArrayList<HeEvent>(10)
            while (idx < events.size && group.size < 10) {
                val ev = events[idx]
                if (ev.timeMs - chunkStart > 2200L && group.isNotEmpty()) break
                group.add(ev)
                idx++
            }
            val lastEv = group.last()
            val chunkEnd = lastEv.timeMs + if (lastEv.isContinuous) lastEv.durationMs.toLong() else 45L
            val json = buildHeJson(chunkStart, group)
            val compiled = RichTapBridge.compileEffect(json)
            chunks.add(HeChunk(chunkStart, chunkEnd, json, compiled, group.size))
        }

        return RichTapTrack(chunks, actualDurMs, kickCnt, snareCnt, bassCnt, detailCnt)
    }

    private fun buildHeJson(baseTimeMs: Long, group: List<HeEvent>): String {
        val sb = StringBuilder(512)
        sb.append("""{"Metadata":{"Version":1,"Created":"2026-01-01","Description":"MH"},"Pattern":[""")
        group.forEachIndexed { idx, ev ->
            if (idx > 0) sb.append(',')
            val rel = (ev.timeMs - baseTimeMs).coerceAtLeast(0L)
            if (ev.isContinuous && ev.curve.isNotEmpty()) {
                val dur = ev.durationMs.coerceAtLeast(100)
                sb.append("""{"Event":{"Type":"continuous","RelativeTime":$rel,"Duration":$dur,"Parameters":{"Intensity":${ev.intensity},"Frequency":${ev.frequency},"Curve":[""")
                ev.curve.forEachIndexed { ci, pt ->
                    if (ci > 0) sb.append(',')
                    val roundedInt = (pt.intensity * 100f).toInt() / 100f
                    sb.append("""{"Time":${pt.timeMs},"Intensity":$roundedInt,"Frequency":${pt.freqOffset}}""")
                }
                sb.append("]}}}")
            } else {
                sb.append("""{"Event":{"Type":"transient","RelativeTime":$rel,"Parameters":{"Intensity":${ev.intensity},"Frequency":${ev.frequency}}}}""")
            }
        }
        sb.append("]}")
        return sb.toString()
    }
}
