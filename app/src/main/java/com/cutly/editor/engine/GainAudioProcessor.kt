package com.cutly.editor.engine

import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessor.AudioFormat
import androidx.media3.common.audio.AudioProcessor.UnhandledAudioFormatException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import com.cutly.core.audio.GainEnvelope

/**
 * Applies a constant gain plus fade in/out to 16-bit or float PCM — used for
 * per-clip volume, click-free hard cuts and automatic transition audio
 * crossfades.
 */
class GainAudioProcessor(
    durationMs: Long,
    fadeInMs: Long,
    fadeOutMs: Long,
    private val baseGain: Float,
) : AudioProcessor {

    private var inputFormat: AudioFormat = AudioFormat.NOT_SET
    private var outputFormat: AudioFormat = AudioFormat.NOT_SET
    private var active = false
    private var pendingOutput: ByteBuffer = AudioProcessor.EMPTY_BUFFER
    private var ended = false
    private var envelope: GainEnvelope? = null

    private val durationMs = durationMs.coerceAtLeast(1L)
    private val fadeInMs = fadeInMs.coerceAtLeast(0L)
    private val fadeOutMs = fadeOutMs.coerceAtLeast(0L)

    override fun configure(inputAudioFormat: AudioFormat): AudioFormat {
        if (inputAudioFormat.encoding != android.media.AudioFormat.ENCODING_PCM_16BIT &&
            inputAudioFormat.encoding != android.media.AudioFormat.ENCODING_PCM_FLOAT
        ) {
            throw UnhandledAudioFormatException(inputAudioFormat)
        }
        inputFormat = inputAudioFormat
        outputFormat = inputAudioFormat
        active = true
        ended = false
        envelope = GainEnvelope.create(
            sampleRate = inputAudioFormat.sampleRate,
            durationMs = durationMs,
            fadeInMs = fadeInMs,
            fadeOutMs = fadeOutMs,
            baseGain = baseGain,
        )
        return outputFormat
    }

    override fun isActive(): Boolean = active

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!active) return
        val bytesPerFrame = inputFormat.bytesPerFrame
        if (bytesPerFrame <= 0 || inputBuffer.remaining() < bytesPerFrame) {
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val frameCount = inputBuffer.remaining() / bytesPerFrame
        val out = ByteBuffer.allocateDirect(frameCount * bytesPerFrame).order(ByteOrder.nativeOrder())
        val env = envelope ?: GainEnvelope.create(
            inputAudioFormatSampleRate(), durationMs, fadeInMs, fadeOutMs, baseGain
        ).also { envelope = it }

        if (inputFormat.encoding == android.media.AudioFormat.ENCODING_PCM_16BIT) {
            val byteOrder = inputBuffer.order()
            for (f in 0 until frameCount) {
                val gain = env.gainAtSample()
                for (c in 0 until inputFormat.channelCount) {
                    val idx = f * bytesPerFrame + c * 2
                    val lo = inputBuffer.get(idx).toInt() and 0xFF
                    val hi = inputBuffer.get(idx + 1).toInt()
                    var sample = ((hi shl 8) or lo).toShort().toInt()
                    sample = (sample * gain).toInt().coerceIn(-32768, 32767)
                    out.put(idx, (sample and 0xFF).toByte())
                    out.put(idx + 1, ((sample shr 8) and 0xFF).toByte())
                }
            }
            inputBuffer.order(byteOrder)
        } else {
            // PCM float
            val floatOffset = 0
            for (f in 0 until frameCount) {
                val gain = env.gainAtSample()
                for (c in 0 until inputFormat.channelCount) {
                    val idx = f * bytesPerFrame + c * 4
                    val value = inputBuffer.getFloat(idx + floatOffset)
                    out.putFloat(idx, (value * gain).coerceIn(-1f, 1f))
                }
            }
        }
        inputBuffer.position(inputBuffer.limit())
        out.flip()
        pendingOutput = out
    }

    private fun inputAudioFormatSampleRate(): Int =
        if (inputFormat.sampleRate > 0) inputFormat.sampleRate else 44100

    override fun queueEndOfStream() {
        ended = true
    }

    override fun getOutput(): ByteBuffer {
        val out = pendingOutput
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        return out
    }

    override fun isEnded(): Boolean = ended && pendingOutput === AudioProcessor.EMPTY_BUFFER

    override fun flush() {
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        ended = false
        envelope?.reset()
    }

    override fun reset() {
        pendingOutput = AudioProcessor.EMPTY_BUFFER
        ended = false
        active = false
        envelope = null
        inputFormat = AudioFormat.NOT_SET
        outputFormat = AudioFormat.NOT_SET
    }
}
