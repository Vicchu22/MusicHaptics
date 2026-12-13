package com.vchu.musichaptics

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.nio.ByteOrder

object Generator {
    /** Decode the first [maxSeconds] seconds (0 = whole song) of an audio file to mono 16-bit PCM. */
    fun decodeMono16(file: File, maxSeconds: Int): Pair<ShortArray, Int> {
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
        val out = ArrayList<ShortArray>(); var total = 0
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
                val mono = ShortArray(frames)
                for (f in 0 until frames) { var s = 0; for (c in 0 until ch) s += sb.get(f * ch + c).toInt(); mono[f] = (s / ch).toShort() }
                out.add(mono); total += frames
                codec.releaseOutputBuffer(ob, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                if (maxSeconds > 0 && total >= maxSeconds * sr) outputDone = true
            } else if (ob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val nf = codec.outputFormat; sr = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            }
        }
        codec.stop(); codec.release(); ex.release()
        val limit = if (maxSeconds > 0) minOf(total, maxSeconds * sr) else total
        val all = ShortArray(limit); var pos = 0
        for (b in out) { val n = minOf(b.size, limit - pos); if (n <= 0) break; System.arraycopy(b, 0, all, pos, n); pos += n }
        return Pair(all, sr)
    }
}
