package app.pocketpilot

import android.content.Context
import android.graphics.BitmapFactory
import android.os.Build
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import org.json.JSONObject
import java.net.URI
import java.net.URL
import javax.net.ssl.HttpsURLConnection

fun Context.visualConfig(): VisualConfig? {
    val prefs = store()
    if (!prefs.getBoolean("visual_enabled", false)) return null
    return VisualConfig(
        prefs.getString("visual_endpoint", "").orEmpty(),
        prefs.getString("visual_packages", "").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet(),
    )
}

object VisualAuthClient {
    private fun originFromEndpoint(endpoint: String): String {
        val uri = URI(endpoint.trim())
        require(uri.scheme == "https" && !uri.host.isNullOrBlank() && uri.userInfo == null)
        val portPart = if (uri.port > 0) ":${uri.port}" else ""
        return "${uri.scheme}://${uri.host}$portPart"
    }

    private suspend fun postHttpsJson(urlString: String, body: String, bearerToken: String? = null): Pair<Int, String> =
        withContext(Dispatchers.IO) {
            val conn = URL(urlString).openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.useCaches = false
                conn.requestMethod = "POST"
                conn.setRequestProperty("Content-Type", "application/json")
                conn.setRequestProperty("Cache-Control", "no-store")
                conn.setRequestProperty("Connection", "keep-alive")
                if (!bearerToken.isNullOrBlank()) {
                    conn.setRequestProperty("Authorization", "Bearer $bearerToken")
                }
                conn.connectTimeout = 3500
                conn.readTimeout = 8000
                conn.doOutput = true
                val bytes = body.toByteArray(Charsets.UTF_8)
                conn.setFixedLengthStreamingMode(bytes.size)
                ensureActive()
                conn.outputStream.use { ensureActive(); it.write(bytes) }
                val code = conn.responseCode
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val result = StringBuilder()
                stream?.bufferedReader()?.use { reader ->
                    val buf = CharArray(2048)
                    while (true) {
                        ensureActive()
                        val n = reader.read(buf)
                        if (n < 0) break
                        require(result.length + n <= 16384)
                        result.append(buf, 0, n)
                    }
                }
                code to result.toString()
            } finally {
                conn.disconnect()
            }
        }

    suspend fun pairDevice(context: Context, endpoint: String, pairingCode: String): Result<String> = runCatching {
        val origin = originFromEndpoint(endpoint)
        val payload = JSONObject()
            .put("pairing_code", pairingCode.trim().uppercase())
            .put("device_name", "${Build.MANUFACTURER} ${Build.MODEL}".trim().take(60))
            .toString()
        val (code, raw) = postHttpsJson("$origin/auth/pair", payload)
        require(code == 200) { "Pairing failed (HTTP $code)" }
        val json = JSONObject(raw)
        val deviceId = json.getString("device_id")
        val refreshToken = json.getString("refresh_token")
        val accessToken = json.getString("access_token")
        val expiresInSec = json.optLong("expires_in", 900L)
        val expiresAtMs = System.currentTimeMillis() + expiresInSec * 1000L
        SecretStore.saveVisualPairing(context, deviceId, refreshToken, accessToken, expiresAtMs, origin).getOrThrow()
        deviceId
    }

    suspend fun ensureAccessToken(context: Context, config: VisualConfig, forceRefresh: Boolean = false): String? {
        val origin = config.origin()
        if (origin.isBlank()) return null
        val creds = SecretStore.loadVisualPairing(context) ?: return null
        if (!creds.isPairedFor(origin)) return null
        if (!forceRefresh && creds.isAccessTokenValid()) return creds.accessToken

        val payload = JSONObject()
            .put("device_id", creds.deviceId)
            .put("refresh_token", creds.refreshToken)
            .toString()
        val (code, raw) = postHttpsJson("$origin/auth/token", payload)
        if (code != 200) {
            if (code == 401 || code == 403) SecretStore.clearVisualPairing(context)
            return null
        }
        val json = JSONObject(raw)
        val newAccess = json.getString("access_token")
        val newRefresh = json.getString("refresh_token")
        val expiresInSec = json.optLong("expires_in", 900L)
        val expiresAtMs = System.currentTimeMillis() + expiresInSec * 1000L
        SecretStore.saveVisualPairing(context, creds.deviceId, newRefresh, newAccess, expiresAtMs, origin).getOrThrow()
        return newAccess
    }

    suspend fun revokeDevice(context: Context, endpoint: String): Result<Unit> = runCatching {
        try {
            val creds = requireNotNull(SecretStore.loadVisualPairing(context))
            val origin = originFromEndpoint(endpoint)
            require(creds.isPairedFor(origin))
            val token = requireVisualToken(ensureAccessToken(context, VisualConfig(endpoint, emptySet())))
            val (status, raw) = postHttpsJson("$origin/auth/revoke",
                JSONObject().put("device_id", creds.deviceId).toString(), token)
            check(status == 200 && JSONObject(raw).opt("revoked") == true)
        } finally {
            SecretStore.clearVisualPairing(context)
        }
    }
}

internal fun requireVisualToken(value: String?): String =
    requireNotNull(value?.takeIf { it.isNotBlank() }) { "Visual pairing required" }

