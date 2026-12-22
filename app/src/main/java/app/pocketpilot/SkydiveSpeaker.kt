package app.pocketpilot

import android.content.Context
import android.speech.tts.TextToSpeech
import java.util.Locale

class SkydiveSpeaker(context: Context) {
    private var ready = false
    private var pendingText: String? = null
    private var localeTag: String = "en-IN"

    private val tts = TextToSpeech(context.applicationContext) { status ->
        ready = (status == TextToSpeech.SUCCESS)
        if (ready) {
            applyLocale(localeTag)
            pendingText?.let {
                pendingText = null
                speak(it)
            }
        }
    }

    fun setLocale(tag: String) {
        localeTag = tag
        if (ready) applyLocale(tag)
    }

    private fun applyLocale(tag: String) {
        val loc = Locale.forLanguageTag(tag)
        val res = tts.setLanguage(loc)
        if (res == TextToSpeech.LANG_MISSING_DATA || res == TextToSpeech.LANG_NOT_SUPPORTED) {
            tts.setLanguage(Locale.ENGLISH)
        }
    }

    fun speak(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (!ready) {
            pendingText = clean
            return
        }
        tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "skydive_${System.currentTimeMillis()}")
    }

    fun stop() {
        pendingText = null
        runCatching { tts.stop() }
    }

    fun shutdown() {
        pendingText = null
        runCatching {
            tts.stop()
            tts.shutdown()
        }
    }
}
