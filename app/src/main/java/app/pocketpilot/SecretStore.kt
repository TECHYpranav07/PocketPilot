package app.pocketpilot

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

object SecretStore {
    private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
    private const val GROQ_KEY_ALIAS = "pocketpilot_groq_key"
    private const val GEMINI_KEY_ALIAS = "pocketpilot_gemini_key"
    private const val VISUAL_AUTH_ALIAS = "pocketpilot_visual_auth"
    private const val PREFS_NAME = "pilot_secure"
    private const val KEY_GROQ_CIPHER = "groq_key_cipher"
    private const val KEY_GROQ_IV = "groq_key_iv"
    private const val KEY_GEMINI_CIPHER = "gemini_key_cipher"
    private const val KEY_GEMINI_IV = "gemini_key_iv"
    private const val KEY_VISUAL_REFRESH_CIPHER = "visual_refresh_cipher"
    private const val KEY_VISUAL_REFRESH_IV = "visual_refresh_iv"
    private const val KEY_VISUAL_ACCESS_CIPHER = "visual_access_cipher"
    private const val KEY_VISUAL_ACCESS_IV = "visual_access_iv"
    private const val KEY_VISUAL_DEVICE_ID = "visual_device_id"
    private const val KEY_VISUAL_ACCESS_EXP = "visual_access_exp_ms"
    private const val KEY_VISUAL_PAIRED_ORIGIN = "visual_paired_origin"

    const val DEFAULT_STT_MODEL = "whisper-large-v3-turbo"
    const val DEFAULT_CHAT_MODEL = "openai/gpt-oss-20b"
    const val DEFAULT_VISION_MODEL = "qwen/qwen3.8-27b"
    const val DEFAULT_FALLBACK_MODELS = "openai/gpt-oss-120b,qwen/qwen3.8-27b"

    const val DEFAULT_GEMINI_CHAT_MODEL = "gemini-2.5-flash"
    const val DEFAULT_GEMINI_AUDIO_MODEL = "gemini-2.5-flash"
    const val DEFAULT_GEMINI_VISION_MODEL = "gemini-2.5-flash"
    const val DEFAULT_GEMINI_FALLBACK_MODELS = "gemini-3.1-flash-lite,gemini-3.5-flash-lite"

    private const val PREF_PROVIDER = "active_ai_provider"
    private const val PREF_STT_MODEL = "groq_stt_model"
    private const val PREF_CHAT_MODEL = "groq_chat_model"
    private const val PREF_VISION_MODEL = "groq_vision_model"
    private const val PREF_FALLBACK_MODELS = "groq_fallback_models"

    private const val PREF_GEMINI_CHAT_MODEL = "gemini_chat_model"
    private const val PREF_GEMINI_AUDIO_MODEL = "gemini_audio_model"
    private const val PREF_GEMINI_VISION_MODEL = "gemini_vision_model"
    private const val PREF_GEMINI_FALLBACK_MODELS = "gemini_fallback_models"

    private const val PREF_USE_GROQ_VOICE = "use_groq_voice"
    private const val PREF_TTS_ENABLED = "tts_enabled"
    private const val PREF_CONFIRM_EVERY_DO = "confirm_every_do_step"
    private const val PREF_SKYDIVE_MODE = "skydive_mode"
    private const val PREF_AUTO_LAUNCH_APPS = "auto_launch_apps"

