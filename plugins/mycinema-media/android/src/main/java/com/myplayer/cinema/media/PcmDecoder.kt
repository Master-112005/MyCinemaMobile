package com.myplayer.cinema.media

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.os.Build
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Decodes one audio track of a local video file to 16 kHz mono float PCM, the
 * input every speech model wants. It reads the file directly rather than
 * listening to what is playing, so timing is exact and nothing needs capture
 * permissions.
 */
object PcmDecoder {
    data class Probe(val trackIndex: Int, val durationSec: Double)

    fun probe(path: String, hint: Int?): Probe {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(path)
            val index = pickTrack(extractor, hint)
                ?: throw CaptionException("This video has no audio track to caption")
            val format = extractor.getTrackFormat(index)
            val micros = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
            return Probe(index, micros / 1_000_000.0)
        } catch (error: CaptionException) {
            throw error
        } catch (error: Exception) {
            throw CaptionException("Could not read the audio in this video")
        } finally {
            runCatching { extractor.release() }
        }
    }

    private fun pickTrack(extractor: MediaExtractor, hint: Int?): Int? {
        fun isAudio(i: Int) = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
        if (hint != null && hint in 0 until extractor.trackCount && isAudio(hint)) return hint
        for (i in 0 until extractor.trackCount) if (isAudio(i)) return i
        return null
    }

    /**
     * Decodes [startSec]..[endSec] and hands 16 kHz mono blocks to [sink] along
     * with the absolute time of their first sample. [sink] returns false to stop.
     * Returns the time reached.
     */
    fun decode(
        path: String,
        trackIndex: Int,
        startSec: Double,
        endSec: Double,
        isCancelled: () -> Boolean,
        sink: (samples: FloatArray, startSec: Double) -> Boolean
    ): Double {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        var reached = startSec
        try {
            extractor.setDataSource(path)
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: throw CaptionException("Unknown audio format")
            if (startSec > 0.0) extractor.seekTo((startSec * 1_000_000).toLong(), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            codec = try {
                MediaCodec.createDecoderByType(mime)
            } catch (_: Exception) {
                throw CaptionException("This audio format can't be decoded on this device")
            }
            codec.configure(format, null, null, 0)
            codec.start()

            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var floatPcm = false
            var resampler = Resampler(rate)

            val endUs = if (endSec.isFinite()) (endSec * 1_000_000).toLong() else Long.MAX_VALUE
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var cursor = Double.NaN // absolute time of the next 16 kHz sample

            while (!outputDone) {
                if (isCancelled()) break

                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(10_000)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)!!
                        val size = extractor.readSampleData(buffer, 0)
                        val time = extractor.sampleTime
                        if (size < 0 || time > endUs) {
                            codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(inIndex, 0, size, time, 0)
                            extractor.advance()
                        }
                    }
                }

                val outIndex = codec.dequeueOutputBuffer(info, 10_000)
                when {
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val out = codec.outputFormat
                        channels = out.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        val newRate = out.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        if (newRate != rate) {
                            rate = newRate
                            resampler = Resampler(rate)
                        }
                        floatPcm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                            out.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            out.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    outIndex >= 0 -> {
                        val buffer = codec.getOutputBuffer(outIndex)
                        if (info.size > 0 && buffer != null) {
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            var block = resampler.process(toMono(buffer, channels, floatPcm))
                            if (cursor.isNaN()) cursor = info.presentationTimeUs / 1_000_000.0

                            // The seek lands on a sync point before startSec;
                            // drop the lead-in.
                            if (cursor < startSec) {
                                val skip = ((startSec - cursor) * CaptionAudio.RATE).toInt().coerceIn(0, block.size)
                                block = block.copyOfRange(skip, block.size)
                                cursor += skip.toDouble() / CaptionAudio.RATE
                            }
                            if (block.isNotEmpty()) {
                                val keepGoing = sink(block, cursor)
                                cursor += block.size.toDouble() / CaptionAudio.RATE
                                reached = cursor
                                if (!keepGoing || cursor >= endSec) outputDone = true
                            }
                        }
                        codec.releaseOutputBuffer(outIndex, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
        return reached
    }

    private fun toMono(buffer: ByteBuffer, channels: Int, floatPcm: Boolean): FloatArray {
        buffer.order(ByteOrder.nativeOrder())
        val ch = channels.coerceAtLeast(1)
        if (floatPcm) {
            val view = buffer.asFloatBuffer()
            val frames = view.remaining() / ch
            val out = FloatArray(frames)
            for (i in 0 until frames) {
                var sum = 0f
                for (c in 0 until ch) sum += view.get()
                out[i] = sum / ch
            }
            return out
        }
        val view = buffer.asShortBuffer()
        val frames = view.remaining() / ch
        val out = FloatArray(frames)
        for (i in 0 until frames) {
            var sum = 0
            for (c in 0 until ch) sum += view.get()
            out[i] = sum / (32768f * ch)
        }
        return out
    }
}
