package com.cutly.editor.ai

import android.content.Context
import android.net.Uri
import com.cutly.core.ai.CaptionPlanner
import com.cutly.core.audio.SilenceSegmenter
import com.cutly.editor.media.AudioRemuxer
import com.cutly.editor.media.PcmDecoder
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Caption generation for a video clip.
 *
 * - Offline: detects speech blocks from silence (usable immediately to time
 *   subtitles; text is entered manually when no transcription server exists).
 * - Online: uses [TranscriptionClient] for real speech-to-text.
 */
object CaptionEngine {

    /** Offline speech-block detection. */
    suspend fun detectSpeechBlocks(
        context: Context,
        uri: Uri,
        durationMs: Long,
    ): List<CaptionPlanner.Block> = withContext(Dispatchers.IO) {
        val tmp = File.createTempFile("cutly_cap_", ".pcm", context.cacheDir)
        try {
            if (!AudioRemuxer.extractAudio(context, uri, tmp)) {
                // Fall back to decoding straight from the container.
            }
            val pcm = PcmDecoder.decode(context, uri, targetSampleRate = 16_000)
                ?: return@withContext emptyList()
            val segments = SilenceSegmenter.segment(
                pcm.samples,
                pcm.sampleRate,
                SilenceSegmenter.Params(
                    speechThresholdDb = -38f,
                    minSpeechMs = 350,
                    maxSegmentMs = 6_000,
                    minSilenceMs = 350,
                ),
            )
            CaptionPlanner.planFromSegments(
                segments.map { CaptionPlanner.SilenceSegmenterLike(it.startMs, it.endMs) },
            ).map { block ->
                block.copy(text = if (block.text.isBlank()) "…" else block.text)
            }
        } finally {
            tmp.delete()
        }
    }

    /** Online transcription (audio remuxed to m4a first). */
    suspend fun transcribeOnline(
        context: Context,
        uri: Uri,
        config: TranscriptionClient.Config,
    ): List<CaptionPlanner.Block> = withContext(Dispatchers.IO) {
        val audio = File.createTempFile("cutly_tx_", ".m4a", context.cacheDir)
        try {
            val ok = AudioRemuxer.extractAudio(context, uri, audio)
            if (!ok || audio.length() == 0L) {
                throw IllegalArgumentException("Não foi possível extrair o áudio do clipe")
            }
            TranscriptionClient.transcribe(config, audio)
        } finally {
            audio.delete()
        }
    }
}