    private fun getOrCreateKey(alias: String): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun securePrefs(context: Context) =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun saveSecret(
        context: Context,
        alias: String,
        cipherKey: String,
        ivKey: String,
        rawKey: String,
    ): Result<Unit> {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            securePrefs(context).edit().remove(cipherKey).remove(ivKey).apply()
            return Result.success(Unit)
        }
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey(alias))
            val encrypted = cipher.doFinal(trimmed.toByteArray(Charsets.UTF_8))
            val iv = cipher.iv
            securePrefs(context).edit()
                .putString(cipherKey, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putString(ivKey, Base64.encodeToString(iv, Base64.NO_WRAP))
                .apply()
        }
    }

    private fun loadSecret(context: Context, alias: String, cipherKey: String, ivKey: String): String {
        val prefs = securePrefs(context)
        val cipherB64 = prefs.getString(cipherKey, null) ?: return ""
        val ivB64 = prefs.getString(ivKey, null) ?: return ""
        return runCatching {
            val encrypted = Base64.decode(cipherB64, Base64.NO_WRAP)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(alias), GCMParameterSpec(128, iv))
            String(cipher.doFinal(encrypted), Charsets.UTF_8)
        }.getOrDefault("")
    }

    fun saveGroqKey(context: Context, rawKey: String): Result<Unit> =
        saveSecret(context, GROQ_KEY_ALIAS, KEY_GROQ_CIPHER, KEY_GROQ_IV, rawKey)

    fun loadGroqKey(context: Context): String =
        loadSecret(context, GROQ_KEY_ALIAS, KEY_GROQ_CIPHER, KEY_GROQ_IV)

    fun hasGroqKey(context: Context): Boolean = loadGroqKey(context).isNotBlank()

    fun clearGroqKey(context: Context) {
        securePrefs(context).edit().remove(KEY_GROQ_CIPHER).remove(KEY_GROQ_IV).apply()
    }

    fun saveGeminiKey(context: Context, rawKey: String): Result<Unit> =
        saveSecret(context, GEMINI_KEY_ALIAS, KEY_GEMINI_CIPHER, KEY_GEMINI_IV, rawKey)

    fun loadGeminiKey(context: Context): String =
        loadSecret(context, GEMINI_KEY_ALIAS, KEY_GEMINI_CIPHER, KEY_GEMINI_IV)

    fun hasGeminiKey(context: Context): Boolean = loadGeminiKey(context).isNotBlank()

    fun clearGeminiKey(context: Context) {
        securePrefs(context).edit().remove(KEY_GEMINI_CIPHER).remove(KEY_GEMINI_IV).apply()
    }

    data class VisualAuthCredentials(
        val deviceId: String,
        val refreshToken: String,
        val accessToken: String,
        val accessExpiresAtMs: Long,
        val pairedOrigin: String,
    ) {
        fun isPairedFor(origin: String): Boolean =
            deviceId.isNotBlank() && refreshToken.isNotBlank() && pairedOrigin == origin

        fun isAccessTokenValid(nowMs: Long = System.currentTimeMillis()): Boolean =
            accessToken.isNotBlank() && accessExpiresAtMs - nowMs > 60_000L
    }

    fun saveVisualPairing(
        context: Context,
        deviceId: String,
        refreshToken: String,
        accessToken: String,
        accessExpiresAtMs: Long,
        pairedOrigin: String,
    ): Result<Unit> {
        val r1 = saveSecret(context, VISUAL_AUTH_ALIAS, KEY_VISUAL_REFRESH_CIPHER, KEY_VISUAL_REFRESH_IV, refreshToken)
        if (r1.isFailure) return r1
        val r2 = saveSecret(context, VISUAL_AUTH_ALIAS, KEY_VISUAL_ACCESS_CIPHER, KEY_VISUAL_ACCESS_IV, accessToken)
        if (r2.isFailure) return r2
        securePrefs(context).edit()
            .putString(KEY_VISUAL_DEVICE_ID, deviceId.trim())
            .putLong(KEY_VISUAL_ACCESS_EXP, accessExpiresAtMs)
            .putString(KEY_VISUAL_PAIRED_ORIGIN, pairedOrigin.trim())
            .apply()
        return Result.success(Unit)
    }

    fun loadVisualPairing(context: Context): VisualAuthCredentials? {
        val prefs = securePrefs(context)
        val deviceId = prefs.getString(KEY_VISUAL_DEVICE_ID, null).orEmpty()
        val origin = prefs.getString(KEY_VISUAL_PAIRED_ORIGIN, null).orEmpty()
        if (deviceId.isBlank() || origin.isBlank()) return null
        val refresh = loadSecret(context, VISUAL_AUTH_ALIAS, KEY_VISUAL_REFRESH_CIPHER, KEY_VISUAL_REFRESH_IV)
        if (refresh.isBlank()) return null
        val access = loadSecret(context, VISUAL_AUTH_ALIAS, KEY_VISUAL_ACCESS_CIPHER, KEY_VISUAL_ACCESS_IV)
        val exp = prefs.getLong(KEY_VISUAL_ACCESS_EXP, 0L)
        return VisualAuthCredentials(deviceId, refresh, access, exp, origin)
    }

    fun clearVisualPairing(context: Context) {
        securePrefs(context).edit()
            .remove(KEY_VISUAL_DEVICE_ID)
            .remove(KEY_VISUAL_ACCESS_EXP)
            .remove(KEY_VISUAL_PAIRED_ORIGIN)
            .remove(KEY_VISUAL_REFRESH_CIPHER)
            .remove(KEY_VISUAL_REFRESH_IV)
            .remove(KEY_VISUAL_ACCESS_CIPHER)
            .remove(KEY_VISUAL_ACCESS_IV)
            .apply()
    }

    fun clearAll(context: Context) {
        securePrefs(context).edit().clear().apply()
        GeminiClient.resetTokenCounters()
        runCatching {
            val ks = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
            if (ks.containsAlias(GROQ_KEY_ALIAS)) ks.deleteEntry(GROQ_KEY_ALIAS)
            if (ks.containsAlias(GEMINI_KEY_ALIAS)) ks.deleteEntry(GEMINI_KEY_ALIAS)
            if (ks.containsAlias(VISUAL_AUTH_ALIAS)) ks.deleteEntry(VISUAL_AUTH_ALIAS)
        }
    }

    fun setActiveProvider(context: Context, provider: AiProvider) {
        context.store().edit().putString(PREF_PROVIDER, provider.name).apply()
    }

    fun saveModels(context: Context, stt: String, chat: String, vision: String) {
        context.store().edit()
            .putString(PREF_STT_MODEL, stt.trim().ifEmpty { DEFAULT_STT_MODEL })
            .putString(PREF_CHAT_MODEL, chat.trim().ifEmpty { DEFAULT_CHAT_MODEL })
            .putString(PREF_VISION_MODEL, vision.trim().ifEmpty { DEFAULT_VISION_MODEL })
            .apply()
    }

    fun saveFallbackModels(context: Context, csv: String) {
        val clean = csv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")
        context.store().edit().putString(PREF_FALLBACK_MODELS, clean.ifEmpty { DEFAULT_FALLBACK_MODELS }).apply()
    }

    fun saveGeminiModels(context: Context, chat: String, audio: String, vision: String, fallbacksCsv: String) {
        val cleanFallback = fallbacksCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")
        context.store().edit()
            .putString(PREF_GEMINI_CHAT_MODEL, chat.trim().ifEmpty { DEFAULT_GEMINI_CHAT_MODEL })
            .putString(PREF_GEMINI_AUDIO_MODEL, audio.trim().ifEmpty { DEFAULT_GEMINI_AUDIO_MODEL })
            .putString(PREF_GEMINI_VISION_MODEL, vision.trim().ifEmpty { DEFAULT_GEMINI_VISION_MODEL })
            .putString(PREF_GEMINI_FALLBACK_MODELS, cleanFallback.ifEmpty { DEFAULT_GEMINI_FALLBACK_MODELS })
            .apply()
    }

    fun setUseGroqVoice(context: Context, enabled: Boolean) {
        context.store().edit().putBoolean(PREF_USE_GROQ_VOICE, enabled).apply()
    }

    fun setTtsEnabled(context: Context, enabled: Boolean) {
        context.store().edit().putBoolean(PREF_TTS_ENABLED, enabled).apply()
    }

    fun setConfirmEveryDoStep(context: Context, enabled: Boolean) {
        context.store().edit().putBoolean(PREF_CONFIRM_EVERY_DO, enabled).apply()
    }

    fun setSkydiveMode(context: Context, mode: SkydiveMode) {
        context.store().edit().putString(PREF_SKYDIVE_MODE, mode.name).apply()
    }

    fun setAutoLaunchApps(context: Context, enabled: Boolean) {
        context.store().edit().putBoolean(PREF_AUTO_LAUNCH_APPS, enabled).apply()
    }

    internal fun ensureV14Defaults(context: Context) {
        val prefs = context.store()
        if (prefs.getBoolean("migrated_v14_defaults", false)) return
        val editor = prefs.edit()
        val oldChat = prefs.getString(PREF_GEMINI_CHAT_MODEL, null)
        if (oldChat == null || oldChat == "gemini-3.1-flash-lite" || oldChat == "gemini-3.5-flash-lite") {
            editor.putString(PREF_GEMINI_CHAT_MODEL, DEFAULT_GEMINI_CHAT_MODEL)
        }
        val oldAudio = prefs.getString(PREF_GEMINI_AUDIO_MODEL, null)
        if (oldAudio == null || oldAudio == "gemini-3.5-flash-lite" || oldAudio == "gemini-3.1-flash-lite") {
            editor.putString(PREF_GEMINI_AUDIO_MODEL, DEFAULT_GEMINI_AUDIO_MODEL)
        }
        val oldVision = prefs.getString(PREF_GEMINI_VISION_MODEL, null)
        if (oldVision == null || oldVision == "gemini-3.5-flash-lite" || oldVision == "gemini-3.1-flash-lite") {
            editor.putString(PREF_GEMINI_VISION_MODEL, DEFAULT_GEMINI_VISION_MODEL)
        }
        val oldFallbacks = prefs.getString(PREF_GEMINI_FALLBACK_MODELS, null)
        if (oldFallbacks == null || oldFallbacks == "gemini-2.5-flash,gemini-3.5-flash-lite") {
            editor.putString(PREF_GEMINI_FALLBACK_MODELS, DEFAULT_GEMINI_FALLBACK_MODELS)
        }
        if (!prefs.getBoolean("voice_fast_streaming_v14", false)) {
            editor.putBoolean(PREF_USE_GROQ_VOICE, false)
            editor.putBoolean("voice_fast_streaming_v14", true)
        }
        editor.putString(PREF_SKYDIVE_MODE, SkydiveMode.DO.name)
        editor.putBoolean("migrated_v14_defaults", true)
        editor.apply()
    }
}

