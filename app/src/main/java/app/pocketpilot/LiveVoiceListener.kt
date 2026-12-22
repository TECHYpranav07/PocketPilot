package app.pocketpilot

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.speech.SpeechRecognizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

private const val WHISPER_COMMAND_PROMPT = "Android commands: open WhatsApp, Camera, YouTube, Instagram, reels, messages, scroll up, scroll down, go back, go home, tap, type, confirm, cancel, stop."

class LiveVoiceListener(private val context: Context) {
    private companion object {
        const val SAMPLE_RATE = 16_000
        const val BYTES_PER_MS = SAMPLE_RATE * 2 / 1000
        const val SPEECH_THRESHOLD_RMS = 340.0
        const val SILENCE_STOP_MS = 500L
        const val MIN_AUDIO_BYTES = 6_400
        const val PAUSED_DELAY_MS = 60L
        const val STREAM_RETRY_MS = 120L
        const val MAX_MS = 15_000L
    }

    suspend fun runLoop(
        language: String,
        isPaused: () -> Boolean,
        onStatus: (String) -> Unit,
        onUtterance: (String, Long?) -> Unit,
    ) {
        if (!context.useGroqVoice()) {
            val streamingAvailable = withContext(Dispatchers.Main) {
                SpeechRecognizer.isRecognitionAvailable(context)
            }
            if (streamingAvailable) {
                val shouldFallbackToCloud = runStreamingLoop(language, isPaused, onStatus, onUtterance)
                if (!shouldFallbackToCloud) return
            } else if (!context.hasActiveApiKey()) {
                withContext(Dispatchers.Main) {
                    onStatus("Enable speech recognition or add an API key in Settings.")
                }
                return
            }
        }
        runCloudLoop(language, isPaused, onStatus, onUtterance)
    }

    /**
     * Low-latency continuous Android SpeechRecognizer loop (~200-350 ms partials, 0 STT tokens).
     * Returns true if it hit repeated fatal recognition failures and should fall back to cloud STT.
     */
    private suspend fun runStreamingLoop(
        language: String,
        isPaused: () -> Boolean,
        onStatus: (String) -> Unit,
        onUtterance: (String, Long?) -> Unit,
    ): Boolean {
        val onlineVoice = OnlineVoice(context)
        var consecutiveFatal = 0
        while (currentCoroutineContext().isActive) {
            if (isPaused()) {
                delay(PAUSED_DELAY_MS)
                continue
            }
            var ended: Long? = null
            var heardText = ""
            var errorMessage: String? = null
            withContext(Dispatchers.Main) {
                if (isPaused()) return@withContext
                coroutineScope {
                    val listenJob = launch {
                        try {
                            val transcript = onlineVoice.listen(
                                language = language,
                                status = { s ->
                                    if (!isPaused() && s != "Finishing transcript…") onStatus(s)
                                },
                                partial = { p ->
                                    if (!isPaused()) onStatus("…$p")
                                },
                            )
                            ended = transcript.ended
                            heardText = transcript.choices.firstOrNull().orEmpty().trim()
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            errorMessage = error.message ?: "Speech error"
                        }
                    }
                    val pauseWatcher = launch {
                        while (isActive && listenJob.isActive) {
                            if (isPaused()) {
                                listenJob.cancel()
                                break
                            }
                            delay(80L)
                        }
                    }
                    listenJob.join()
                    pauseWatcher.cancel()
                }
            }
            if (heardText.isNotBlank()) {
                consecutiveFatal = 0
                withContext(Dispatchers.Main) {
                    if (!isPaused()) onUtterance(heardText,ended)
                }
                continue
            }
            val msg = errorMessage
            if (msg == null || isPaused()) {
                delay(PAUSED_DELAY_MS)
                continue
            }
            when {
                msg.startsWith("No clear result") || msg.startsWith("Speech timed out") -> {
                    consecutiveFatal = 0
                    delay(STREAM_RETRY_MS)
                }
                msg.startsWith("Microphone busy") -> {
                    delay(400L)
                }
                msg.startsWith("Allow microphone access") -> {
                    withContext(Dispatchers.Main) { onStatus(msg) }
                    return false
                }
                msg.startsWith("Connect to Wi-Fi") -> {
                    withContext(Dispatchers.Main) { onStatus(msg) }
                    delay(1_200L)
                }
                else -> {
                    consecutiveFatal++
                    withContext(Dispatchers.Main) { onStatus(msg) }
                    if (consecutiveFatal >= 2 && context.hasActiveApiKey()) {
                        withContext(Dispatchers.Main) { onStatus("Switching to cloud voice…") }
                        return true
                    }
                    delay(800L)
                }
            }
        }
        return false
    }

