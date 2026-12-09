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
 * Streams any audio URI (including 3-channel Opus ringtones like MiHouse.ogg) as clean stereo PCM
 * via AudioTrack, providing sample-accurate playback position for synced haptics.
 */
class PcmStreamPlayer(
    private val context: Context,
    private val uri: Uri,
    val durationMs: Long,
    private val onPositionMs: (Long) -> Unit,
    private val onCompleted: () -> Unit,
    private val onError: (String) -> Unit
) {
    @Volatile var isPlaying = false
        private set
    @Volatile private var stopRequested = false
    @Volatile var currentPositionMs: Long = 0L
        private set

    private var playThread: Thread? = null

    fun start(fromMs: Long) {
        stop()
        stopRequested = false
        isPlaying = true
        currentPositionMs = fromMs.coerceAtLeast(0L)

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
                        trackIdx = i
                        format = f
                        break
                    }
                }
                if (trackIdx < 0 || format == null) {
                    throw IllegalStateException("No audio track found")
                }
                extractor.selectTrack(trackIdx)
                if (fromMs > 0L) {
                    extractor.seekTo(fromMs * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                }

                val mime = format.getString(MediaFormat.KEY_MIME)!!
                val sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                val channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

                codec = MediaCodec.createDecoderByType(mime).apply {
                    configure(format, null, null, 0)
                    start()
                }

                val minBuf = AudioTrack.getMinBufferSize(
                    sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
                )
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setBufferSizeInBytes(max(minBuf * 2, 8192))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
                track.play()

                val info = MediaCodec.BufferInfo()
                var inputDone = false
                var outputDone = false
                var stereoOut = ShortArray(4096)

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
                            val frames = totalShorts / channels
                            val needed = frames * 2
                            if (stereoOut.size < needed) stereoOut = ShortArray(needed)

                            var si = 0
                            var di = 0
                            while (si + channels - 1 < totalShorts) {
                                val left = shorts.get(si)
                                val right = if (channels >= 2) shorts.get(si + 1) else left
                                stereoOut[di++] = left
                                stereoOut[di++] = right
                                si += channels
                            }

                            track.write(stereoOut, 0, di)
                            val headFrames = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
                            val posMs = fromMs + (headFrames * 1000L) / sampleRate
                            currentPositionMs = posMs
                            onPositionMs(posMs)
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
