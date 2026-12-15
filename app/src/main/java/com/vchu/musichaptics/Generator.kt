package com.vchu.musichaptics

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder

object Generator {
    /** Decode the first [maxSeconds] seconds (0 = whole song) of an audio file to mono 16-bit PCM. */
    class Decoded(val mono: ShortArray, val left: ShortArray, val sr: Int)

    fun decodeMono16(file: File, maxSeconds: Int): Pair<ShortArray, Int> { val d = decode(file, maxSeconds); return Pair(d.mono, d.sr) }

    fun decode(file: File, maxSeconds: Int): Decoded {
        val ex = MediaExtractor(); ex.setDataSource(file.absolutePath)
        var track = -1; var fmt: MediaFormat? = null
        for (i in 0 until ex.trackCount) {
            val f = ex.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; fmt = f; break }
        }
        require(track >= 0 && fmt != null) { "no audio track" }
        ex.selectTrack(track)
        val codec = MediaCodec.createDecoderByType(fmt!!.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0); codec.start()
        var sr = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE); var ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        val out = ArrayList<ShortArray>(); val outL = ArrayList<ShortArray>(); var total = 0
        val info = MediaCodec.BufferInfo(); var inputDone = false; var outputDone = false
        while (!outputDone) {
            if (!inputDone) {
                val ib = codec.dequeueInputBuffer(10_000)
                if (ib >= 0) {
                    val n = ex.readSampleData(codec.getInputBuffer(ib)!!, 0)
                    if (n < 0) { codec.queueInputBuffer(ib, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                    else { codec.queueInputBuffer(ib, 0, n, ex.sampleTime, 0); ex.advance() }
                }
            }
            val ob = codec.dequeueOutputBuffer(info, 10_000)
            if (ob >= 0) {
                val buf = codec.getOutputBuffer(ob)!!
                buf.order(ByteOrder.LITTLE_ENDIAN)
                val sb = buf.asShortBuffer(); val frames = sb.remaining() / ch
                val mono = ShortArray(frames); val left = ShortArray(frames)
                for (f in 0 until frames) { var s = 0; for (c in 0 until ch) s += sb.get(f * ch + c).toInt(); mono[f] = (s / ch).toShort(); left[f] = sb.get(f * ch).toShort() }
                out.add(mono); outL.add(left); total += frames
                codec.releaseOutputBuffer(ob, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                if (maxSeconds > 0 && total >= maxSeconds * sr) outputDone = true
            } else if (ob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val nf = codec.outputFormat; sr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
        }
        codec.stop(); codec.release(); ex.release()
        val limit = if (maxSeconds > 0) minOf(total, maxSeconds * sr) else total
        val all = ShortArray(limit); val allL = ShortArray(limit); var pos = 0
        for (i in out.indices) { val n = minOf(out[i].size, limit - pos); if (n <= 0) break
            System.arraycopy(out[i], 0, all, pos, n); System.arraycopy(outL[i], 0, allL, pos, n); pos += n }
        return Decoded(all, allL, sr)
    }

    /** Windowed-sinc low-pass + resample to [target] Hz (same job as ffmpeg's -ar 8000). */
    fun resample(x: ShortArray, sr: Int, target: Int): ShortArray {
        if (sr == target) return x
        val ratio = sr.toDouble() / target
        val fc = 0.5 * 0.9 / ratio                   // low-pass at 90% of the new Nyquist, in cycles per input sample
        val half = Math.ceil(8 * ratio).toInt()       // kernel half width in input samples
        val n = (x.size / ratio).toInt()
        val out = ShortArray(n)
        val xf = FloatArray(x.size) { x[it].toFloat() }
        val kern = DoubleArray(2 * half + 2)
        for (i in 0 until n) {
            val p = i * ratio; val i0 = Math.floor(p).toInt(); val frac = p - i0
            var acc = 0.0; var wsum = 0.0
            for (k in -half..half + 1) {
                val idx = i0 + k; val u = k - frac
                val w = 0.5 * (1 + Math.cos(Math.PI * u / (half + 1)))
                val s = if (Math.abs(u) < 1e-9) 2 * fc else Math.sin(2 * Math.PI * fc * u) / (Math.PI * u)
                val h = s * w
                wsum += h
                if (idx >= 0 && idx < xf.size) acc += h * xf[idx]
            }
            val v = Math.round(acc / wsum).toInt().coerceIn(-32768, 32767)
            out[i] = v.toShort()
        }
        return out
    }
}
