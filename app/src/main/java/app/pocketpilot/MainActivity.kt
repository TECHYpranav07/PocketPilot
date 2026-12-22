package app.pocketpilot

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.IntentCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.ReportDrawn
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*

class MainActivity : ComponentActivity() {
    private var startWhenVisible = false
    private val state by viewModels<PilotState>()
    private var pendingMic = "speak"
    private val mic = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startMic(pendingMic) else state.notice = "Allow microphone access or type your command."
    }
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        state.notice = if (it) "Tap Schedule again to confirm." else "Notifications are needed for reminders."
    }
    private val photo = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) state.scan(it)
    }
    private val files = registerForActivityResult(ActivityResultContracts.OpenDocument()) {
        if (it != null) openDocument(it)
    }
    private val bookmark = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                state.bookmark(uri)
            }.onFailure { state.notice = "This file provider cannot save a shortcut." }
        }
    }

    private fun openDocument(uri: Uri) {
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, contentResolver.getType(uri) ?: "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        }.onFailure { state.notice = "File or viewer unavailable. Try choosing it again." }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (savedInstanceState == null) handle(intent)
        setContent {
            PilotUI(state, ::requestMic, ::execute, { photo.launch(arrayOf("image/*")) }, ::service,
                { bookmark.launch(arrayOf("*/*")) }, ::openDocument, ::openAccessibilitySettings)
            ReportDrawn()
            LaunchedEffect(state.autoLaunchToken) {
                if (state.autoLaunchToken > 0 && state.actions.size == 1 &&
                    state.actions.first().kind == Kind.APP && state.chosen != null && !state.busy
                ) {
                    execute()
                }
            }
            val stamp = state.started
            LaunchedEffect(stamp) {
                if (stamp != null) {
                    withFrameNanos { }
                    withFrameNanos { }
                    val ms = (SystemClock.elapsedRealtimeNanos() - stamp) / 1000000
                    if (BuildConfig.DEBUG) Log.d("PocketPilotTiming", "preview_${state.stage}_ms=$ms")
                    if (!state.busy && state.stage == "image") state.notice = "Preview estimate · $ms ms"
                    state.started = null
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: Intent) {
        when (intent.action) {
            Intent.ACTION_ASSIST, "app.pocketpilot.SPEAK" -> {
                startWhenVisible = VoiceEntry.consumeRequest()
                state.tab = 0
                state.notice = "Tap Speak to start"
            }
            Intent.ACTION_SEND -> {
                if (intent.type?.startsWith("image/") == true) {
                    val image = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
                    if (image?.scheme == "content") state.scan(image)
                } else state.shared(intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty())
            }
        }
    }

    override fun onPostResume() {
        super.onPostResume()
        state.refreshGroqState()
        if (startWhenVisible) {
            startWhenVisible = false
            requestMic("speak")
        }
        state.revision++
    }

    override fun onStop() {
        if (state.busy) state.stop()
        super.onStop()
    }

    private fun requestMic(mode: String) {
        pendingMic = mode
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) startMic(mode)
        else mic.launch(Manifest.permission.RECORD_AUDIO)
    }

    private fun startMic(mode: String) {
        state.listen()
    }

    private fun openAccessibilitySettings() {
        runCatching { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
            .onFailure { state.notice = "Accessibility settings unavailable on this device." }
    }

    private fun service(mode: String) {
        val intent = Intent(this, PilotService::class.java).setAction(mode)
        if (mode == "agent") intent.putExtra("goal", state.input.trim())
        when {
            mode == "stop" -> {
                stopService(intent)
                state.notice = "Assistant service stopped"
            }
            !Settings.canDrawOverlays(this) -> {
                state.notice = "Enable display over other apps, then tap Start again."
                runCatching { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))) }
                    .onFailure { state.notice = "Overlay settings unavailable on this device." }
            }
            else -> {
                runCatching { startForegroundService(intent) }.onSuccess {
                    if (mode == "agent") moveTaskToBack(true)
                    state.notice = if (mode == "skydive") "Skydive Bar started · minimize or tap STOP anytime."
                    else "Hold the floating button to close it."
                }.onFailure { state.notice = "Android blocked the floating assistant." }
            }
        }
    }

    private fun execute() {
        val action = state.actions.firstOrNull() ?: return
        if (state.busy) return
        if (action.kind == Kind.REMINDER && !getSystemService(NotificationManager::class.java).areNotificationsEnabled()) {
            if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
            else state.notice = "Enable notifications in Android settings."
            return
        }
        try {
            state.notice = if (action.kind == Kind.FILE) {
                files.launch(arrayOf("*/*"))
                "Choose a file to open"
            } else dispatch(action, state.chosen)
            state.record(action)
            if (state.conversation && state.actions.isEmpty() && action.kind in listOf(Kind.NOTE, Kind.COPY, Kind.REMINDER)) {
                requestMic("speak")
            }
        } catch (_: Exception) {
            state.notice = "Couldn’t complete this action. Check the time or installed apps."
        }
    }
}