fun Context.activeProvider(): AiProvider {
    val saved = store().getString("active_ai_provider", null)
    return when {
        saved == AiProvider.GEMINI.name -> AiProvider.GEMINI
        saved == AiProvider.GROQ.name -> AiProvider.GROQ
        SecretStore.hasGeminiKey(this) -> AiProvider.GEMINI
        SecretStore.hasGroqKey(this) -> AiProvider.GROQ
        else -> AiProvider.GEMINI
    }
}

fun Context.activeApiKey(): String = when (activeProvider()) {
    AiProvider.GEMINI -> SecretStore.loadGeminiKey(this)
    AiProvider.GROQ -> SecretStore.loadGroqKey(this)
}

fun Context.hasActiveApiKey(): Boolean = activeApiKey().isNotBlank()

fun Context.activeChatModel(): String = when (activeProvider()) {
    AiProvider.GEMINI -> geminiChatModel()
    AiProvider.GROQ -> groqChatModel()
}

fun Context.activeAudioModel(): String = when (activeProvider()) {
    AiProvider.GEMINI -> geminiAudioModel()
    AiProvider.GROQ -> groqSttModel()
}

fun Context.activeVisionModel(): String = when (activeProvider()) {
    AiProvider.GEMINI -> geminiVisionModel()
    AiProvider.GROQ -> groqVisionModel()
}

