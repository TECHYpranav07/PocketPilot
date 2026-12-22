package app.pocketpilot

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

interface AudioFocusBackend {
    fun requestDucking(): Boolean
    fun abandon()
}

/**
 * Idempotent transient audio ducking controller (equivalent to Skydive's dictation-ducking).
 * Pure Kotlin so lifecycle invariants can be verified directly on the JVM.
 */
class AudioFocusController(private val backend: AudioFocusBackend) {
    private val lock = Any()
    private var held = false

    fun acquireDucking(): Boolean = synchronized(lock) {
        if (held) return true
        val granted = backend.requestDucking()
        if (granted) held = true
        granted
    }

    fun release() = synchronized(lock) {
        if (!held) return
        held = false
        backend.abandon()
    }

    fun isHeld(): Boolean = synchronized(lock) { held }
}

private class AndroidAudioFocusBackend(context: Context) : AudioFocusBackend {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)
    private var activeRequest: AudioFocusRequest? = null

    override fun requestDucking(): Boolean {
        val manager = audioManager ?: return false
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ASSISTANT)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(false)
            .setAcceptsDelayedFocusGain(false)
            .build()
        val granted = runCatching {
            manager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }.getOrDefault(false)
        if (granted) {
            activeRequest = request
        }
        return granted
    }

    override fun abandon() {
        val manager = audioManager ?: return
        val request = activeRequest ?: return
        activeRequest = null
        runCatching { manager.abandonAudioFocusRequest(request) }
    }
}

object AudioFocusManager {
    fun forContext(context: Context): AudioFocusController =
        AudioFocusController(AndroidAudioFocusBackend(context))
}

inline fun <T> AudioFocusController.withDucking(block: () -> T): T {
    acquireDucking()
    return try {
        block()
    } finally {
        release()
    }
}
