package com.myplayer.cinema.media

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import java.io.File
import java.nio.ByteOrder

/**
 * Turns one audio track of a video into an AAC `.m4a` the WebView can play.
 *
 * Remuxing only works for codecs MediaMuxer can store (AAC, and Opus/Vorbis on
 * Android 10+). Most multi-language movies carry AC-3, E-AC-3, DTS, FLAC or
 * MP3 instead, so those tracks are decoded with the device's own decoder and
 * re-encoded to AAC. Without this the picker listed them as "unsupported" and
 * the user could not change the audio at all.
 */
object AudioTranscoder {
    class TranscodeException(message: String) : Exception(message)

    // Zero-wait polling plus a 2 ms nap when nothing moved is much faster than
    // blocking 10 ms in each of the four stages of the loop.
    private const val TIMEOUT_US = 0L
    private const val MAX_IDLE_MS = 15_000L
    private const val MAX_RUNTIME_MS = 15 * 60 * 1000L

    /** The stretch of the video's timeline an output file covers, in seconds. */
    data class Span(val startSec: Double, val endSec: Double)

    /** True when this device ships a decoder for [mime]. */
    fun hasDecoder(mime: String): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
            !info.isEncoder && info.supportedTypes.any { it.equals(mime, ignoreCase = true) }
        }
    }.getOrDefault(false)

    /**
     * Decode [trackIndex] of [path] and write AAC-in-MP4 to [output].
     *
     * With [startSec]/[endSec] only that window is converted (a quick preview
     * so playback can begin at once). A window is [rebase]d so its file starts
     * at zero; the returned [Span] says where it sits on the video's timeline.
     */
    fun toAac(
        path: String,
        trackIndex: Int,
        output: File,
        startSec: Double = 0.0,
        endSec: Double = Double.POSITIVE_INFINITY,
        rebase: Boolean = false,
        isCancelled: () -> Boolean = { false }
    ): Span {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var muxerTrack = -1

        try {
            extractor.setDataSource(path)
            if (trackIndex < 0 || trackIndex >= extractor.trackCount) {
                throw TranscodeException("no such audio track")
            }
            extractor.selectTrack(trackIndex)
            if (startSec > 0.0) {
                extractor.seekTo((startSec * 1_000_000).toLong(), MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val endUs = if (endSec.isFinite()) (endSec * 1_000_000).toLong() else Long.MAX_VALUE
            val inFormat = extractor.getTrackFormat(trackIndex)
            val mime = inFormat.getString(MediaFormat.KEY_MIME)
                ?: throw TranscodeException("Unknown audio format")

            decoder = try {
                MediaCodec.createDecoderByType(mime)
            } catch (_: Exception) {
                throw TranscodeException("This audio format can't be decoded on this device")
            }
            decoder.configure(inFormat, null, null, 0)
            decoder.start()

            // Output layout is learned from the decoder, not from the container.
            var sourceChannels = 0
            var outChannels = 0
            var sampleRate = 0
            var floatPcm = false

            var extractorDone = false
            var decoderDone = false
            var encoderEosQueued = false
            var encoderDone = false

            var pending: ShortArray? = null
            var pendingPos = 0
            var firstPtsUs = -1L
            var framesFed = 0L

            val decoderInfo = MediaCodec.BufferInfo()
            val encoderInfo = MediaCodec.BufferInfo()
            val started = System.currentTimeMillis()
            var lastProgress = started

            fun readLayout(format: MediaFormat) {
                sourceChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                outChannels = if (sourceChannels == 1) 1 else 2
                floatPcm = Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                    format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            }

            fun ensureEncoder() {
                if (encoder != null) return
                val format = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC, sampleRate, outChannels
                ).apply {
                    setInteger(
                        MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, if (outChannels == 1) 96_000 else 160_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
                }
                val created = try {
                    MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                } catch (_: Exception) {
                    throw TranscodeException("This device cannot encode AAC audio")
                }
                encoder = created
                try {
                    created.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    created.start()
                } catch (_: Exception) {
                    throw TranscodeException("This audio track cannot be converted on this device")
                }
            }

            while (!encoderDone) {
                if (isCancelled()) throw TranscodeException("cancelled")
                if (System.currentTimeMillis() - started > MAX_RUNTIME_MS) {
                    throw TranscodeException("This audio track took too long to prepare")
                }
                var progressed = false

                // 1. compressed samples -> decoder
                if (!extractorDone) {
                    val index = decoder.dequeueInputBuffer(TIMEOUT_US)
                    if (index >= 0) {
                        val buffer = decoder.getInputBuffer(index)!!
                        val size = extractor.readSampleData(buffer, 0)
                        if (size < 0 || extractor.sampleTime > endUs) {
                            decoder.queueInputBuffer(
                                index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            extractorDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime.coerceAtLeast(0L), 0)
                            extractor.advance()
                        }
                        progressed = true
                    }
                }

                // 2. decoded PCM, only while the previous block is fully consumed
                if (pending == null && !decoderDone) {
                    val index = decoder.dequeueOutputBuffer(decoderInfo, TIMEOUT_US)
                    when {
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            readLayout(decoder.outputFormat)
                            progressed = true
                        }
                        index >= 0 -> {
                            val buffer = decoder.getOutputBuffer(index)
                            if (decoderInfo.size > 0 && buffer != null) {
                                if (outChannels == 0) readLayout(decoder.outputFormat)
                                ensureEncoder()
                                if (firstPtsUs < 0) firstPtsUs = decoderInfo.presentationTimeUs.coerceAtLeast(0L)
                                buffer.position(decoderInfo.offset)
                                buffer.limit(decoderInfo.offset + decoderInfo.size)
                                buffer.order(ByteOrder.nativeOrder())
                                pending = toPcm16(buffer, sourceChannels, outChannels, floatPcm)
                                pendingPos = 0
                            }
                            decoder.releaseOutputBuffer(index, false)
                            if (decoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                decoderDone = true
                            }
                            progressed = true
                        }
                    }
                }

                // 3. PCM -> encoder
                val activeEncoder = encoder
                if (activeEncoder != null && !encoderEosQueued) {
                    val block = pending
                    if (block != null) {
                        val index = activeEncoder.dequeueInputBuffer(TIMEOUT_US)
                        if (index >= 0) {
                            val buffer = activeEncoder.getInputBuffer(index)!!
                            buffer.clear()
                            buffer.order(ByteOrder.LITTLE_ENDIAN)
                            var count = minOf(buffer.capacity() / 2, block.size - pendingPos)
                            count -= count % outChannels
                            if (count > 0) {
                                buffer.asShortBuffer().put(block, pendingPos, count)
                            }
                            val ptsUs = ptsBase(rebase, firstPtsUs) + framesFed * 1_000_000L / sampleRate
                            activeEncoder.queueInputBuffer(index, 0, count * 2, ptsUs, 0)
                            framesFed += count / outChannels
                            pendingPos += count
                            if (pendingPos >= block.size || count == 0) pending = null
                            progressed = true
                        }
                    } else if (decoderDone) {
                        val index = activeEncoder.dequeueInputBuffer(TIMEOUT_US)
                        if (index >= 0) {
                            val ptsUs = ptsBase(rebase, firstPtsUs) + framesFed * 1_000_000L / sampleRate
                            activeEncoder.queueInputBuffer(
                                index, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                            )
                            encoderEosQueued = true
                            progressed = true
                        }
                    }
                }

                // 4. AAC -> muxer
                if (activeEncoder != null) {
                    val index = activeEncoder.dequeueOutputBuffer(encoderInfo, TIMEOUT_US)
                    when {
                        index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            if (muxerStarted) throw TranscodeException("audio format changed mid-stream")
                            val created = MediaMuxer(
                                output.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
                            )
                            muxer = created
                            muxerTrack = created.addTrack(activeEncoder.outputFormat)
                            created.start()
                            muxerStarted = true
                            progressed = true
                        }
                        index >= 0 -> {
                            val buffer = activeEncoder.getOutputBuffer(index)
                            if (encoderInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) {
                                encoderInfo.size = 0
                            }
                            if (encoderInfo.size > 0 && buffer != null && muxerStarted) {
                                buffer.position(encoderInfo.offset)
                                buffer.limit(encoderInfo.offset + encoderInfo.size)
                                muxer!!.writeSampleData(muxerTrack, buffer, encoderInfo)
                            }
                            activeEncoder.releaseOutputBuffer(index, false)
                            if (encoderInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                                encoderDone = true
                            }
                            progressed = true
                        }
                    }
                }

                if (progressed) {
                    lastProgress = System.currentTimeMillis()
                } else {
                    if (System.currentTimeMillis() - lastProgress > MAX_IDLE_MS) {
                        throw TranscodeException("This audio track could not be converted")
                    }
                    Thread.sleep(2)
                }
            }

            if (!muxerStarted) throw TranscodeException("This audio track produced no sound")
            muxer!!.stop()
            muxerStarted = false
            val begin = firstPtsUs.coerceAtLeast(0L) / 1_000_000.0
            return Span(begin, begin + framesFed.toDouble() / sampleRate.coerceAtLeast(1))
        } catch (error: TranscodeException) {
            throw error
        } catch (error: Exception) {
            throw TranscodeException("This audio track could not be converted")
        } finally {
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun ptsBase(rebase: Boolean, firstPtsUs: Long): Long =
        if (rebase) 0L else firstPtsUs.coerceAtLeast(0L)

    /**
     * Interleaved 16-bit PCM in [outChannels] channels. Surround is folded down
     * to stereo (centre and rear channels at -3 dB) because most phone AAC
     * encoders only accept one or two channels.
     */
    internal fun toPcm16(
        buffer: java.nio.ByteBuffer,
        sourceChannels: Int,
        outChannels: Int,
        floatPcm: Boolean
    ): ShortArray {
        val ch = sourceChannels.coerceAtLeast(1)
        val frames: Int
        val read: (Int) -> Float
        if (floatPcm) {
            val view = buffer.asFloatBuffer()
            frames = view.remaining() / ch
            val base = view.position()
            read = { i -> view.get(base + i) }
        } else {
            val view = buffer.asShortBuffer()
            frames = view.remaining() / ch
            val base = view.position()
            read = { i -> view.get(base + i) / 32768f }
        }

        val out = ShortArray(frames * outChannels)
        for (f in 0 until frames) {
            val at = f * ch
            if (outChannels == 1) {
                out[f] = toShort(read(at))
                continue
            }
            var left: Float
            var right: Float
            if (ch == 1) {
                left = read(at)
                right = left
            } else if (ch >= 6) {
                // FL FR FC LFE BL BR [SL SR]
                val centre = read(at + 2) * 0.707f
                var rearL = read(at + 4)
                var rearR = read(at + 5)
                if (ch >= 8) {
                    rearL += read(at + 6)
                    rearR += read(at + 7)
                }
                left = (read(at) + centre + rearL * 0.707f) * 0.6f
                right = (read(at + 1) + centre + rearR * 0.707f) * 0.6f
            } else {
                left = read(at)
                right = read(at + 1)
            }
            out[f * 2] = toShort(left)
            out[f * 2 + 1] = toShort(right)
        }
        return out
    }

    private fun toShort(value: Float): Short {
        val scaled = (value * 32767f).toInt()
        return scaled.coerceIn(-32768, 32767).toShort()
    }
}
