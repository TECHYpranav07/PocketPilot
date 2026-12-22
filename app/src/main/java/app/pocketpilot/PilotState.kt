package app.pocketpilot

import android.app.Application
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.SystemClock
import android.util.Base64
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.*
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime

class PilotState(private val app: Application) : AndroidViewModel(app) {
    var tab by mutableStateOf(0)
    var input by mutableStateOf("")
    var notice by mutableStateOf("")
    var actions by mutableStateOf<List<Action>>(emptyList())
    var apps by mutableStateOf<List<AppTarget>>(emptyList())
    var chosen by mutableStateOf<AppTarget?>(null)
    var source by mutableStateOf("")
    var busy by mutableStateOf(false)
    var hindi by mutableStateOf(app.store().getBoolean("hindi", false))
    var conversation by mutableStateOf(false)
    var pins by mutableStateOf(app.items("pins"))
    var notes by mutableStateOf(app.items("notes"))
    var documents by mutableStateOf(app.items("documents"))
    var history by mutableStateOf(app.items("history"))
    var rememberHistory by mutableStateOf(app.store().getBoolean("history_on", false))
    var started by mutableStateOf<Long?>(null)
    var stage by mutableStateOf("")
    var revision by mutableIntStateOf(0)
    var lastAction: Action? = null

    // Skydive & AI provider state
    var skydiveMode by mutableStateOf(app.skydiveMode())
    var aiProvider by mutableStateOf(app.activeProvider())
    var hasGeminiKey by mutableStateOf(SecretStore.hasGeminiKey(app))
    var hasGroqKey by mutableStateOf(SecretStore.hasGroqKey(app))
    val hasActiveKey: Boolean
        get() = if (aiProvider == AiProvider.GEMINI) hasGeminiKey else hasGroqKey
    var useGroqVoice by mutableStateOf(app.useGroqVoice())
    var ttsEnabled by mutableStateOf(app.ttsEnabled())
    var confirmEveryDoStep by mutableStateOf(app.confirmEveryDoStep())
    var autoLaunchApps by mutableStateOf(app.autoLaunchApps())
    var autoLaunchToken by mutableIntStateOf(0)
    var groqSttModel by mutableStateOf(app.groqSttModel())
    var groqChatModel by mutableStateOf(app.groqChatModel())
    var groqVisionModel by mutableStateOf(app.groqVisionModel())
    var groqFallbackModelsCsv by mutableStateOf(app.groqFallbackModelsCsv())
    var geminiChatModel by mutableStateOf(app.geminiChatModel())
    var geminiAudioModel by mutableStateOf(app.geminiAudioModel())
    var geminiVisionModel by mutableStateOf(app.geminiVisionModel())
    var geminiFallbackModelsCsv by mutableStateOf(app.geminiFallbackModelsCsv())
    var geminiTestStatus by mutableStateOf("")
    var groqTestStatus by mutableStateOf("")
    var lastTokens by mutableIntStateOf(GeminiClient.lastTotalTokens)
    var sessionTokens by mutableIntStateOf(GeminiClient.sessionTotalTokens)
    var aiAnswer by mutableStateOf("")
    var lastImageUri by mutableStateOf<Uri?>(null)

    var alternatives by mutableStateOf<List<String>>(emptyList())
    var partial by mutableStateOf("")
    var locale by mutableStateOf(app.store().getString("locale", if (hindi) "hi-IN" else "en-IN") ?: "en-IN")

    private var job: Job? = null
    private var testJob: Job? = null
    private var bookmarkJob: Job? = null
    private var lookupId = 0
    @Volatile
    private var stopVoiceFlag = false

    fun updateSkydiveMode(mode: SkydiveMode) {
        skydiveMode = mode
        SecretStore.setSkydiveMode(app, mode)
        PilotService.activeInstance?.syncModeFromApp(mode)
    }

    fun updateAiProvider(provider: AiProvider) {
        aiProvider = provider
        SecretStore.setActiveProvider(app, provider)
    }

