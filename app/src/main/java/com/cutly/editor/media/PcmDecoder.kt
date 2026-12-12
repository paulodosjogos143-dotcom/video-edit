package com.cutly.editor.media

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlin.math.min

/**
 * Decodes the audio track of a media item to mono 16-bit PCM for offline
 * analysis (beat detection, silence segmentation, waveforms). Frames beyond
 * [maxSeconds] are ignored to bound memory on low-end devices.
 */
object PcmDecoder {

    data class Pcm(val samples: FloatArray, val sampleRate: Int) {
        val durationMs: Long get() = samples.size * 1000L / sampleRate

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Pcm) return false
            return sampleRate == other.sampleRate && samples.contentEquals(other.samples)
        }

        override fun hashCode(): Int = 31 * samples.contentHashCode() + sampleRate
    }

    private const val MAX_SECONDS = 600

    fun decode(
        context: Context,
        uri: Uri,
        targetSampleRate: Int = 22050,
        maxSeconds: Int = MAX_SECONDS,
    ): Pcm? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        return try {
            extractor.setDataSource(context, uri, null)
            val trackIndex = (0 until extractor.trackCount).firstOrNull { i ->
                extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: return null
            extractor.selectTrack(trackIndex)
            val format = extractor.getTrackFormat(trackIndex)
            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            val sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val sourceChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val maxSamples = maxSeconds * sourceRate
            val out = ArrayList<Float>(sourceRate * 8)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            val timeoutUs = 10_000L

            while (!outputDone) {
                if (!inputDone) {
                    val inIndex = codec.dequeueInputBuffer(timeoutUs)
                    if (inIndex >= 0) {
                        val buffer = codec.getInputBuffer(inIndex)
                        if (buffer != null) {
                            val sampleSize = extractor.readSampleData(buffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(inIndex, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val outIndex = codec.dequeueOutputBuffer(info, timeoutUs)
                if (outIndex >= 0) {
                    val buffer = codec.getOutputBuffer(outIndex)
                    if (buffer != null && info.size > 0) {
                        buffer.position(info.offset)
                        buffer.limit(info.offset + info.size)
                        val channels = sourceChannels.coerceAtLeast(1)
                        val frameBytes = 2 * channels
                        val frames = info.size / frameBytes
                        for (f in 0 until frames) {
                            if (out.size >= maxSamples) break
                            var acc = 0
                            for (c in 0 until channels) {
                                val idx = f * frameBytes + c * 2
                                if (idx + 1 >= buffer.limit()) break
                                val lo = buffer.get(idx).toInt() and 0xFF
                                val hi = buffer.get(idx + 1).toInt()
                                acc += ((hi shl 8) or lo).toShort().toInt()
                            }
                            out.add(acc / (channels * 32768f))
                        }
                    }
                    codec.releaseOutputBuffer(outIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    if (out.size >= maxSamples) outputDone = true
                } else if (outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // Continue.
                }
            }

            val mono = if (sourceRate == targetSampleRate) {
                out.toFloatArray()
            } else {
                resample(out.toFloatArray(), sourceRate, targetSampleRate)
            }
            Pcm(mono, targetSampleRate)
        } catch (_: Exception) {
            null
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    /** Simple linear resampler (adequate for onset/silence analysis). */
    fun resample(input: FloatArray, fromRate: Int, toRate: Int): FloatArray {
        if (fromRate == toRate || input.isEmpty()) return input
        val ratio = fromRate.toDouble() / toRate
        val outLength = min(input.size, (input.size / ratio).toInt())
        val output = FloatArray(outLength)
        for (i in 0 until outLength) {
            val srcPos = i * ratio
            val srcIndex = srcPos.toInt()
            val frac = (srcPos - srcIndex).toFloat()
            val a = input[min(srcIndex, input.size - 1)]
            val b = input[min(srcIndex + 1, input.size - 1)]
            output[i] = a + (b - a) * frac
        }
        return output
    }

    /** Reads duration of any media item in ms (video/audio/image). */
    fun readDurationMs(context: Context, uri: Uri): Long {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
            duration?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    data class VideoMeta(val width: Int, val height: Int, val rotation: Int, val durationMs: Long)

    fun readVideoMeta(context: Context, uri: Uri): VideoMeta? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            val w = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val h = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            val rot = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            if (w == null || h == null) null else VideoMeta(w, h, rot, dur)
        } catch (_: Exception) {
            null
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }
}