fun Context.activeFallbackModels(): List<String> = when (activeProvider()) {
    AiProvider.GEMINI -> geminiFallbackModels()
    AiProvider.GROQ -> groqFallbackModels()
}

fun Context.autoLaunchApps(): Boolean = store().getBoolean("auto_launch_apps", true)

fun Context.skydiveMode(): SkydiveMode {
    SecretStore.ensureV14Defaults(this)
    return if (store().getString("skydive_mode", SkydiveMode.DO.name) == SkydiveMode.SHOW.name) {
        SkydiveMode.SHOW
    } else {
        SkydiveMode.DO
    }
}

fun Context.groqSttModel(): String =
    store().getString("groq_stt_model", SecretStore.DEFAULT_STT_MODEL)
        ?.takeIf { it.isNotBlank() } ?: SecretStore.DEFAULT_STT_MODEL

fun Context.groqChatModel(): String =
    store().getString("groq_chat_model", SecretStore.DEFAULT_CHAT_MODEL)
        ?.takeIf { it.isNotBlank() } ?: SecretStore.DEFAULT_CHAT_MODEL

fun Context.groqVisionModel(): String =
    store().getString("groq_vision_model", SecretStore.DEFAULT_VISION_MODEL)
        ?.takeIf { it.isNotBlank() } ?: SecretStore.DEFAULT_VISION_MODEL