    fun refreshGroqState() {
        skydiveMode = app.skydiveMode()
        aiProvider = app.activeProvider()
        hasGeminiKey = SecretStore.hasGeminiKey(app)
        hasGroqKey = SecretStore.hasGroqKey(app)
        useGroqVoice = app.useGroqVoice()
        ttsEnabled = app.ttsEnabled()
        confirmEveryDoStep = app.confirmEveryDoStep()
        autoLaunchApps = app.autoLaunchApps()
        groqSttModel = app.groqSttModel()
        groqChatModel = app.groqChatModel()
        groqVisionModel = app.groqVisionModel()
        groqFallbackModelsCsv = app.groqFallbackModelsCsv()
        geminiChatModel = app.geminiChatModel()
        geminiAudioModel = app.geminiAudioModel()
        geminiVisionModel = app.geminiVisionModel()
        geminiFallbackModelsCsv = app.geminiFallbackModelsCsv()
        lastTokens = GeminiClient.lastTotalTokens
        sessionTokens = GeminiClient.sessionTotalTokens
    }

    fun saveGeminiKey(key: String) {
        val result = SecretStore.saveGeminiKey(app, key)
        hasGeminiKey = SecretStore.hasGeminiKey(app)
        if (hasGeminiKey) {
            aiProvider = AiProvider.GEMINI
            SecretStore.setActiveProvider(app, AiProvider.GEMINI)
        }
        geminiTestStatus = result.fold(
            onSuccess = { if (hasGeminiKey) "Gemini key encrypted & saved locally." else "Gemini API key cleared." },
            onFailure = { "Could not store key securely: ${it.message ?: "Keystore error"}" },
        )
    }

    fun clearGeminiKey() {
        SecretStore.clearGeminiKey(app)
        hasGeminiKey = false
        geminiTestStatus = "Gemini API key removed."
    }

    fun saveGeminiModels(chat: String, audio: String, vision: String, fallbacksCsv: String) {
        SecretStore.saveGeminiModels(app, chat, audio, vision, fallbacksCsv)
        geminiChatModel = app.geminiChatModel()
        geminiAudioModel = app.geminiAudioModel()
        geminiVisionModel = app.geminiVisionModel()
        geminiFallbackModelsCsv = app.geminiFallbackModelsCsv()
        geminiTestStatus = "Gemini models saved."
    }

    fun resetGeminiModels() {
        saveGeminiModels(
            SecretStore.DEFAULT_GEMINI_CHAT_MODEL,
            SecretStore.DEFAULT_GEMINI_AUDIO_MODEL,
            SecretStore.DEFAULT_GEMINI_VISION_MODEL,
            SecretStore.DEFAULT_GEMINI_FALLBACK_MODELS,
        )
        geminiTestStatus = "Gemini models reset to defaults."
    }

    fun testGeminiKey() {
        val key = SecretStore.loadGeminiKey(app)
        if (key.isBlank()) {
            geminiTestStatus = "Save your Gemini API key first."
            return
        }
        testJob?.cancel()
        geminiTestStatus = "Testing Gemini…"
        testJob = viewModelScope.launch {
            val result = AiRouter.testConnection(AiProvider.GEMINI, key)
            geminiTestStatus = result.fold(
                onSuccess = { it },
                onFailure = { it.message ?: "Connection failed." },
            )
        }
    }

    fun saveGroqKey(key: String) {
        val result = SecretStore.saveGroqKey(app, key)
        hasGroqKey = SecretStore.hasGroqKey(app)
        groqTestStatus = result.fold(
            onSuccess = { if (hasGroqKey) "Key encrypted & saved locally." else "API key cleared." },
            onFailure = { "Could not store key securely: ${it.message ?: "Keystore error"}" },
        )
    }

    fun clearGroqKey() {
        SecretStore.clearGroqKey(app)
        hasGroqKey = false
        groqTestStatus = "API key removed."
    }

    fun saveGroqModels(stt: String, chat: String, vision: String, fallbacksCsv: String = groqFallbackModelsCsv) {
        SecretStore.saveModels(app, stt, chat, vision)
        SecretStore.saveFallbackModels(app, fallbacksCsv)
        groqSttModel = app.groqSttModel()
        groqChatModel = app.groqChatModel()
        groqVisionModel = app.groqVisionModel()
        groqFallbackModelsCsv = app.groqFallbackModelsCsv()
        groqTestStatus = "Model settings saved."
    }

    fun resetGroqModels() {
        saveGroqModels(
            SecretStore.DEFAULT_STT_MODEL,
            SecretStore.DEFAULT_CHAT_MODEL,
            SecretStore.DEFAULT_VISION_MODEL,
            SecretStore.DEFAULT_FALLBACK_MODELS,
        )
        groqTestStatus = "Models reset to defaults."
    }

