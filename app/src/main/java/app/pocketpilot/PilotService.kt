package app.pocketpilot

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import kotlinx.coroutines.*
import java.time.LocalDateTime

class VoiceEntry : Activity() {
    companion object {
        private var requestedAt = -10000L
        fun consumeRequest(): Boolean {
            val elapsed = android.os.SystemClock.elapsedRealtime() - requestedAt
            requestedAt = -10000L
            return elapsed in 0L..3000L
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedAt = android.os.SystemClock.elapsedRealtime()
        startActivity(
            Intent(this, MainActivity::class.java).setAction("app.pocketpilot.SPEAK")
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        )
        finish()
    }
}

class PilotService : Service() {
    companion object {
        private const val MAX_AGENT_STEPS = 12

        @Volatile
        var activeInstance: PilotService? = null
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val runtime = AgentRuntime()
    private val memory = GoalSession()
    private fun nowMs() = android.os.SystemClock.elapsedRealtime()
    private var overlay: SkydiveOverlay? = null
    private var speaker: SkydiveSpeaker? = null
    private var activeJob: Job? = null
    private var liveJob: Job? = null
    private var currentMode: SkydiveMode = SkydiveMode.DO
    private var confirmDeferred: CompletableDeferred<Boolean>? = null
    private var awaitingConfirm: Boolean = false
    private var liveActive: Boolean = false
    @Volatile
    private var livePaused: Boolean = false
    private var cachedApps: List<AppTarget> = emptyList()
    @Volatile
    private var stopVoiceFlag = false

    override fun onBind(intent: Intent?) = null

    private fun transition(next: AgentRuntimeState) {
        runtime.transition(next)
        when (next) {
            AgentRuntimeState.PLANNING, AgentRuntimeState.EXECUTING, AgentRuntimeState.VERIFYING ->
                overlay?.setWorking(true)
            else -> overlay?.setWorking(false)
        }
    }

    private fun restoreReadyState() {
        transition(if (liveActive) AgentRuntimeState.LISTENING else AgentRuntimeState.IDLE)
    }

    fun syncModeFromApp(mode: SkydiveMode) {
        scope.launch {
            stopAll(stopLive = false)
            currentMode = mode
            overlay?.setMode(mode)
            overlay?.setStatus(
                if (mode == SkydiveMode.SHOW) "Show mode · highlights guidance only"
                else "Do mode · live multi-step agent ready",
            )
        }
    }

    override fun onCreate() {
        super.onCreate()
        activeInstance = this
        currentMode = skydiveMode()
        speaker = SkydiveSpeaker(this)
        PilotAccessibilityService.onScreenChanged = {
            scope.launch {
                if (!awaitingConfirm && activeJob?.isActive != true) overlay?.clearHighlight()
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop" || !Settings.canDrawOverlays(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!startForegroundSafe()) {
            stopSelf()
            return START_NOT_STICKY
        }
        currentMode = skydiveMode()
        val ui = ensureOverlay()
        ui.setMode(currentMode)
        ui.setLiveActive(liveActive)
        when (intent?.action) {
            "agent" -> {
                ui.showPanel()
                val request = intent.getStringExtra("goal").orEmpty().trim()
                if (request.isNotEmpty()) {
                    stopAll(false)
                    activeJob = scope.launch {
                        delay(250)
                        runAgentGoal(request,false)
                    }
                }
            }
            "skydive" -> ui.showPanel()
            else -> ui.showBubble()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundSafe(): Boolean {
        return runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel("pilot", "Assistant controls", NotificationManager.IMPORTANCE_LOW),
            )
            val stopIntent = PendingIntent.getService(
                this,
                1,
                Intent(this, PilotService::class.java).setAction("stop"),
                PendingIntent.FLAG_IMMUTABLE,
            )
            val notification = Notification.Builder(this, "pilot")
                .setSmallIcon(R.drawable.pilot)
                .setContentTitle("PocketPilot Skydive")
                .setContentText(if (liveActive) "Live listening active" else "Floating assistant ready")
                .setOngoing(true)
                .addAction(Notification.Action.Builder(null, "Stop", stopIntent).build())
                .build()

            if (Build.VERSION.SDK_INT >= 34) {
                val hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                val fgsType = if (hasMic) {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                } else {
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
                }
                startForeground(5, notification, fgsType)
            } else {
                startForeground(5, notification)
            }
        }.isSuccess
    }

    private fun ensureOverlay(): SkydiveOverlay {
        overlay?.let { return it }
        return SkydiveOverlay(
            context = this,
            onModeChange = { mode ->
                stopAll(stopLive = false)
                currentMode = mode
                SecretStore.setSkydiveMode(this, mode)
                overlay?.setStatus(
                    if (mode == SkydiveMode.SHOW) "Show mode · highlights guidance only"
                    else "Do mode · safe steps auto-run, sensitive steps confirm",
                )
            },
            onLiveToggle = { toggleLiveMode() },
            onMicTap = { toggleVoiceOnce() },
            onSeeScreen = { startAgentGoal("What is on my screen?", forceVision = true) },
            onConfirm = { resolveConfirmation(true) },
            onCancelPending = { resolveConfirmation(false) },
            onStopAll = { stopAll(stopLive = true) },
            onCloseService = { stopSelf() },
        ).also { overlay = it }
    }

    private fun resolveConfirmation(approved: Boolean) {
        if (!awaitingConfirm) return
        val deferred = confirmDeferred
        awaitingConfirm = false
        confirmDeferred = null
        overlay?.hideConfirm()
        if (deferred != null) {
            deferred.complete(approved)
        } else {
            overlay?.setStatus(if (approved) "Ready" else "Cancelled")
        }
    }

    private fun toggleLiveMode() {
        if (liveActive) {
            stopLiveMode()
            overlay?.setStatus("Live mode off")
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            overlay?.setStatus("Allow microphone permission inside PocketPilot first.")
            return
        }
        if (useGroqVoice() && !hasActiveApiKey()) {
            overlay?.setStatus("Add your API key in Settings for cloud voice.")
            return
        }
        if (!startForegroundSafe()) {
            overlay?.setStatus("Allow microphone permission to start Live.")
            return
        }
        stopAll(stopLive = true)
        liveActive = true
        livePaused = false
        restoreReadyState()
        overlay?.setLiveActive(true)
        overlay?.setStatus("Listening…")
        startForegroundSafe()
        val locale = store().getString("locale", "en-IN") ?: "en-IN"
        speaker?.setLocale(locale)

        liveJob = scope.launch {
            try {
                LiveVoiceListener(this@PilotService).runLoop(
                    language = locale,
                    isPaused = { livePaused },
                    onStatus = { status ->
                        if (activeJob?.isActive != true && !awaitingConfirm) {
                            overlay?.setStatus(status)
                        }
                    },
                    onUtterance = ::handleLiveUtterance,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                overlay?.setStatus(e.message ?: "Live listening stopped.")
            } finally {
                if (isActive) {
                    liveActive = false
                    livePaused = false
                    overlay?.setLiveActive(false)
                    if (runtime.state == AgentRuntimeState.LISTENING) restoreReadyState()
                }
            }
        }
    }

    private fun stopLiveMode() {
        liveActive = false
        livePaused = false
        liveJob?.cancel()
        liveJob = null
        overlay?.setLiveActive(false)
        if (runtime.state == AgentRuntimeState.LISTENING) restoreReadyState()
    }

    private fun handleLiveUtterance(heard: String, ended: Long?) {
        val decision = parseVoiceDecision(heard)
        if (decision == VoiceConfirmDecision.STOP) {
            stopAll(stopLive = true)
            overlay?.setStatus("Stopped by voice")
            return
        }
        if (awaitingConfirm) {
            when (decision) {
                VoiceConfirmDecision.CONFIRM -> {
                    overlay?.setStatus("Confirmed by voice")
                    resolveConfirmation(true)
                    return
                }
                VoiceConfirmDecision.CANCEL -> {
                    overlay?.setStatus("Cancelled by voice")
                    resolveConfirmation(false)
                    return
                }
                else -> {
                    overlay?.setStatus("Say “confirm” or “cancel”, or tap the button.")
                    return
                }
            }
        }
        overlay?.setStatus("Heard: “$heard”")
        startAgentGoal(heard, false, ended)
    }

    private fun toggleVoiceOnce() {
        if (liveActive) {
            stopLiveMode()
            overlay?.setStatus("Live mode off")
            return
        }
        if (activeJob?.isActive == true) {
            stopAll(stopLive = false)
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            overlay?.setStatus("Allow microphone permission inside PocketPilot first.")
            return
        }
        if (!startForegroundSafe()) {
            overlay?.setStatus("Android blocked microphone foreground mode. Re-open PocketPilot to retry.")
            return
        }
        stopAll(stopLive = false)
        stopVoiceFlag = false
        val locale = store().getString("locale", "en-IN") ?: "en-IN"
        speaker?.setLocale(locale)
        transition(AgentRuntimeState.LISTENING)
        overlay?.setListening(true)
        activeJob = scope.launch {
            try {
                val useCloudVoice = hasActiveApiKey() && useGroqVoice()
                val transcript = if (useCloudVoice) {
                    GroqVoice(this@PilotService).listen(
                        language = locale,
                        status = { overlay?.setStatus(it) },
                        partial = { overlay?.setStatus(it) },
                        stopRequested = { stopVoiceFlag },
                    )
                } else {
                    OnlineVoice(this@PilotService).listen(
                        language = locale,
                        status = { overlay?.setStatus(it) },
                        partial = { overlay?.setStatus(it) },
                    )
                }
                overlay?.setListening(false)
                val heard = transcript.choices.first()
                if (parseVoiceDecision(heard) == VoiceConfirmDecision.STOP) {
                    transition(AgentRuntimeState.STOPPED)
                    overlay?.setStatus("Stopped")
                    return@launch
                }
                overlay?.setStatus("Heard: “$heard”")
                runAgentGoal(heard, false, transcript.ended)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                overlay?.setStatus((e as? VoiceFailure)?.message ?: "Voice failed. Try typing below.")
            } finally {
                if (isActive) {
                    overlay?.setListening(false)
                    if (runtime.state == AgentRuntimeState.LISTENING) restoreReadyState()
                }
            }
        }
    }

    private fun startAgentGoal(goal: String, forceVision: Boolean, ended: Long? = null) {
        stopAll(stopLive = false)
        overlay?.setStatus("Thinking…")
        activeJob = scope.launch {
            runAgentGoal(goal, forceVision, ended)
        }
    }

    private suspend fun runAgentGoal(rawGoal: String, forceVision: Boolean, ended: Long? = null) {
        val session = runtime.beginSession()
        val started = nowMs()
        val goal = memory.resolveMetaFollowUp(rawGoal, started) ?: rawGoal
        val prior = memory.context(goal, started)
        val recentTurns = if (memory.context(rawGoal, started).isBlank()) emptyList() else memory.recentTurnsForBackend(started)
        val custom = visualConfig()
        var engine: VisualEngine? = null
        var queued: AgentDecision? = null
        val imagesAllowed = store().getBoolean("agent_images", false)
        var evidence = ""
        var visionUsed = false
        var approvals = 0L
        var taskSucceeded = false
        fun finish(text: String, screen: ScreenSnapshot?) {
            taskSucceeded = true
            if (screen?.hasSensitiveField != true) {
                memory.remember(goal, screen?.appLabel.orEmpty(), text, nowMs(), screen?.packageName.orEmpty())
            }
            overlay?.setStatus(text)
            if (ttsEnabled()) speaker?.speak(text)
        }
        val history = mutableListOf<AgentStepHistory>()
        var recoveryRetries = 0
        var retryWithVision = false
        var nextScreen: ScreenSnapshot? = null
        livePaused = true

        try {
            transition(AgentRuntimeState.PLANNING)
            val locale = store().getString("locale", "en-IN") ?: "en-IN"
            speaker?.setLocale(locale)
            val accessibility = PilotAccessibilityService.instance
            if (cachedApps.isEmpty()) {
                cachedApps = withContext(Dispatchers.IO) { apps() }
            }
            val provider = activeProvider()
            val apiKey = activeApiKey()
            val primaryModel = activeChatModel()
            val visionModel = activeVisionModel()
            val fallbackModels = activeFallbackModels()
            for (stepNum in 1..MAX_AGENT_STEPS) {
                if (!currentCoroutineContext().isActive) return
                if (stepNum > 1) transition(AgentRuntimeState.PLANNING)
                currentMode = skydiveMode()
                overlay?.setMode(currentMode)
                val accStart = nowMs()
                val screen = nextScreen ?: runCatching { accessibility?.captureSnapshot(goal) }.getOrNull()
                if (nextScreen == null) {
                    android.util.Log.d("PocketPilotTiming", "accessibility_ms=" + (nowMs() - accStart))
                }
                if (screen?.hasSensitiveField == true) {
                    overlay?.setStatus("Private screen. Finish manually.")
                    return
                }
                val visualRequest = forceVision || SkydivePlanner.needsVisualScreenshot(goal) ||
                    Regex("""(?i)\b(this|that|second|first|third|clip|video|picture|image|icon)\b""").containsMatchIn(goal)
                val sparse = screen != null && screen.nodes.count { it.matchText().isNotBlank() } < 3
                val localToggle = if (screen != null && history.isEmpty()) Grounding.togglePlan(goal,screen,currentMode) else null
                if (custom != visualConfig()) {
                    overlay?.setStatus("Backend changed. Stopped.")
                    return
                }
                val wantsVision = custom == null && localToggle == null && !visionUsed && screen != null && (retryWithVision ||
                    (visualRequest && (stepNum == 1 || sparse)) || (sparse && stepNum > 1))
                var ocr = ""
                retryWithVision = false
                val screenshot = if (wantsVision && apiKey.isNotBlank() && accessibility != null) {
                    overlay?.setStatus("Vision…")
                    visionUsed = true
                    val frame = runCatching { accessibility.captureScreenshotBase64() }.getOrNull()
                    if (frame != null && (!imagesAllowed || sparse)) {
                        ocr = runCatching { readAgentFrame(frame,locale.startsWith("hi")) }.getOrDefault("")
                    }
                    currentCoroutineContext().ensureActive()
                    frame?.takeIf { imagesAllowed && "[REDACTED" !in ocr &&
                        store().getBoolean("agent_images",false) }
                } else {
                    null
                }
                if (forceVision && stepNum == 1 && screen == null && screenshot == null) {
                    overlay?.setStatus("Enable PocketPilot Accessibility in Settings.")
                    return
                }

                if (stepNum > 1) {
                    overlay?.setStatus("Step $stepNum…")
                }

                val planStarted = nowMs()
                val pending = queued
                queued = null
                val decision = pending ?: localToggle ?: if (custom != null) {
                    val local = if (forceVision || prior.isNotBlank() || visualRequest ||
                        history.lastOrNull()?.succeeded == false) null else SkydivePlanner.planNextAgentStep(
                        goal,history,currentMode,screen,cachedApps.map { it.label },"","",emptyList(),"")
                    if (local != null && local.source == "local") local else {
                        if (screen == null || accessibility == null || !custom.allows(screen)) {
                            overlay?.setStatus("Screen unavailable or app not allowed")
                            return
                        }
                        if (goal != rawGoal && recentTurns.lastOrNull()?.packageName != screen.packageName) {
                            overlay?.setStatus("Restate the task in this app")
                            return
                        }
                        overlay?.setStatus("Observing…")
                        visionUsed = true
                        val allowedAppNames = cachedApps.filter { it.component.packageName in custom.packages }.map { it.label }
                        val visual = VisualEngine(
                            config = custom,
                            acc = accessibility,
                            goal = goal,
                            mode = currentMode,
                            hindi = locale.startsWith("hi"),
                            contextTurns = recentTurns,
                            allowedApps = allowedAppNames,
                        )
                        engine = visual
                        visual.decide(screen)
                    }
                } else SkydivePlanner.planNextAgentStep(
                    goal = goal,
                    history = history,
                    mode = currentMode,
                    screen = screen,
                    installedApps = cachedApps.map { it.label },
                    apiKey = apiKey,
                    primaryModel = primaryModel,
                    fallbackModels = fallbackModels,
                    visionModel = visionModel,
                    imageBase64Jpeg = screenshot,
                    now = LocalDateTime.now(),
                    provider = provider,
                    context = prior,
                    observation = listOf(memory.hint(screen,goal),evidence,ocr).filter { it.isNotBlank() }.joinToString("\n"),
                )
                android.util.Log.d(
                    "PocketPilotTiming",
                    "step=$stepNum source=" + decision.source + " provider=" + provider.name.lowercase() +
                        " planning_ms=" + (nowMs() - planStarted) + " elapsed_ms=" + (nowMs() - started - approvals),
                )

                currentCoroutineContext().ensureActive()
                if (stepNum == 1 && ended != null) {
                    val latency = (android.os.SystemClock.elapsedRealtimeNanos() - ended) / 1_000_000L
                    android.util.Log.d("PocketPilotTiming","voice_decision_ms=$latency source=" + decision.source)
                }
                if (decision.done || decision.step == null) {
                    val doneText = (decision.step as? SkydiveStep.SpeakAnswer)?.answer ?: decision.summary.ifBlank { "Done" }
                    overlay?.clearHighlight()
                    if (decision.source == "visual-stop") {
                        overlay?.setStatus(decision.summary)
                        return
                    }
                    if (decision.source == "local-hint" || decision.source == "groq-fallback" || decision.source == "blocked") {
                        overlay?.setStatus("No verified target. Stopped.")
                        return
                    }
                    if (history.lastOrNull()?.succeeded == false) overlay?.setStatus("Could not verify last action")
                    else finish(doneText,screen)
                    return
                }

                val step = decision.step

                // Strict Show-mode prohibition: never execute side effects in Show mode.
                if (currentMode == SkydiveMode.SHOW) {
                    val msg = step.instruction.ifBlank { step.verifiedSummary() }
                    when (step) {
                        is SkydiveStep.UiHighlight -> overlay?.showHighlight(step.bounds, step.verifiedSummary())
                        is SkydiveStep.UiClick -> overlay?.showHighlight(step.bounds, step.verifiedSummary())
                        is SkydiveStep.UiType -> overlay?.showHighlight(step.bounds, step.verifiedSummary())
                        else -> overlay?.clearHighlight()
                    }
                    val display = if (step is SkydiveStep.SpeakAnswer || step is SkydiveStep.UiHighlight) msg
                    else "Show mode: ${step.verifiedSummary()}"
                    overlay?.setStatus(display)
                    if (ttsEnabled()) speaker?.speak(display)
                    return
                }

                // DO mode
                if (step is SkydiveStep.SpeakAnswer) {
                    overlay?.clearHighlight()
                    overlay?.setStatus(step.answer)
                    if (ttsEnabled()) speaker?.speak(step.answer)
                    return
                }
                if (step is SkydiveStep.UiHighlight) {
                    overlay?.showHighlight(step.bounds, step.verifiedSummary())
                    overlay?.setStatus(step.instruction.ifBlank { step.verifiedSummary() })
                    if (ttsEnabled()) speaker?.speak(step.instruction.ifBlank { step.verifiedSummary() })
                    return
                }

                val backendStep = decision.source == "visual"
                if (backendStep && step is SkydiveStep.AppAction) {
                    val target = cachedApps.singleOrNull { it.label.equals(step.action.text,true) }
                    if (target == null || custom == null || target.component.packageName !in custom.packages) {
                        overlay?.setStatus("Target app not allowed")
                        return
                    }
                }
                val beforeFingerprint = screen?.screenFingerprint().orEmpty()
                if (runtime.recordAndCheckLoop(beforeFingerprint, step.verifiedSummary())) {
                    overlay?.clearHighlight()
                    overlay?.setStatus("Screen unchanged — stopped")
                    return
                }

                val fresh = if (step is SkydiveStep.UiClick || step is SkydiveStep.UiType ||
                    step is SkydiveStep.UiScroll || step is SkydiveStep.UiSystem) accessibility?.captureSnapshot(goal) else screen
                if (fresh?.hasSensitiveField == true || fresh?.packageName != screen?.packageName ||
                    ((step is SkydiveStep.UiScroll || step is SkydiveStep.UiSystem) && fresh == null)) {
                    overlay?.setStatus("Screen changed. Stopped.")
                    return
                }
                if (step is SkydiveStep.UiClick &&
                    Regex("""(?i)\bsend\b""").containsMatchIn((step.label + " " + step.resourceId).replace('_',' ')) &&
                    !Regex("""(?i)\b(send|bhej|post|share)\b|भेज""").containsMatchIn(goal)) {
                    overlay?.setStatus("Draft only. Send manually.")
                    return
                }
                val isSafeAutoApp = step is SkydiveStep.AppAction &&
                    step.action.kind == Kind.APP &&
                    autoLaunchApps() &&
                    !decision.needsConfirmation &&
                    !confirmEveryDoStep()

                val mustConfirm = if (isSafeAutoApp) {
                    false
                } else {
                    decision.needsConfirmation || step.isSensitive() || confirmEveryDoStep() ||
                        (step is SkydiveStep.AppAction && step.action.kind == Kind.APP && !autoLaunchApps()) ||
                        (step is SkydiveStep.UiType && (decision.source != "local" ||
                            AppPlaybooks.resolveMessageInputNode(screen ?: return) != null)) ||
                        (step is SkydiveStep.UiClick && decision.source != "local" &&
                            (step.label == step.resourceId || step.label in listOf("View","Button","ImageButton")))
                }

                if (mustConfirm) {
                    transition(AgentRuntimeState.CONFIRMING)
                    val buttonLabel = when (step) {
                        is SkydiveStep.UiClick -> "Tap"
                        is SkydiveStep.UiType -> "Type"
                        is SkydiveStep.UiScroll -> "Scroll"
                        is SkydiveStep.UiSystem -> "Run"
                        is SkydiveStep.AppAction -> step.action.kind.button
                        else -> "Confirm"
                    }
                    when (step) {
                        is SkydiveStep.UiClick -> overlay?.showHighlight(step.bounds, step.verifiedSummary())
                        is SkydiveStep.UiType -> overlay?.showHighlight(step.bounds, step.verifiedSummary())
                        else -> overlay?.clearHighlight()
                    }
                    val prompt = step.verifiedSummary() + if (liveActive) "\n(Say confirm or cancel)" else ""
                    val deferred = CompletableDeferred<Boolean>()
                    confirmDeferred = deferred
                    awaitingConfirm = true
                    overlay?.showConfirm(buttonLabel, prompt)
                    if (ttsEnabled()) speaker?.speak(step.verifiedSummary())
                    // Allow hands-free voice confirmation while awaiting approval
                    livePaused = false
                    val waiting = nowMs()
                    val approved = try {
                        deferred.await()
                    } finally {
                        if (runtime.sessionId == session && currentCoroutineContext().isActive) {
                            awaitingConfirm = false
                            confirmDeferred = null
                            livePaused = true
                        }
                    }
                    approvals += nowMs()-waiting
                    if (!approved) {
                        overlay?.clearHighlight()
                        overlay?.setStatus("Cancelled")
                        return
                    }
                } else {
                    // Brief visual cue before auto-executing safe navigation step
                    when (step) {
                        is SkydiveStep.UiClick -> {
                            overlay?.showHighlight(step.bounds, step.verifiedSummary())
                            overlay?.setStatus("Step $stepNum: ${step.verifiedSummary()}")
                            delay(45L)
                        }
                        is SkydiveStep.UiType -> {
                            overlay?.showHighlight(step.bounds, step.verifiedSummary())
                            overlay?.setStatus("Step $stepNum: ${step.verifiedSummary()}")
                            delay(45L)
                        }
                        else -> overlay?.setStatus("Step $stepNum: ${step.verifiedSummary()}")
                    }
                }

                // Re-check Show mode right before executing any side effect
                currentMode = skydiveMode()
                if (currentMode != SkydiveMode.DO) {
                    overlay?.clearHighlight()
                    overlay?.setStatus("Show mode active · action cancelled")
                    return
                }

                currentCoroutineContext().ensureActive()
                transition(AgentRuntimeState.EXECUTING)
                overlay?.clearHighlight()
                if (custom != visualConfig() || (backendStep && (screen == null ||
                    accessibility?.canShareWindow(screen.packageName) != true ||
                    !screen.sameStableView(accessibility.captureSnapshot(goal))))) {
                    overlay?.setStatus("View changed. Stopped.")
                    return
                }
                if (mustConfirm && screen != null && step !is SkydiveStep.AppAction) {
                    val recheck = OutcomeVerifier.revalidateApprovedTarget(step, screen, accessibility?.captureSnapshot(goal))
                    android.util.Log.d("PocketPilotTiming", "approval_check=${recheck.diagnosticCode}")
                    if (!recheck.valid) {
                        overlay?.setStatus("Screen changed. Approval expired.")
                        return
                    }
                }
                if (step is SkydiveStep.AppAction && step.action.kind == Kind.APP && screen != null &&
                    Regex("""(?i)\b(this|that|copy|save|summarize|recipe|from|translate)\b""").containsMatchIn(goal)) {
                    evidence = "Previous screen data only: " + redactSensitiveText(
                        screen.nodes.filterNot { it.editable }.joinToString(" ") { it.text } + " " + ocr,false).take(1200)
                }
                val execStart = nowMs()
                val (ok, message) = executeStep(step, accessibility,backendStep)
                android.util.Log.d("PocketPilotTiming", "action_execution_ms=" + (nowMs() - execStart))
                currentCoroutineContext().ensureActive()
                overlay?.setStatus(if (ok) "Verifying…" else message)
                val canRetry = recoveryRetries < 1 && (custom != null || apiKey.isNotBlank()) && !mustConfirm && !step.isSensitive() &&
                    (step is SkydiveStep.UiClick || step is SkydiveStep.UiType)
                if (!ok && !canRetry) {
                    overlay?.setStatus(message)
                    if (ttsEnabled()) speaker?.speak(message)
                    return
                }

                if (ok && step is SkydiveStep.AppAction && step.action.kind != Kind.APP &&
                    decision.source == "local" && !decision.continueAfterLocal) {
                    finish(message,screen)
                    return
                }

                transition(AgentRuntimeState.VERIFYING)
                val verifyStart = nowMs()
                if (accessibility != null) {
                    accessibility.waitForTransition(if (step is SkydiveStep.AppAction) 900L else 600L)
                } else {
                    delay(400L)
                }
                var afterScreen = accessibility?.captureSnapshot(goal)
                var verification = OutcomeVerifier.verify(step,screen,afterScreen)
                if (ok && !verification.changed && accessibility != null) {
                    delay(if (step is SkydiveStep.AppAction) 350L else 160L)
                    afterScreen = accessibility.captureSnapshot(goal)
                    verification = OutcomeVerifier.verify(step,screen,afterScreen)
                }
                android.util.Log.d("PocketPilotTiming", "verification_ms=" + (nowMs() - verifyStart))
                nextScreen = afterScreen
                var succeeded = ok && verification.changed
                if (backendStep && ok) {
                    val visual = engine
                    if (afterScreen == null || visual == null || custom?.allows(afterScreen) != true) {
                        overlay?.setStatus("Cannot verify this screen")
                        return
                    }
                    overlay?.setStatus("Verifying visually…")
                    val result = visual.decide(afterScreen,step.verifiedSummary(),verification.changed)
                    currentCoroutineContext().ensureActive()
                    if (result.source == "visual-stop") {
                        overlay?.setStatus(result.summary)
                        return
                    }
                    succeeded = acceptsVisualChange(step,verification,visual.textChanged)
                    if (!succeeded) {
                        overlay?.setStatus("No verified change")
                        return
                    }
                    if (result.done || (step.isSensitive() && step is SkydiveStep.UiClick)) {
                        history += AgentStepHistory(stepNum,step.verifiedSummary(),true,screen?.packageName.orEmpty())
                        finish(if (result.done) result.summary else verification.reason,afterScreen)
                        return
                    }
                    queued = result
                }
                history += AgentStepHistory(
                    stepNumber = stepNum,
                    actionSummary = step.verifiedSummary(),
                    succeeded = succeeded,
                    screenPackage = screen?.packageName.orEmpty(),
                )
                if (!succeeded && !canRetry) {
                    overlay?.setStatus("Unverified. " + verification.reason)
                    return
                }
                if (succeeded && afterScreen != null && screen != null) memory.learn(screen,step,afterScreen)
                if (succeeded && decision.source in setOf("local","ocr") && !decision.continueAfterLocal) {
                    finish(if (step is SkydiveStep.UiType) verification.reason else message,afterScreen)
                    return
                }
                if (succeeded && step.isSensitive() && step is SkydiveStep.UiClick) {
                    finish(verification.reason,afterScreen)
                    return
                }
                if (!succeeded && canRetry) {
                    recoveryRetries++
                    retryWithVision = afterScreen?.hasSensitiveField != true && screen?.hasSensitiveField != true
                    overlay?.setStatus("Retrying…")
                }
            }
            overlay?.setStatus("Reached $MAX_AGENT_STEPS-step limit. Say “continue” if needed.")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            overlay?.setStatus(e.message ?: "Agent stopped due to an error.")
        } finally {
            val totalMs = nowMs() - started - approvals
            android.util.Log.d(
                "PocketPilotTiming",
                "agent_ms=$totalMs total_task_ms=$totalMs succeeded=$taskSucceeded" +
                    " steps=" + history.size + " retries=$recoveryRetries vision=$visionUsed",
            )
            // A cancelled goal may finish after stopAll or a replacement goal.
            if (runtime.sessionId == session && currentCoroutineContext().isActive) {
                awaitingConfirm = false
                confirmDeferred = null
                livePaused = false
                restoreReadyState()
            }
            if (liveActive && runtime.sessionId == session && currentCoroutineContext().isActive) {
                scope.launch {
                    delay(700L)
                    if (liveActive && !livePaused && activeJob?.isActive != true && !awaitingConfirm) {
                        overlay?.setStatus("Listening…")
                    }
                }
            }
        }
    }

    private suspend fun executeStep(
        step: SkydiveStep,
        acc: PilotAccessibilityService?,
        backendStep: Boolean,
    ): Pair<Boolean, String> = when (step) {
        is SkydiveStep.UiClick -> {
            val done = acc?.performClick(step.packageName, step.label, step.bounds, step.resourceId) == true
            done to if (done) "Tapped ${step.label}" else "Target changed or Accessibility off. Stopped."
        }
        is SkydiveStep.UiType -> {
            val done = acc?.performSetText(step.packageName, step.label, step.bounds, step.textToType, step.resourceId) == true
            done to if (done) "Typed into ${step.label}" else "Editable field not found. Stopped."
        }
        is SkydiveStep.UiScroll -> {
            val done = acc?.performScroll(step.direction) == true
            done to if (done) "Scrolled ${step.direction}" else "Scroll cancelled or Accessibility off. Stopped."
        }
        is SkydiveStep.UiSystem -> {
            val done = acc?.performSystemAction(step.systemAction) == true
            done to if (done) step.verifiedSummary() else "Enable Accessibility for system navigation."
        }
        is SkydiveStep.AppAction -> {
            runCatching {
                val appTarget = if (step.action.kind == Kind.APP) {
                    val saved = if (backendStep) null else store().getString("app_" + step.action.text.lowercase(), null)
                    cachedApps.singleOrNull { it.component.flattenToString() == saved }
                        ?: cachedApps.singleOrNull { it.label.equals(step.action.text, true) }
                        ?: error("App not found")
                } else null
                true to dispatch(step.action, appTarget)
            }.getOrElse { false to "Could not run ${step.action.kind.label}. Stopped." }
        }
        is SkydiveStep.UiHighlight -> true to step.verifiedSummary()
        is SkydiveStep.SpeakAnswer -> true to step.answer
    }

    private fun stopAll(stopLive: Boolean = true) {
        transition(AgentRuntimeState.STOPPED)
        stopVoiceFlag = true
        awaitingConfirm = false
        confirmDeferred?.cancel()
        confirmDeferred = null
        activeJob?.cancel()
        activeJob = null
        if (stopLive) {
            memory.clear()
            stopLiveMode()
        } else {
            livePaused = false
            restoreReadyState()
        }
        speaker?.stop()
        overlay?.setListening(false)
        overlay?.hideConfirm()
        overlay?.clearHighlight()
        overlay?.setStatus(if (liveActive) "Live listening…" else "Stopped")
    }

    override fun onDestroy() {
        activeInstance = null
        PilotAccessibilityService.onScreenChanged = null
        stopAll(stopLive = true)
        overlay?.destroy()
        overlay = null
        speaker?.shutdown()
        speaker = null
        scope.cancel()
        super.onDestroy()
    }
}