fun Context.groqFallbackModelsCsv(): String {
    val saved = store().getString("groq_fallback_models", SecretStore.DEFAULT_FALLBACK_MODELS)
        ?.takeIf { it.isNotBlank() } ?: return SecretStore.DEFAULT_FALLBACK_MODELS
    val parsed = saved.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    if (saved == "llama-3.3-70b-versatile,llama-3.1-8b-instant" ||
        parsed.isEmpty() ||
        parsed.all { it.startsWith("llama-3.") }
    ) {
        return SecretStore.DEFAULT_FALLBACK_MODELS
    }
    return saved
}

fun Context.groqFallbackModels(): List<String> =
    groqFallbackModelsCsv().split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

fun Context.geminiChatModel(): String {
    SecretStore.ensureV14Defaults(this)
    return store().getString("gemini_chat_model", SecretStore.DEFAULT_GEMINI_CHAT_MODEL)
        ?.takeIf { it.isNotBlank() } ?: SecretStore.DEFAULT_GEMINI_CHAT_MODEL
}

fun Context.geminiAudioModel(): String {
    SecretStore.ensureV14Defaults(this)
    return store().getString("gemini_audio_model", SecretStore.DEFAULT_GEMINI_AUDIO_MODEL)
        ?.takeIf { it.isNotBlank() } ?: SecretStore.DEFAULT_GEMINI_AUDIO_MODEL
}

fun Context.geminiVisionModel(): String {
    SecretStore.ensureV14Defaults(this)
    return store().getString("gemini_vision_model", SecretStore.DEFAULT_GEMINI_VISION_MODEL)
        ?.takeIf { it.isNotBlank() } ?: SecretStore.DEFAULT_GEMINI_VISION_MODEL
}

fun Context.geminiFallbackModelsCsv(): String {
    SecretStore.ensureV14Defaults(this)
    return store().getString("gemini_fallback_models", SecretStore.DEFAULT_GEMINI_FALLBACK_MODELS)
        ?.takeIf { it.isNotBlank() } ?: SecretStore.DEFAULT_GEMINI_FALLBACK_MODELS
}

fun Context.geminiFallbackModels(): List<String> =
    geminiFallbackModelsCsv().split(",").map { it.trim() }.filter { it.isNotEmpty() }.distinct()

fun Context.useGroqVoice(): Boolean {
    SecretStore.ensureV14Defaults(this)
    return store().getBoolean("use_groq_voice", false)
}
fun Context.ttsEnabled(): Boolean = store().getBoolean("tts_enabled", false)
fun Context.confirmEveryDoStep(): Boolean = store().getBoolean("confirm_every_do_step", false)