private suspend fun postFrame(
    config: VisualConfig,
    body: String,
    bearerToken: String,
    capabilitiesHeader: String,
): Pair<Int, String> = withContext(Dispatchers.IO) {
    val conn = URL(config.endpoint).openConnection() as HttpsURLConnection
    try {
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type", "application/json")
        conn.setRequestProperty("Cache-Control", "no-store")
        conn.setRequestProperty("Connection", "keep-alive")
        conn.setRequestProperty("X-PocketPilot-Capabilities", capabilitiesHeader)
        conn.setRequestProperty("Authorization", "Bearer " + requireVisualToken(bearerToken))
        conn.connectTimeout = 3500
        conn.readTimeout = 8000
        conn.doOutput = true
        val bytes = body.toByteArray(Charsets.UTF_8)
        conn.setFixedLengthStreamingMode(bytes.size)
        ensureActive()
        conn.outputStream.use { ensureActive(); it.write(bytes) }
        val code = conn.responseCode
        val stream = if (code == 200) conn.inputStream else conn.errorStream
        val result = StringBuilder()
        stream?.bufferedReader()?.use { reader ->
            val buf = CharArray(2048)
            while (true) {
                ensureActive()
                val n = reader.read(buf)
                if (n < 0) break
                require(result.length + n <= 16384)
                result.append(buf, 0, n)
            }
        }
        code to result.toString()
    } finally {
        conn.disconnect()
    }
}

class VisualEngine(
    private val config: VisualConfig,
    private val acc: PilotAccessibilityService,
    private val goal: String,
    private val mode: SkydiveMode,
    private val hindi: Boolean,
    private val contextTurns: List<GoalSession.TurnRecord> = emptyList(),
    private val allowedApps: List<String> = emptyList(),
) {
    private val protocol = VisualProtocol(goal, mode)
    private val capabilitiesHeader = VisualProtocol.DEFAULT_CAPABILITIES.joinToString(",")
    private var lastCapture = 0L
    private var lastText: List<String>? = null
    var textChanged = false
        private set

    private fun now() = SystemClock.elapsedRealtime()

    private fun validate(screen: ScreenSnapshot) {
        check(acc.visualConfig() == config && acc.skydiveMode() == mode && config.allows(screen))
        check(acc.canShareWindow(screen.packageName) && screen.sameStableView(acc.captureSnapshot(goal)))
    }

    suspend fun decide(screen: ScreenSnapshot, previous: String? = null, changed: Boolean = false): AgentDecision {
        try {
            val start = now()
            delay((lastCapture + 550 - start).coerceAtLeast(0))
            validate(screen)
            val jpeg = withTimeoutOrNull(2500) { acc.captureScreenshotBase64(maskBars = true) }
                ?: error("Capture unavailable")
            lastCapture = now()
            val lines = withTimeoutOrNull(3500) { recognize(jpeg) } ?: error("OCR timeout")
            val scanned = now()
            val visibleText = lines.map { it.text }
            textChanged = lastText != null && visibleText.isNotEmpty() && lastText != visibleText
            lastText = visibleText
            validate(screen)
            currentCoroutineContext().ensureActive()
            if (previous == null) protocol.localOcr(screen, lines)?.let { return it }

            val payload = protocol.request(
                screen = screen,
                frame = VisualFrame(jpeg, lines),
                previous = previous,
                localChange = changed,
                contextTurns = contextTurns,
                allowedApps = allowedApps,
            ).toString()

            val token = requireVisualToken(VisualAuthClient.ensureAccessToken(acc, config, forceRefresh = false))
            validate(screen)
            val netStart = now()
            var (statusCode, raw) = withTimeoutOrNull(12000) {
                postFrame(config, payload, token, capabilitiesHeader)
            } ?: error("Backend timeout")

            // Automatic short-lived token renewal retry on HTTP 401
            if (statusCode == 401) {
                val refreshed = VisualAuthClient.ensureAccessToken(acc, config, forceRefresh = true)
                if (!refreshed.isNullOrBlank()) {
                    validate(screen)
                    val retried = withTimeoutOrNull(12000) {
                        postFrame(config, payload, refreshed, capabilitiesHeader)
                    } ?: error("Backend timeout")
                    statusCode = retried.first
                    raw = retried.second
                }
            }
            val netMs = now() - netStart
            check(statusCode == 200) { "Backend HTTP $statusCode" }

            currentCoroutineContext().ensureActive()
            validate(screen)
            val result = protocol.response(raw, screen, previous != null)
            val modelMs = runCatching { JSONObject(raw).optJSONObject("meta")?.optLong("inference_ms", -1L) ?: -1L }
                .getOrDefault(-1L)
            Log.d(
                "PocketPilotTiming",
                "screen_capture_ms=" + (lastCapture - start) +
                    " capture_ms=" + (lastCapture - start) +
                    " ocr_ms=" + (scanned - lastCapture) +
                    " network_ms=" + netMs +
                    " backend_ms=" + (now() - scanned) +
                    (if (modelMs >= 0) " model_inference_ms=$modelMs" else "") +
                    " verify=" + (previous != null),
            )
            return result
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return AgentDecision(
                true,
                if (previous == null) "Visual request blocked or unavailable" else "Result unverified. Stopped.",
                null,
                false,
                "visual-stop",
            )
        }
    }

    private suspend fun recognize(encoded: String): List<VisualLine> = withContext(Dispatchers.Default) {
        val bytes = Base64.decode(encoded, Base64.DEFAULT)
        val image = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
        val client = if (hindi) TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
        else TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val result = client.process(InputImage.fromBitmap(image, 0)).await()
            require(!privateText(result.text.replace('\n', ' ')))
            result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                val rect = line.boundingBox ?: return@mapNotNull null
                VisualLine(
                    line.text,
                    RectBox(
                        rect.left * 1000 / image.width,
                        rect.top * 1000 / image.height,
                        rect.right * 1000 / image.width,
                        rect.bottom * 1000 / image.height,
                    ),
                )
            }
        } finally {
            client.close()
            image.recycle()
        }
    }
}
