package com.cutly.core.ai

import com.cutly.core.json.Json
import com.cutly.core.json.JsonException
import com.cutly.core.json.JsonValue
import com.cutly.core.json.optStr
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/**
 * Online speech-to-text client for automatic captions.
 *
 * Speaks the OpenAI-compatible `/audio/transcriptions` protocol (works with
 * OpenAI, Whisper APIs and local servers such as whisper.cpp, llama.cpp or
 * Ollama that expose the same endpoint). Requires user-provided base URL,
 * API key and model in the app settings; nothing is sent when unconfigured.
 */
class OnlineTranscriber(
    private val baseUrl: String,
    private val apiKey: String,
    private val model: String,
    private val connectTimeoutMs: Int = 15_000,
    private val readTimeoutMs: Int = 120_000,
) {

    data class Transcript(val text: String, val words: List<CaptionPlanner.Word>)

    fun isConfigured(): Boolean =
        baseUrl.isNotBlank() && model.isNotBlank()

    /**
     * Uploads [audioFile] (m4a/aac/wav) and returns the transcript.
     * @throws IOException on network/protocol failures.
     */
    fun transcribe(audioFile: File, language: String? = null): Transcript {
        require(isConfigured()) { "Transcription service is not configured" }
        require(audioFile.exists() && audioFile.length() > 0) { "Audio file missing" }

        val endpoint = baseUrl.trimEnd('/') + "/audio/transcriptions"
        val boundary = "----cutly" + UUID.randomUUID().toString().replace("-", "")
        val url = URL(endpoint)
        val conn = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = connectTimeoutMs
            readTimeout = readTimeoutMs
            doOutput = true
            setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
            if (apiKey.isNotBlank()) setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Accept", "application/json")
        }

        try {
            conn.outputStream.use { out ->
                fun field(name: String, value: String) {
                    out.write("--$boundary\r\n".toByteArray())
                    out.write("Content-Disposition: form-data; name=\"$name\"\r\n\r\n".toByteArray())
                    out.write(value.toByteArray())
                    out.write("\r\n".toByteArray())
                }
                field("model", model)
                field("response_format", "json")
                if (!language.isNullOrBlank()) field("language", language)

                out.write("--$boundary\r\n".toByteArray())
                out.write(
                    ("Content-Disposition: form-data; name=\"file\"; filename=\"${audioFile.name}\"\r\n" +
                        "Content-Type: application/octet-stream\r\n\r\n").toByteArray()
                )
                audioFile.inputStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                    }
                }
                out.write("\r\n".toByteArray())
                out.write("--$boundary--\r\n".toByteArray())
                out.flush()
            }

            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.readBytes()
                ?.toString(Charsets.UTF_8)
                ?: ""
            if (code !in 200..299) {
                throw IOException("Transcription failed (HTTP $code): ${body.take(300)}")
            }
            return parseTranscript(body)
        } finally {
            conn.disconnect()
        }
    }

    internal fun parseTranscript(body: String): Transcript {
        val root = try {
            Json.parse(body)
        } catch (e: JsonException) {
            throw IOException("Invalid transcription response: ${e.message}")
        }
        val text = root.optStr("text").trim()
        if (text.isEmpty()) throw IOException("Empty transcription response")

        // Optional word timings (whisper verbose_json style).
        val words = ArrayList<CaptionPlanner.Word>()
        val wordsArr = (root as? JsonValue.JsonObject)?.fields?.get("words")
        if (wordsArr is JsonValue.JsonArray) {
            for (item in wordsArr.items) {
                val obj = item.asObjectOrNull() ?: continue
                val w = obj.optStr("word").ifBlank { obj.optStr("text") }
                if (w.isBlank()) continue
                val start = (obj.fields["start"] as? JsonValue.JsonNumber)?.value ?: continue
                val end = (obj.fields["end"] as? JsonValue.JsonNumber)?.value ?: continue
                words.add(CaptionPlanner.Word(Math.round(start * 1000), Math.round(end * 1000), w.trim()))
            }
        }
        return Transcript(text, words)
    }

    companion object {
        fun readErrorBody(conn: HttpURLConnection): String = try {
            conn.errorStream?.readBytes()?.toString(Charsets.UTF_8) ?: ""
        } catch (_: Exception) {
            ""
        }

        fun readAll(stream: java.io.InputStream): String {
            val bos = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val r = stream.read(buf)
                if (r < 0) break
                bos.write(buf, 0, r)
            }
            return bos.toString("UTF-8")
        }
    }
}
