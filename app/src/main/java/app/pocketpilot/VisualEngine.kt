package app.pocketpilot

import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import java.net.URL
import javax.net.ssl.HttpsURLConnection

fun Context.visualConfig(): VisualConfig? {
    val prefs = store()
    if (!prefs.getBoolean("visual_enabled",false)) return null
    return VisualConfig(prefs.getString("visual_endpoint","").orEmpty(),
        prefs.getString("visual_packages","").orEmpty().split(',').map { it.trim() }.toSet())
}

private suspend fun postFrame(config: VisualConfig, body: String): String = withContext(Dispatchers.IO) {
    val conn = URL(config.endpoint).openConnection() as HttpsURLConnection
    try {
        conn.instanceFollowRedirects = false
        conn.useCaches = false
        conn.requestMethod = "POST"
        conn.setRequestProperty("Content-Type","application/json")
        conn.setRequestProperty("Cache-Control","no-store")
        conn.connectTimeout = 3500
        conn.readTimeout = 8000
        conn.doOutput = true
        val bytes = body.toByteArray()
        conn.setFixedLengthStreamingMode(bytes.size)
        ensureActive()
        conn.outputStream.use { ensureActive(); it.write(bytes) }
        check(conn.responseCode == 200)
        val result = StringBuilder()
        conn.inputStream.bufferedReader().use { reader ->
            val buf = CharArray(2048)
            while (true) {
                ensureActive()
                val n = reader.read(buf)
                if (n < 0) break
                require(result.length+n <= 16384)
                result.append(buf,0,n)
            }
        }
        result.toString()
    } finally {
        conn.disconnect()
    }
}

class VisualEngine(
    private val config: VisualConfig, private val acc: PilotAccessibilityService,
    private val goal: String, private val mode: SkydiveMode, private val hindi: Boolean
) {
    private val protocol = VisualProtocol(goal,mode)
    private var lastCapture = 0L
    private var lastText: List<String>? = null
    var textChanged = false
        private set
    private fun now() = SystemClock.elapsedRealtime()
    private fun validate(screen: ScreenSnapshot) {
        check(acc.visualConfig() == config && acc.skydiveMode() == mode && config.allows(screen))
        check(acc.canShareWindow(screen.packageName) && screen.sameView(acc.captureSnapshot(goal)))
    }

    suspend fun decide(screen: ScreenSnapshot, previous: String? = null, changed: Boolean = false): AgentDecision {
        try {
            val start = now()
            delay((lastCapture + 550 - start).coerceAtLeast(0))
            validate(screen)
            val jpeg = withTimeoutOrNull(2500) { acc.captureScreenshotBase64(maskBars=true) }
                ?: error("Capture unavailable")
            lastCapture = now()
            val lines = withTimeoutOrNull(3500) { recognize(jpeg) } ?: error("OCR timeout")
            val scanned = now()
            val visibleText = lines.map { it.text }
            textChanged = lastText != null && visibleText.isNotEmpty() && lastText != visibleText
            lastText = visibleText
            validate(screen)
            currentCoroutineContext().ensureActive()
            if (previous == null) protocol.localOcr(screen,lines)?.let { return it }
            val payload = protocol.request(screen,VisualFrame(jpeg,lines),previous,changed).toString()
            val raw = withTimeoutOrNull(12000) { postFrame(config,payload) } ?: error("Backend timeout")
            currentCoroutineContext().ensureActive()
            validate(screen)
            val result = protocol.response(raw,screen,previous != null)
            Log.d("PocketPilotTiming","capture_ms=" + (lastCapture-start) + " ocr_ms=" + (scanned-lastCapture) +
                " backend_ms=" + (now()-scanned) + " verify=" + (previous != null))
            return result
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            return AgentDecision(true,if (previous == null) "Visual request blocked or unavailable" else
                "Result unverified. Stopped.",null,false,"visual-stop")
        }
    }

    private suspend fun recognize(encoded: String): List<VisualLine> = withContext(Dispatchers.Default) {
        val bytes = Base64.decode(encoded,Base64.DEFAULT)
        val image = requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size))
        val client = if (hindi) TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
            else TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        try {
            val result = client.process(InputImage.fromBitmap(image,0)).await()
            require(!privateText(result.text.replace('\n',' ')))
            result.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                val rect = line.boundingBox ?: return@mapNotNull null
                VisualLine(line.text,RectBox(rect.left*1000/image.width,rect.top*1000/image.height,
                    rect.right*1000/image.width,rect.bottom*1000/image.height))
            }
        } finally {
            client.close()
            image.recycle()
        }
    }
}
