package com.cutly.editor.ai

import com.cutly.core.ai.CaptionPlanner
import com.cutly.core.json.Json
import com.cutly.core.json.JsonValue
import com.cutly.core.json.optArray
import com.cutly.core.json.optStr
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * OpenAI-compatible `/audio/transcriptions` client (works with OpenAI and
 * local servers such as faster-whisper/llama.cpp that expose the same API).
 */
object TranscriptionClient {

    data class Config(val url: String, val key: String, val model: String, val language: String?)

    /**
     * Uploads [audioFile] and returns timed caption blocks.
     * @throws IllegalArgumentException for configuration/network/HTTP problems
     */
    suspend fun transcribe(config: Config, audioFile: File): List<CaptionPlanner.Block> =
        withContext(Dispatchers.IO) {
            require(config.url.isNotBlank()) { "Configure a URL de transcrição nos ajustes" }
            require(audioFile.exists()) { "Arquivo de áudio indisponível" }

            val endpoint = config.url.trim()
            val boundary = "----Cutly${System.currentTimeMillis()}"
            val conn = URL(endpoint).openConnection() as HttpURLConnection
            try {
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.connectTimeout = 30_000
                conn.readTimeout = 180_000
                conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                if (config.key.isNotBlank()) {
                    conn.setRequestProperty("Authorization", "Bearer ${config.key.trim()}")
                }

                conn.outputStream.use { out ->
                    fun field(name: String, value: String) {
                        out.write("--$boundary\r\n".toByteArray())
                        out.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray())
                        out.write(value.toByteArray())
                        out.write("\r\n".toByteArray())
                    }
                    field("model", config.model.ifBlank { "whisper-1" })
                    field("response_format", "verbose_json")
                    if (!config.language.isNullOrBlank()) field("language", config.language)

                    out.write("--$boundary\r\n".toByteArray())
                    out.write(
                        ("Content-Disposition: form-data; name=\"file\"; filename=\"" +
                            audioFile.name + "\"\r\n" +
                            "Content-Type: audio/mp4\r\n\r\n").toByteArray(),
                    )
                    audioFile.inputStream().use { it.copyTo(out) }
                    out.write("\r\n".toByteArray())
                    out.write("--$boundary--\r\n".toByteArray())
                }

                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }
                    ?: ""
                if (code !in 200..299) {
                    throw IllegalArgumentException("Servidor respondeu HTTP $code: ${body.take(200)}")
                }
                parseSegments(body)
            } finally {
                conn.disconnect()
            }
        }

    private fun parseSegments(body: String): List<CaptionPlanner.Block> {
        // Prefer verbose_json segments; fall back to a single block with text.
        val root = JSONObject(body)
        val blocks = ArrayList<CaptionPlanner.Block>()
        if (root.has("segments")) {
            val segments = root.getJSONArray("segments")
            for (i in 0 until segments.length()) {
                val seg = segments.getJSONObject(i)
                val text = seg.optString("text", "").trim()
                if (text.isEmpty()) continue
                val start = (seg.optDouble("start", 0.0) * 1000).toLong()
                val end = (seg.optDouble("end", 0.0) * 1000).toLong()
                blocks.add(CaptionPlanner.Block(start, end.coerceAtLeast(start + 400), text))
            }
        }
        if (blocks.isEmpty()) {
            val text = root.optString("text", "").trim()
            if (text.isNotEmpty()) {
                blocks.add(CaptionPlanner.Block(0, 4_000, text))
            }
        }
        // Merge very short adjacent blocks for readability.
        val merged = ArrayList<CaptionPlanner.Block>()
        for (block in blocks) {
            val last = merged.lastOrNull()
            if (last != null && block.endMs - last.startMs <= 6_000 &&
                (block.endMs - block.startMs < 900 || last.text.length + block.text.length < 44)
            ) {
                merged[merged.size - 1] = CaptionPlanner.Block(
                    last.startMs,
                    block.endMs,
                    (last.text + " " + block.text).trim(),
                )
            } else {
                merged.add(block)
            }
        }
        return merged
    }
}
