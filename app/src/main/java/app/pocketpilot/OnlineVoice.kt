package app.pocketpilot

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.SystemClock
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

data class Transcript(val choices: List<String>, val ended: Long?)
class VoiceFailure(message: String) : Exception(message)

class OnlineVoice(private val context: Context) {
    suspend fun listen(language: String, status: (String) -> Unit, partial: (String) -> Unit): Transcript {
        val network = context.getSystemService(ConnectivityManager::class.java)
        if (network.getNetworkCapabilities(network.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) != true) {
            throw VoiceFailure("Connect to Wi-Fi or mobile data to use speech.")
        }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            throw VoiceFailure("Enable a speech recognition service in Android settings.")
        }
        val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
        val focus = AudioFocusManager.forContext(context)
        focus.acquireDucking()
        try {
            return withTimeoutOrNull(20000L) {
                suspendCancellableCoroutine { continuation ->
                    val listener = object : RecognitionListener {
                        var ended: Long? = null
                        override fun onReadyForSpeech(params: Bundle?) {
                            if (continuation.isActive) status("Listening…")
                        }
                        override fun onBeginningOfSpeech() {}
                        override fun onRmsChanged(rmsdB: Float) {}
                        override fun onBufferReceived(buffer: ByteArray?) {}
                        override fun onEvent(eventType: Int, params: Bundle?) {}
                        override fun onEndOfSpeech() {
                            ended = SystemClock.elapsedRealtimeNanos()
                            if (continuation.isActive) status("Finishing transcript…")
                        }
                        override fun onPartialResults(partialResults: Bundle?) {
                            if (!continuation.isActive) return
                            partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                ?.firstOrNull()?.takeIf(String::isNotBlank)?.let(partial)
                        }
                        override fun onResults(results: Bundle?) {
                            if (!continuation.isActive) return
                            val choices = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                .orEmpty().filter(String::isNotBlank).distinct().take(5)
                            if (choices.isEmpty()) onError(SpeechRecognizer.ERROR_NO_MATCH)
                            else continuation.resume(Transcript(choices, ended))
                        }
                        override fun onError(error: Int) {
                            if (!continuation.isActive) return
                            val message = when (error) {
                                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                                    "Speech service connection failed. Check your internet and retry."
                                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                                    "No clear result. Check the language or edit the text."
                                SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED, SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                                    "This language is unavailable. Try another language above."
                                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Microphone busy. Try again."
                                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Allow microphone access in Settings."
                                else -> "Speech service error ($error). Tap the mic to retry."
                            }
                            continuation.resumeWith(Result.failure(VoiceFailure(message)))
                        }
                    }
                    recognizer.setRecognitionListener(listener)
                    recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
                        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 5)
                        putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, false)
                    })
                }
            } ?: throw VoiceFailure("Speech timed out. Tap the mic to try again.")
        } finally {
            recognizer.destroy()
            focus.release()
        }
    }
}
