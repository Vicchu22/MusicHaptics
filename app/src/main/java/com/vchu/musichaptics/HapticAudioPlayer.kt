package com.vchu.musichaptics

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.max

/**
 * Streams any song at 48 kHz through a 3-channel AudioTrack:
 *   Ch 0 = Left audio, Ch 1 = Right audio, Ch 2 = hardware haptic-A (0x20000000).
 * Keeps audio and vibration locked to the exact same hardware sample clock (0 ms drift).
 */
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
                val hapticMask = try {
                    AudioFormat::class.java.getField("CHANNEL_OUT_HAPTIC_A").getInt(null)
                } catch (_: Throwable) {
                    (1 shl 31)
                }
                val outMask = AudioFormat.CHANNEL_OUT_STEREO or hapticMask
                val minBuf = AudioTrack.getMinBufferSize(targetRate, outMask, AudioFormat.ENCODING_PCM_16BIT)
                if (minBuf <= 0) throw IllegalStateException("haptic-A AudioTrack unsupported (minBuf=$minBuf)")

                track = AudioTrack.Builder()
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
                    .setBufferSizeInBytes(max(minBuf * 2, 12288))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()

                track.play()
                onInfo("Streaming 48kHz 3-ch (L+R+haptic-A) | src=${srcRate}Hz ${channels}ch")

                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false

                // Linear resampler state (srcRate -> 48000 Hz)
                val step = srcRate.toDouble() / targetRate.toDouble()
                var frac = 0.0
                var prevL = 0f; var prevR = 0f; var prevH = 0f
                var outBufArr = ShortArray(8192 * 3)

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
                            if (outBufArr.size < maxOutFrames * 3) outBufArr = ShortArray(maxOutFrames * 3)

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
                                    outBufArr[outPos++] = dsp.processSample(mono, h)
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
        try { playThread?.join(350) } catch (_: Throwable) {}
        playThread = null
    }
}