    fun updateUseGroqVoice(enabled: Boolean) {
        useGroqVoice = enabled
        SecretStore.setUseGroqVoice(app, enabled)
    }

    fun updateTtsEnabled(enabled: Boolean) {
        ttsEnabled = enabled
        SecretStore.setTtsEnabled(app, enabled)
    }

    fun updateConfirmEveryDoStep(enabled: Boolean) {
        confirmEveryDoStep = enabled
        SecretStore.setConfirmEveryDoStep(app, enabled)
    }

    fun updateAutoLaunchApps(enabled: Boolean) {
        autoLaunchApps = enabled
        SecretStore.setAutoLaunchApps(app, enabled)
    }

    fun testGroqKey() {
        val key = SecretStore.loadGroqKey(app)
        if (key.isBlank()) {
            groqTestStatus = "Save your Groq API key first."
            return
        }
        testJob?.cancel()
        groqTestStatus = "Testing connection…"
        testJob = viewModelScope.launch {
            val result = GroqClient.testConnection(key)
            groqTestStatus = result.fold(
                onSuccess = { it },
                onFailure = { it.message ?: "Connection failed." },
            )
        }
    }

    fun bookmark(uri: Uri) {
        bookmarkJob?.cancel()
        bookmarkJob = viewModelScope.launch {
            val title = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                        ?.use { if (it.moveToFirst()) it.getString(0) else null }
                }.getOrNull() ?: "Saved file"
            }
            if (!isActive) return@launch
            documents = listOf("$uri\n$title") + documents.filterNot { it.substringBefore('\n') == uri.toString() }
            app.save("documents", documents)
        }
    }

    fun forgetDocument(item: String) {
        runCatching {
            app.contentResolver.releasePersistableUriPermission(Uri.parse(item.substringBefore('\n')), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        documents = documents - item
        app.save("documents", documents)
    }

    fun change(value: String) {
        alternatives = emptyList()
        input = value.take(8000)
        notice = ""
        aiAnswer = ""
        clearPlan()
    }

    fun clearPlan() {
        lookupId++
        actions = emptyList()
        chosen = null
        started = null
    }

    fun stop() {
        stopVoiceFlag = true
        job?.cancel()
        testJob?.cancel()
        bookmarkJob?.cancel()
        partial = ""
        job = null
        testJob = null
        bookmarkJob = null
        busy = false
        notice = ""
    }

    fun reloadApps() {
        viewModelScope.launch {
            apps = withContext(Dispatchers.IO) { app.apps() }
            val next = actions.firstOrNull()
            if (next?.kind == Kind.APP && chosen == null) {
                chosen = resolveApp(next.text)
                if (autoLaunchApps && actions.size == 1 && chosen != null) {
                    autoLaunchToken++
                }
            }
        }
    }

    private fun resolveApp(text: String): AppTarget? {
        val saved = app.store().getString("app_" + text.lowercase(), null)
        return apps.singleOrNull { it.component.flattenToString() == saved }
            ?: apps.singleOrNull { it.label.equals(text, true) }
    }

    fun review(value: String, start: Long = SystemClock.elapsedRealtimeNanos(), metric: String = "typed") {
        change(value)
        tab = 0
        val routine = app.store().getString("routine_" + input.trim().lowercase(), null)
        val steps = if (value.trim().equals("repeat", true)) listOfNotNull(lastAction) else Commands.plan(routine ?: input)
        if (steps.isEmpty()) {
            val label = input.trim().trimEnd('.', '?', '!')
            val original = input
            val request = ++lookupId
            if (label.isNotBlank() && label.length <= 60) {
                val activeName = if (aiProvider == AiProvider.GEMINI) "Gemini" else "Groq"
                notice = if (hasActiveKey) "Checking apps & $activeName…" else "Edit the text, or choose what to do with it."
                job = viewModelScope.launch {
                    if (apps.isEmpty()) apps = withContext(Dispatchers.IO) { app.apps() }
                    if (request != lookupId || input != original || tab != 0) return@launch
                    if (apps.any { it.label.equals(label, true) }) {
                        notice = ""
                        present(listOf(Action(Kind.APP, label)))
                        return@launch
                    }
                    if (hasActiveKey) {
                        planWithGroq(original, request)
                    }
                }
            } else if (hasActiveKey && original.isNotBlank()) {
                notice = "Thinking…"
                job = viewModelScope.launch { planWithGroq(original, request) }
            } else {
                notice = "Edit the text, or choose what to do with it."
            }
            return
        }
        present(steps)
        stage = metric
        started = start
    }

    private suspend fun planWithGroq(original: String, request: Int) {
        busy = true
        try {
            val provider = app.activeProvider()
            val apiKey = app.activeApiKey()
            val label = if (provider == AiProvider.GEMINI) "Gemini" else "Groq AI"
            if (apps.isEmpty()) apps = withContext(Dispatchers.IO) { app.apps() }
            val plan = SkydivePlanner.plan(
                userText = original,
                mode = skydiveMode,
                screen = null,
                installedApps = apps.map { it.label },
                apiKey = apiKey,
                chatModel = app.activeChatModel(),
                visionModel = app.activeVisionModel(),
                now = LocalDateTime.now(),
                provider = provider,
            )
            lastTokens = GeminiClient.lastTotalTokens
            sessionTokens = GeminiClient.sessionTotalTokens
            if (request != lookupId) return
            val actionSteps = plan.steps.filterIsInstance<SkydiveStep.AppAction>().map { it.action }
            if (actionSteps.isNotEmpty()) {
                notice = "Planned by $label"
                present(actionSteps)
            } else {
                val answer = plan.steps.joinToString("\n") { it.instruction }.ifBlank { plan.summary }
                aiAnswer = answer
                notice = "$label reply"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (request == lookupId) {
                notice = e.message ?: "AI planning failed. Try again."
            }
        } finally {
            if (request == lookupId) busy = false
        }
    }

    fun askVisionOnImage(question: String) {
        val uri = lastImageUri
        val prompt = question.trim().ifBlank { "Explain this image and list any actionable items." }
        if (!hasActiveKey) {
            notice = "Add your API key in Settings to use Vision."
            return
        }
        if (uri == null && source.isBlank()) {
            notice = "Choose a screenshot or paste text first."
            return
        }
        stop()
        busy = true
        aiAnswer = ""
        val provider = app.activeProvider()
        val label = if (provider == AiProvider.GEMINI) "Gemini Vision" else "Groq Vision"
        notice = "Analyzing with $label…"
        job = viewModelScope.launch {
            try {
                val imageB64 = if (uri != null) {
                    val encoded = encodeUriToBase64Jpeg(uri)
                    if (encoded == null) {
                        notice = "Could not load selected image. Re-select the screenshot and try again."
                        return@launch
                    }
                    encoded
                } else null
                val apiKey = app.activeApiKey()
                val safeOcr = redactSensitiveText(source.take(2500), isPassword = false)
                val fullPrompt = if (safeOcr.isNotBlank()) {
                    "$prompt\n\nOCR text:\n$safeOcr"
                } else {
                    prompt
                }
                val plan = SkydivePlanner.plan(
                    userText = fullPrompt,
                    mode = skydiveMode,
                    screen = null,
                    installedApps = apps.map { it.label },
                    apiKey = apiKey,
                    chatModel = app.activeChatModel(),
                    visionModel = app.activeVisionModel(),
                    imageBase64Jpeg = imageB64,
                    now = LocalDateTime.now(),
                    provider = provider,
                )
                lastTokens = GeminiClient.lastTotalTokens
                sessionTokens = GeminiClient.sessionTotalTokens
                val actionSteps = plan.steps.filterIsInstance<SkydiveStep.AppAction>().map { it.action }
                if (actionSteps.isNotEmpty()) {
                    present(actionSteps)
                }
                aiAnswer = plan.steps.filterIsInstance<SkydiveStep.SpeakAnswer>().joinToString("\n") { it.answer }
                    .ifBlank { plan.summary }
                notice = "$label ready"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                notice = e.message ?: "$label failed."
            } finally {
                if (isActive) busy = false
            }
        }
    }

    private suspend fun encodeUriToBase64Jpeg(uri: Uri): String? = withContext(Dispatchers.IO) {
        runCatching {
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, uri)) { decoder, info, _ ->
                val size = info.size
                decoder.setTargetSampleSize(maxOf(1, maxOf(size.width, size.height) / 720))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            try {
                val scaled = if (bitmap.width > 720) {
                    val ratio = 720f / bitmap.width
                    Bitmap.createScaledBitmap(bitmap, 720, maxOf(1, (bitmap.height * ratio).toInt()), true)
                } else {
                    bitmap
                }
                try {
                    val out = ByteArrayOutputStream()
                    if (!scaled.compress(Bitmap.CompressFormat.JPEG, 70, out)) {
                        return@runCatching null
                    }
                    Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                } finally {
                    if (scaled !== bitmap) scaled.recycle()
                }
            } finally {
                bitmap.recycle()
            }
        }.getOrNull()
    }

    fun present(plan: List<Action>) {
        actions = plan
        chosen = null
        val next = plan.firstOrNull() ?: return
        if (next.kind == Kind.APP) {
            if (apps.isEmpty()) {
                reloadApps()
            } else {
                chosen = resolveApp(next.text)
                if (autoLaunchApps && plan.size == 1 && chosen != null) {
                    autoLaunchToken++
                }
            }
        }
    }

    fun record(action: Action) {
        lastAction = action
        if (action.kind == Kind.APP && chosen != null) {
            app.store().edit().putString("app_" + action.text.lowercase(), chosen!!.component.flattenToString()).apply()
        }
        if (rememberHistory && input.isNotBlank() && source.isEmpty() && input != "repeat") {
            history = (listOf(input) + history).distinct().take(12)
            app.save("history", history)
        }
        notes = app.items("notes")
        revision++
        started = null
        present(actions.drop(1))
    }

    fun pin(value: String) {
        if (value in pins) {
            pins = pins - value
            app.store().edit().remove("routine_" + value.trim().lowercase()).apply()
        } else pins = listOf(value) + pins
        app.save("pins", pins)
    }

    fun nameRoutine(name: String, steps: String) {
        val key = name.trim().lowercase()
        if (key.length !in 2..40 || key == "repeat" || Commands.parse(key) != null ||
            pins.any { it.equals(key, true) } || Commands.plan(steps).isEmpty()
        ) {
            notice = "Choose a unique name and check the commands."
            return
        }
        app.store().edit().putString("routine_" + key, steps).apply()
        pin(name.trim())
        notice = "Saved · say “${name.trim()}”"
    }

    fun shared(content: String) {
        stop()
        clearPlan()
        aiAnswer = ""
        lastImageUri = null
        tab = 1
        source = content.take(8000)
        input = ""
    }

    fun scan(uri: Uri) {
        shared("")
        lastImageUri = uri
        busy = true
        notice = "Reading on device…"
        val start = SystemClock.elapsedRealtimeNanos()
        job = viewModelScope.launch {
            try {
                source = readImage(app, uri, hindi)
                notice = if (source.isBlank()) "No readable text. Try Groq Vision or a clearer image." else ""
                if (source.isNotBlank()) {
                    stage = "image"
                    started = start
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = "Couldn’t read this image. Choose a different image or paste text."
            } finally {
                if (isActive) busy = false
            }
        }
    }

    fun listen() {
        if (busy) {
            stopVoiceFlag = true
            return
        }
        tab = 0
        source = ""
        lastImageUri = null
        aiAnswer = ""
        clearPlan()
        alternatives = emptyList()
        partial = ""
        busy = true
        stopVoiceFlag = false
        val cloudMode = hasActiveKey && useGroqVoice
        notice = if (cloudMode) {
            if (aiProvider == AiProvider.GEMINI) "Listening (Gemini)…" else "Listening (Groq Whisper)…"
        } else "Connecting to speech service…"
        job = viewModelScope.launch {
            try {
                val result = if (cloudMode) {
                    GroqVoice(app).listen(
                        language = locale,
                        status = { notice = it },
                        partial = { partial = it },
                        stopRequested = { stopVoiceFlag },
                    )
                } else {
                    OnlineVoice(app).listen(locale, { notice = it }, { partial = it })
                }
                val text = result.choices.first()
                busy = false
                review(text, result.ended ?: SystemClock.elapsedRealtimeNanos(), "voice")
                if (result.ended == null) started = null
                alternatives = result.choices.drop(1)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (partial.isNotBlank() && partial != "Transcribing…") change(partial)
                notice = (e as? VoiceFailure)?.message ?: "Speech unavailable. Check your API key or Android speech service."
            } finally {
                if (isActive) {
                    busy = false
                    partial = ""
                }
            }
        }
    }
}