    private suspend fun runCloudLoop(
        language: String,
        isPaused: () -> Boolean,
        onStatus: (String) -> Unit,
        onUtterance: (String, Long?) -> Unit,
    ) {
        while (currentCoroutineContext().isActive) {
            try {
                if (isPaused()) {
                    delay(PAUSED_DELAY_MS)
                    continue
                }
                var ended: Long? = null
                val text = withContext(Dispatchers.IO) {
                    val pcm = recordUtterance(isPaused)
                    if (pcm.size < MIN_AUDIO_BYTES || isPaused()) return@withContext ""
                    ended = android.os.SystemClock.elapsedRealtimeNanos()
                    val wav = encodeWav(pcm, SAMPLE_RATE, 1, 16)
                    val provider = context.activeProvider()
                    val apiKey = context.activeApiKey()
                    check(apiKey.isNotBlank()) { "Add your ${provider.name.lowercase().replaceFirstChar(Char::uppercase)} API key in Settings to use live voice." }
                    val model = context.activeAudioModel()
                    val network = context.getSystemService(ConnectivityManager::class.java)
                    val capabilities = network?.getNetworkCapabilities(network.activeNetwork)
                    check(capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true) {
                        "Connect to Wi-Fi or mobile data to use live voice."
                    }
                    if (isPaused()) return@withContext ""
                    AiRouter.transcribeAudio(provider, apiKey, wav, language, model, prompt = WHISPER_COMMAND_PROMPT)
                }
                if (text.isNotBlank()) {
                    withContext(Dispatchers.Main) {
                        if (!isPaused()) onUtterance(text,ended)
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                withContext(Dispatchers.Main) { onStatus(error.message ?: "Live voice error") }
                delay(1_500)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private suspend fun recordUtterance(isPaused: () -> Boolean): ByteArray {
        val channel = AudioFormat.CHANNEL_IN_MONO
        val format = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, channel, format)
        check(minBuf > 0) { "Microphone unavailable on this device." }
        val chunk = ByteArray(50 * BYTES_PER_MS)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, channel, format,
            maxOf(minBuf * 2, chunk.size * 2),
        )
        val focus = AudioFocusManager.forContext(context)
        focus.acquireDucking()
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED) { "Could not initialize microphone." }
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Could not start microphone." }
            val speech = ByteArrayOutputStream()
            val preRoll = PcmPreRoll()
            // Count captured PCM bytes so scheduling delays don't count as silence.
            var silentBytes = 0
            while (currentCoroutineContext().isActive && !isPaused()) {
                val count = recorder.read(chunk, 0, chunk.size)
                check(count > 0) { "Microphone read failed ($count)." }
                if (rms(chunk, count) >= SPEECH_THRESHOLD_RMS) {
                    if (speech.size() == 0) preRoll.drainTo(speech)
                    silentBytes = 0
                } else {
                    if (speech.size() == 0) {
                        preRoll.add(chunk, count)
                        continue
                    }
                    silentBytes += count
                }
                speech.write(chunk, 0, count)
                if (silentBytes >= SILENCE_STOP_MS * BYTES_PER_MS || speech.size() >= MAX_MS * BYTES_PER_MS) {
                    return speech.toByteArray()
                }
            }
            return ByteArray(0)
        } finally {
            try {
                if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            } finally {
                recorder.release()
                focus.release()
            }
        }
    }

    private fun rms(bytes: ByteArray, count: Int): Double {
        val samples = count / 2
        if (samples == 0) return 0.0
        var sum = 0.0
        for (i in 0 until samples) {
            val sample = (bytes[2 * i + 1].toInt() shl 8) or (bytes[2 * i].toInt() and 0xff)
            sum += sample.toDouble() * sample
        }
        return sqrt(sum / samples)
    }
}
