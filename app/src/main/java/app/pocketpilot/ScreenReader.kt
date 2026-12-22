package app.pocketpilot

import android.content.Context
import android.graphics.ImageDecoder
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.devanagari.DevanagariTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

suspend fun readImage(context: Context, uri: Uri, hindi: Boolean): String = withContext(Dispatchers.IO) {
    require(uri.scheme == "content")
    val image = ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
        val size = info.size
        require(size.width.toLong() * size.height <= 100_000_000)
        decoder.setTargetSampleSize(maxOf(1, maxOf(size.width, size.height) / 1800))
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }
    val client = if (hindi) TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
        else TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    try {
        client.process(InputImage.fromBitmap(image, 0)).await().text.take(8000)
    } finally {
        client.close()
    }
}

suspend fun readAgentFrame(encoded: String, hindi: Boolean): String = withContext(Dispatchers.Default) {
    val bytes = android.util.Base64.decode(encoded, android.util.Base64.DEFAULT)
    val image = android.graphics.BitmapFactory.decodeByteArray(bytes,0,bytes.size) ?: return@withContext ""
    val client = if (hindi) TextRecognition.getClient(DevanagariTextRecognizerOptions.Builder().build())
        else TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    try {
        redactSensitiveText(client.process(InputImage.fromBitmap(image,0)).await().text,false).take(1600)
    } finally {
        client.close()
        image.recycle()
    }
}

fun suggestions(text: String): List<Action> = buildList {
    if (text.isBlank()) return@buildList
    val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val withoutDates = text.replace(Regex("""\b\d{4}-\d\d-\d\d\b"""), " ")
    val numbers = Regex("""(?<!\d)\+?\d[\d ()-]{6,17}\d(?!\d)""").findAll(withoutDates)
    for (number in numbers.take(3)) {
        Commands.parse("call " + number.value)?.let { add(it) }
    }
    lines.firstOrNull { it.startsWith("location:", true) || it.startsWith("address:", true) }
        ?.substringAfter(':')?.trim()?.takeIf { it.isNotEmpty() }?.let { add(Action(Kind.MAP, it)) }
    val day = Regex("""\b\d{4}-\d\d-\d\d\b""").find(text)?.value
    val time = Regex("""(?i)\b(?:\d{1,2}:\d{2}(?:\s*[ap]m)?|\d{1,2}\s*[ap]m)\b""").find(text)?.value
    if (day != null && time != null) Commands.parse("event $day $time " + lines.first().take(100))?.let { add(it) }
    add(Action(Kind.NOTE, text))
    add(Action(Kind.COPY, text))
    add(Action(Kind.TRANSLATE, text))
    add(Action(Kind.SHARE, text))
    add(Action(Kind.CLOUD, "Explain this text and identify any deadlines:\n$text"))
}.distinct()
