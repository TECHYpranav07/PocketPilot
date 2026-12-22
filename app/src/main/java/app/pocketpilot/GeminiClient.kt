package app.pocketpilot

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

object GeminiClient {
    private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 25_000

    @Volatile
    var lastTotalTokens: Int = 0
        private set

    @Volatile
    var sessionTotalTokens: Int = 0
        private set

    fun resetTokenCounters() {
        lastTotalTokens = 0
        sessionTotalTokens = 0
    }

    suspend fun testConnection(apiKey: String): Result<String> = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) return@withContext Result.failure(GroqException(0, "Enter your Gemini API key first."))
        try {
            val conn = openConnection(BASE_URL, "GET", key)
            try {
                val code = conn.responseCode
                val body = readBody(conn, code)
                if (code !in 200..299) {
                    return@withContext Result.failure(GroqException(code, mapErrorMessage(code, body)))
                }
                val models = JSONObject(body).optJSONArray("models")
                val count = models?.length() ?: 0
                Result.success("Gemini Connected · $count models available")
            } finally {
                conn.disconnect()
            }
        } catch (e: UnknownHostException) {
            Result.failure(GroqException(0, "No internet connection. Check Wi-Fi or mobile data."))
        } catch (e: SocketTimeoutException) {
            Result.failure(GroqException(0, "Gemini API timed out. Retry in a moment."))
        } catch (e: Exception) {
            Result.failure(GroqException(0, e.message ?: "Could not reach Gemini API."))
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
        if (key.isEmpty()) throw GroqException(401, "Add your Gemini API key in Settings for voice.")
        if (wavBytes.isEmpty()) throw GroqException(400, "No audio captured.")
        val targetModel = model.trim().ifEmpty { SecretStore.DEFAULT_GEMINI_AUDIO_MODEL }
        val langNote = languageHint?.takeIf { it.isNotBlank() }?.let { " Language hint: $it." }.orEmpty()
        val vocabNote = prompt?.takeIf { it.isNotBlank() }?.let { " Vocabulary: ${it.trim()}." }.orEmpty()
        val instruction =
            "Transcribe this short Android voice command accurately (English, Hindi, or Hinglish).$langNote$vocabNote Return ONLY the exact spoken words, no quotes or commentary."

        val wavB64 = Base64.encodeToString(wavBytes, Base64.NO_WRAP)
        val parts = JSONArray()
            .put(JSONObject().put("text", instruction))
            .put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "audio/wav")
                        .put("data", wavB64),
                ),
            )
        val payload = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.0)
                    put("maxOutputTokens", 120)
                    thinkingConfigFor(targetModel)?.let { put("thinkingConfig", it) }
                },
            )
        }
        generateContent(key, targetModel, payload)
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
        includeThinkingConfig: Boolean = true,
    ): String = withContext(Dispatchers.IO) {
        val key = apiKey.trim()
        if (key.isEmpty()) throw GroqException(401, "Add your Gemini API key in Settings to use AI planning.")
        val targetModel = model.trim().ifEmpty { SecretStore.DEFAULT_GEMINI_CHAT_MODEL }

        val userParts = JSONArray().put(JSONObject().put("text", userPrompt))
        if (!imageBase64Jpeg.isNullOrBlank()) {
            userParts.put(
                JSONObject().put(
                    "inlineData",
                    JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", imageBase64Jpeg),
                ),
            )
        }

        val payload = JSONObject().apply {
            if (systemPrompt.isNotBlank()) {
                put(
                    "systemInstruction",
                    JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))),
                )
            }
            put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", userParts)))
            put(
                "generationConfig",
                JSONObject().apply {
                    put("temperature", 0.1)
                    put("maxOutputTokens", 320)
                    put("responseMimeType", "application/json")
                    if (includeThinkingConfig) {
                        thinkingConfigFor(targetModel)?.let { put("thinkingConfig", it) }
                    }
                },
            )
        }
        try {
            generateContent(key, targetModel, payload)
        } catch (e: GroqException) {
            if (e.statusCode == 400 && includeThinkingConfig &&
                e.message?.contains("thinking", ignoreCase = true) == true
            ) {
                chatJson(apiKey, systemPrompt, userPrompt, targetModel, imageBase64Jpeg, includeThinkingConfig = false)
            } else {
                throw e
            }
        }
    }

    private fun generateContent(apiKey: String, model: String, payloadObj: JSONObject): String {
        val normalizedModel = model.removePrefix("models/")
        val payload = payloadObj.toString().toByteArray(Charsets.UTF_8)
        try {
            val conn = openConnection("$BASE_URL/$normalizedModel:generateContent", "POST", apiKey).apply {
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
            if (code !in 200..299) throw GroqException(code, mapErrorMessage(code, body))
            val json = JSONObject(body)
            val usage = json.optJSONObject("usageMetadata")?.optInt("totalTokenCount", 0) ?: 0
            if (usage > 0) {
                lastTotalTokens = usage
                sessionTotalTokens += usage
            }
            val candidates = json.optJSONArray("candidates")
            val parts = candidates?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
            val text = buildString {
                if (parts != null) {
                    for (i in 0 until parts.length()) {
                        val part = parts.optJSONObject(i) ?: continue
                        if (!part.optBoolean("thought", false)) {
                            append(part.optString("text"))
                        }
                    }
                }
            }.trim()
            if (text.isEmpty()) throw GroqException(code, "Gemini returned an empty response.")
            return text
        } catch (e: GroqException) {
            throw e
        } catch (_: UnknownHostException) {
            throw GroqException(0, "No internet connection for Gemini API.")
        } catch (_: SocketTimeoutException) {
            throw GroqException(0, "Gemini API timed out. Please retry.")
        } catch (e: Exception) {
            throw GroqException(0, "Gemini error: ${e.message ?: "unknown"}")
        }
    }

    private fun thinkingConfigFor(model: String): JSONObject? {
        val m = model.removePrefix("models/").lowercase()
        return when {
            m.startsWith("gemini-3") -> JSONObject().put("thinkingLevel", "minimal")
            m.startsWith("gemini-2.5") -> JSONObject().put("thinkingBudget", 0)
            else -> null
        }
    }

    private fun openConnection(url: String, method: String, apiKey: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
            setRequestProperty("x-goog-api-key", apiKey)
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Connection", "keep-alive")
        }

    private fun readBody(conn: HttpURLConnection, code: Int): String {
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        return stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
    }

    internal fun mapErrorMessage(code: Int, body: String): String {
        val apiMsg = runCatching {
            JSONObject(body).optJSONObject("error")?.optString("message").orEmpty()
        }.getOrDefault("")
        return when (code) {
            401, 403 -> "Invalid or unauthorized Gemini API key. Check it in Settings."
            429 -> "Gemini rate limit reached. Wait a moment and retry."
            400, 404 -> {
                val hint = if (apiMsg.isNotBlank()) " ($apiMsg)" else ""
                "Gemini request failed ($code) — check your model ID in Settings$hint."
            }
            else -> "Gemini error ($code)${if (apiMsg.isNotBlank()) ": $apiMsg" else ""}"
        }
    }
}
