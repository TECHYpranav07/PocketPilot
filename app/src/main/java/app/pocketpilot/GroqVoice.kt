package app.pocketpilot

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

class GroqVoice(private val context: Context) {
    companion object {
        private const val SAMPLE_RATE = 16_000
        private const val MAX_DURATION_MS = 15_000L
        private const val SILENCE_THRESHOLD_RMS = 340.0
        private const val SILENCE_STOP_MS = 700L
        private const val MIN_RECORD_MS = 350L
        private const val INITIAL_SPEECH_WAIT_MS = 4_500L
        private const val WHISPER_COMMAND_PROMPT = "Android commands: open WhatsApp, Camera, YouTube, scroll up, scroll down, go back, go home, tap, type, confirm, cancel, stop."
    }

    @SuppressLint("MissingPermission")
    suspend fun listen(
        language: String,
        status: (String) -> Unit,
        partial: (String) -> Unit,
        stopRequested: () -> Boolean = { false },
    ): Transcript {
        val network = context.getSystemService(ConnectivityManager::class.java)
        if (network.getNetworkCapabilities(network.activeNetwork)
                ?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true
        ) {
            throw VoiceFailure("Connect to Wi-Fi or mobile data to use voice.")
        }
        val provider = context.activeProvider()
        val apiKey = context.activeApiKey()
        if (apiKey.isBlank()) {
            throw VoiceFailure("Add your ${provider.name.lowercase().replaceFirstChar(Char::uppercase)} API key in Settings.")
        }
        val sttModel = context.activeAudioModel()

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            throw VoiceFailure("Microphone unavailable on this device.")
        }
        val bufferSize = maxOf(minBuf * 2, SAMPLE_RATE / 5 * 2)

        val pcmData: ByteArray
        val endedNanos: Long
        withContext(Dispatchers.Main) { status(if (provider == AiProvider.GEMINI) "Listening (Gemini)…" else "Listening (Groq Whisper)…") }
        val focus = AudioFocusManager.forContext(context)
        val recorded = withContext(Dispatchers.IO) {
            focus.acquireDucking()
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize,
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                focus.release()
                throw VoiceFailure("Could not start microphone recording.")
            }
            val pcmStream = ByteArrayOutputStream()
            val preRoll = PcmPreRoll()
            val chunk = ByteArray(2048)
            var heardSpeech = false
            var lastLoudMs = SystemClock.elapsedRealtime()
            val startedMs = lastLoudMs
            try {
                recorder.startRecording()
                while (currentCoroutineContext().isActive && !stopRequested()) {
                    val read = recorder.read(chunk, 0, chunk.size)
                    if (read > 0) {
                        val rms = computeRms16Bit(chunk, read)
                        val nowMs = SystemClock.elapsedRealtime()
                        if (rms >= SILENCE_THRESHOLD_RMS) {
                            if (!heardSpeech) preRoll.drainTo(pcmStream)
                            heardSpeech = true
                            lastLoudMs = nowMs
                        }
                        if (heardSpeech) pcmStream.write(chunk, 0, read) else preRoll.add(chunk, read)
                        val elapsed = nowMs - startedMs
                        if (elapsed >= MAX_DURATION_MS) break
                        if (heardSpeech && elapsed >= MIN_RECORD_MS && nowMs - lastLoudMs >= SILENCE_STOP_MS) break
                        if (!heardSpeech && elapsed >= INITIAL_SPEECH_WAIT_MS) break
                    } else if (read < 0) {
                        break
                    }
                }
            } finally {
                runCatching { recorder.stop() }
                recorder.release()
                focus.release()
            }
            Triple(pcmStream.toByteArray(), SystemClock.elapsedRealtimeNanos(), heardSpeech)
        }
        pcmData = recorded.first
        endedNanos = recorded.second
        val detectedSpeech = recorded.third

        if (!detectedSpeech || pcmData.size < 6_400) {
            throw VoiceFailure("Didn't hear any speech. Tap Speak and try again.")
        }

        withContext(Dispatchers.Main) {
            status("Transcribing…")
            partial("Transcribing…")
        }
        val wavBytes = encodeWav(pcmData, SAMPLE_RATE, 1, 16)
        val text = try {
            AiRouter.transcribeAudio(provider, apiKey, wavBytes, language, sttModel, prompt = WHISPER_COMMAND_PROMPT)
        } catch (e: GroqException) {
            throw VoiceFailure(e.message ?: "Voice transcription failed.")
        }
        if (text.isBlank()) {
            throw VoiceFailure("No clear speech detected. Try again or type your command.")
        }
        return Transcript(listOf(text), endedNanos)
    }

    private fun computeRms16Bit(bytes: ByteArray, length: Int): Double {
        val sampleCount = length / 2
        if (sampleCount == 0) return 0.0
        var sumSq = 0.0
        var i = 0
        while (i + 1 < length) {
            val lo = bytes[i].toInt() and 0xFF
            val hi = bytes[i + 1].toInt()
            val sample = (hi shl 8) or lo
            val d = sample.toDouble()
            sumSq += d * d
            i += 2
        }
        return sqrt(sumSq / sampleCount)
    }
}

// Keep the latest 250 ms of 16 kHz mono PCM16, including partial reads.
internal class PcmPreRoll {
    private val chunks = ArrayDeque<ByteArray>()
    private var size = 0

    fun add(chunk: ByteArray, count: Int) {
        chunks.addLast(chunk.copyOf(count))
        size += count
        while (size > 8_000) {
            val oldest = chunks.removeFirst()
            val trim = minOf(size - 8_000, oldest.size)
            if (trim < oldest.size) chunks.addFirst(oldest.copyOfRange(trim, oldest.size))
            size -= trim
        }
    }

    fun drainTo(output: ByteArrayOutputStream) {
        while (chunks.isNotEmpty()) output.write(chunks.removeFirst())
        size = 0
    }
}

internal fun encodeWav(pcmData: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int): ByteArray {
    val byteRate = sampleRate * channels * bitsPerSample / 8
    val blockAlign = (channels * bitsPerSample / 8).toShort()
    val dataLen = pcmData.size
    val totalLen = 36 + dataLen
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray(Charsets.US_ASCII))
        putInt(totalLen)
        put("WAVE".toByteArray(Charsets.US_ASCII))
        put("fmt ".toByteArray(Charsets.US_ASCII))
        putInt(16) // PCM chunk size
        putShort(1) // PCM format
        putShort(channels.toShort())
        putInt(sampleRate)
        putInt(byteRate)
        putShort(blockAlign)
        putShort(bitsPerSample.toShort())
        put("data".toByteArray(Charsets.US_ASCII))
        putInt(dataLen)
    }.array()
    return header + pcmData
}
