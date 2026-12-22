package app.pocketpilot

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.UUID

class GroqException(val statusCode: Int, message: String) : Exception(message)

object GroqClient {
    private const val BASE_URL = "https://api.groq.com/openai/v1"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 25_000

    suspend fun testConnection(apiKey: String): Result<String> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext Result.failure(GroqException(0, "Enter your Groq API key first."))
        try {
            val conn = openConnection("$BASE_URL/models", "GET", key)
            try {
                val code = conn.responseCode
                val body = readBody(conn, code)
                if (code !in 200..299) {
                    return@withContext Result.failure(GroqException(code, mapErrorMessage(code, body)))
                }
                val data = JSONObject(body).optJSONArray("data")
                val count = data?.length() ?: 0
                Result.success("Connected · $count models available")
            } finally {
                conn.disconnect()
            }
        } catch (e: UnknownHostException) {
            Result.failure(GroqException(0, "No internet connection. Check Wi-Fi or mobile data."))
        } catch (e: SocketTimeoutException) {
            Result.failure(GroqException(0, "Groq API timed out. Retry in a moment."))
        } catch (e: Exception) {
            Result.failure(GroqException(0, e.message ?: "Could not reach Groq API."))
        }
    }

    suspend fun transcribeAudio(
        apiKey: String,
        wavBytes: ByteArray,
        languageHint: String?,
        model: String,
        prompt: String? = null,
    ): String = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) throw GroqException(401, "Add your Groq API key in Settings to use Whisper voice.")
        if (wavBytes.isEmpty()) throw GroqException(400, "No audio captured.")
        val boundary = "----PocketPilot${UUID.randomUUID().toString().replace("-", "")}"
        val bodyBytes = buildMultipartBody(
            boundary, wavBytes, languageHint, model.ifBlank { SecretStore.DEFAULT_STT_MODEL }, prompt,
        )
        try {
            val conn = openConnection("$BASE_URL/audio/transcriptions", "POST", key).apply {
                doOutput = true
                setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
                setFixedLengthStreamingMode(bodyBytes.size)
            }
            try {
                conn.outputStream.use { it.write(bodyBytes) }
                val code = conn.responseCode
                val body = readBody(conn, code)
                if (code !in 200..299) throw GroqException(code, mapErrorMessage(code, body))
                JSONObject(body).optString("text").trim()
            } finally {
                conn.disconnect()
            }
        } catch (e: GroqException) {
            throw e
        } catch (e: UnknownHostException) {
            throw GroqException(0, "No internet connection for Groq Whisper.")
        } catch (e: SocketTimeoutException) {
            throw GroqException(0, "Groq Whisper timed out. Try a shorter command.")
        } catch (e: Exception) {
            throw GroqException(0, "Whisper error: ${e.message ?: "unknown"}")
        }
    }

    suspend fun chatJsonWithFallback(
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        primaryModel: String,
        fallbackModels: List<String>,
        imageBase64Jpeg: String? = null,
    ): String {
        val models = (listOf(primaryModel) + fallbackModels.map { it.trim() }.filter { it.isNotEmpty() })
            .distinctBy { it.trim() }
        for (model in models.dropLast(1)) {
            try {
                return chatJson(apiKey, systemPrompt, userPrompt, model, imageBase64Jpeg)
            } catch (error: GroqException) {
                if (error.statusCode !in setOf(429, 404, 400, 503)) throw error
            }
        }
        return chatJson(apiKey, systemPrompt, userPrompt, models.last(), imageBase64Jpeg)
    }

    suspend fun chatJson(
        apiKey: String,
        systemPrompt: String,
        userPrompt: String,
        model: String,
        imageBase64Jpeg: String? = null,
        enforceJsonFormat: Boolean = true,
    ): String = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) throw GroqException(401, "Add your Groq API key in Settings to use AI planning.")
        val userContent: Any = if (!imageBase64Jpeg.isNullOrBlank()) {
            JSONArray().apply {
                put(JSONObject().put("type", "text").put("text", userPrompt))
                put(
                    JSONObject().put("type", "image_url").put(
                        "image_url",
                        JSONObject().put("url", "data:image/jpeg;base64,$imageBase64Jpeg"),
                    ),
                )
            }
        } else {
            userPrompt
        }
        val payload = JSONObject().apply {
            put("model", model.ifBlank { SecretStore.DEFAULT_CHAT_MODEL })
            put("temperature", 0.1)
            if (enforceJsonFormat) {
                put("response_format", JSONObject().put("type", "json_object"))
            }
            put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", systemPrompt))
                    .put(JSONObject().put("role", "user").put("content", userContent)),
            )
        }.toString().toByteArray(Charsets.UTF_8)

        try {
            val conn = openConnection("$BASE_URL/chat/completions", "POST", key).apply {
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setFixedLengthStreamingMode(payload.size)
            }
            val (code, body) = try {
                conn.outputStream.use { it.write(payload) }
                val c = conn.responseCode
                c to readBody(conn, c)
            } finally {
                conn.disconnect()
            }
            if (code == 400 && enforceJsonFormat && body.contains("json_validate_failed", ignoreCase = true)) {
                return@withContext chatJson(
                    apiKey = apiKey,
                    systemPrompt = systemPrompt,
                    userPrompt = userPrompt,
                    model = model,
                    imageBase64Jpeg = imageBase64Jpeg,
                    enforceJsonFormat = false,
                )
            }
            if (code !in 200..299) throw GroqException(code, mapErrorMessage(code, body))
            val choices = JSONObject(body).optJSONArray("choices")
            val message = choices?.optJSONObject(0)?.optJSONObject("message")
            val content = message?.optString("content").orEmpty().trim()
            if (content.isEmpty()) throw GroqException(code, "Groq returned an empty response.")
            content
        } catch (e: GroqException) {
            throw e
        } catch (e: UnknownHostException) {
            throw GroqException(0, "No internet connection for Groq AI.")
        } catch (e: SocketTimeoutException) {
            throw GroqException(0, "Groq AI timed out. Please retry.")
        } catch (e: Exception) {
            throw GroqException(0, "Groq AI error: ${e.message ?: "unknown"}")
        }
    }

    private fun openConnection(url: String, method: String, apiKey: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("Authorization", "Bearer $apiKey")
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Connection", "keep-alive")
        }

    private fun readBody(conn: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
    }

    private fun buildMultipartBody(
        boundary: String,
        wavBytes: ByteArray,
        languageHint: String?,
        model: String,
        prompt: String?,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { dos ->
            fun field(name: String, value: String) {
                dos.writeBytes("--$boundary\r\n")
                dos.writeBytes("Content-Disposition: form-data; name=\"$name\"\r\n\r\n")
                dos.write(value.toByteArray(Charsets.UTF_8))
                dos.writeBytes("\r\n")
            }
            field("model", model)
            field("response_format", "json")
            field("temperature", "0")
            if (!prompt.isNullOrBlank()) field("prompt", prompt.trim())
            val isoLang = languageHint?.substringBefore('-')?.trim()?.lowercase()
            if (!isoLang.isNullOrEmpty()) {
                field("language", isoLang)
            }
            dos.writeBytes("--$boundary\r\n")
            dos.writeBytes("Content-Disposition: form-data; name=\"file\"; filename=\"command.wav\"\r\n")
            dos.writeBytes("Content-Type: audio/wav\r\n\r\n")
            dos.write(wavBytes)
            dos.writeBytes("\r\n--$boundary--\r\n")
            dos.flush()
        }
        return out.toByteArray()
    }

    internal fun mapErrorMessage(code: Int, body: String): String {
        val apiMsg = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("")
        return when (code) {
            401 -> "Invalid Groq API key. Update it in Settings."
            403 -> "Groq API access denied. Check your API key permissions."
            429 -> "Groq free-tier rate limit reached. Wait a few seconds and retry."
            400, 404 -> {
                val hint = if (apiMsg.isNotBlank()) " ($apiMsg)" else ""
                "Groq request failed ($code) — check your model ID in Settings$hint."
            }
            else -> "Groq error ($code)${if (apiMsg.isNotBlank()) ": $apiMsg" else ""}"
        }
    }
}
