package app.pocketpilot

import android.content.Context
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch
import kotlin.math.*

private val ink = Color(0xff0b0d16)
private val tile = Color(0xff191d2b)
private val violet = Color(0xffb9acff)
private val blue = Color(0xff85cdff)
private val muted = Color(0xffb1b6cc)
private val rounded = RoundedCornerShape(22.dp)
private val destinations = listOf(
    "Pilot" to Icons.Rounded.GraphicEq, "Scan" to Icons.Rounded.DocumentScanner,
    "Library" to Icons.Rounded.Bookmarks, "Settings" to Icons.Rounded.Tune,
)
private val examples = listOf(
    "open Camera", "note Buy fresh bread", "remind me in ten minutes to stretch",
    "event tomorrow at 9 am Study group", "map Hyderabad", "search train timetable",
    "timer 12 minutes", "set an alarm for 7 am", "files", "call 5550100",
    "text 5550100 On my way", "whatsapp 15550100 Hello", "email name@example.com Meeting notes",
    "note Pack lunch and then open Camera", "translate नमस्ते", "ask Explain photosynthesis",
    "Camera kholo", "नोट दूध लाना",
)

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().background(tile, rounded).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
}

@Composable
private fun Header(label: String) {
    Text(label, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
}

@Composable
private fun Hint(label: String) {
    Text(label, color = muted, fontSize = 14.sp, lineHeight = 20.sp)
}

@Composable
private fun Line(label: String, icon: ImageVector, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = click).padding(vertical = 12.dp, horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Icon(icon, null, tint = blue)
        Text(label, Modifier.weight(1f), maxLines = 3)
        Icon(Icons.Rounded.ChevronRight, null, tint = muted)
    }
}

@Composable
private fun VoiceButton(active: Boolean, tap: () -> Unit) {
    val phase = if (active) rememberInfiniteTransition(label = "Listening").animateFloat(
        0f, 6.283f, infiniteRepeatable(tween(1200, easing = LinearEasing)), label = "Pulse",
    ) else null
    Box(Modifier.fillMaxWidth().height(140.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(Brush.radialGradient(listOf(Color(0x995b55ff), Color.Transparent), radius = size.height * .62f), size.height * .62f)
            for (i in -23..23) {
                val x = center.x + i * size.width / 50
                val height = (4 + 20 * abs(sin(i * .58f + (phase?.value ?: 0f)))) * (1 - abs(i) / 28f) * density
                drawLine(if (i < 0) blue else violet, Offset(x, center.y - height), Offset(x, center.y + height), 2.dp.toPx(), StrokeCap.Round)
            }
        }
        Box(Modifier.size(88.dp).clip(CircleShape).background(Brush.linearGradient(listOf(Color(0xff569aff), Color(0xff8151ef))))
            .clickable(onClick = tap), contentAlignment = Alignment.Center) {
            Icon(if (active) Icons.Rounded.Stop else Icons.Rounded.Mic, if (active) "Stop" else "Speak", Modifier.size(40.dp), tint = Color.White)
        }
    }
}

@Composable
fun PilotUI(
    s: PilotState,
    mic: (String) -> Unit,
    execute: () -> Unit,
    photo: () -> Unit,
    service: (String) -> Unit,
    bookmark: () -> Unit,
    openDocument: (android.net.Uri) -> Unit,
    openAccessibility: () -> Unit,
) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val scroll = rememberScrollState()
    fun navigate(tab: Int) {
        s.stop()
        s.clearPlan()
        s.tab = tab
        focus.clearFocus()
    }
    BackHandler(enabled = s.tab != 0 || s.busy || s.actions.isNotEmpty()) {
        when {
            s.busy -> s.stop()
            s.actions.isNotEmpty() -> s.clearPlan()
            else -> navigate(0)
        }
    }
    LaunchedEffect(s.tab, s.actions.firstOrNull(), s.busy, s.input) {
        if (s.tab != 0 || s.actions.isNotEmpty() || s.busy || scroll.value > 400) scroll.scrollTo(0)
    }
    MaterialTheme(colorScheme = darkColorScheme(primary = violet, secondary = blue, background = ink, surface = tile, onPrimary = ink)) {
        Scaffold(containerColor = ink, bottomBar = {
            NavigationBar(containerColor = Color(0xff101320)) {
                destinations.forEachIndexed { i, dest ->
                    NavigationBarItem(selected = s.tab == i, onClick = { navigate(i) },
                        icon = { Icon(dest.second, null) }, label = { Text(dest.first) })
                }
            }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).imePadding()
                .verticalScroll(scroll).padding(horizontal = 20.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(if (s.tab == 0) "PocketPilot" else destinations[s.tab].first,
                        Modifier.weight(1f), fontSize = 27.sp, fontWeight = FontWeight.Bold, letterSpacing = (-.8).sp)
                    var showLanguages by remember { mutableStateOf(false) }
                    Box {
                        TextButton(onClick = { showLanguages = true }, enabled = !s.busy) { Text(s.locale, color = blue) }
                        DropdownMenu(expanded = showLanguages, onDismissRequest = { showLanguages = false }) {
                            mapOf("en-IN" to "English (India)", "en-US" to "English (US)", "hi-IN" to "हिन्दी").forEach { (tag, label) ->
                                DropdownMenuItem(text = { Text(label) }, onClick = {
                                    s.locale = tag
                                    s.hindi = tag == "hi-IN"
                                    context.store().edit().putString("locale", tag).putBoolean("hindi", s.hindi).apply()
                                    showLanguages = false
                                })
                            }
                        }
                    }
                }
                if (s.notice.isNotBlank()) Text(s.notice, color = blue, fontSize = 15.sp)
                if (s.aiAnswer.isNotBlank()) {
                    Panel {
                        Header("Skydive AI")
                        Text(s.aiAnswer, fontSize = 15.sp, lineHeight = 22.sp)
                        Row {
                            TextButton(onClick = { context.copyText(s.aiAnswer); s.notice = "Copied" }) { Text("Copy") }
                            TextButton(onClick = { s.aiAnswer = "" }) { Text("Dismiss") }
                        }
                    }
                }
                if (s.actions.isNotEmpty()) Review(s, execute)
                when (s.tab) {
                    0 -> {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            AssistChip(
                                onClick = { navigate(3) },
                                label = {
                                    Text(
                                        when {
                                            s.hasActiveKey && s.aiProvider == AiProvider.GEMINI -> "Gemini AI Ready"
                                            s.hasActiveKey -> "Groq AI Ready"
                                            else -> "Local Mode · Add API Key"
                                        },
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        if (s.hasActiveKey) Icons.Rounded.AutoAwesome else Icons.Rounded.Key,
                                        null,
                                        tint = if (s.hasActiveKey) blue else violet,
                                        modifier = Modifier.size(16.dp),
                                    )
                                },
                            )
                            Spacer(Modifier.weight(1f))
                            Button(
                                onClick = { service("skydive") },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Rounded.Layers, null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Skydive Bar", fontSize = 13.sp)
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = s.skydiveMode == SkydiveMode.SHOW,
                                onClick = { s.updateSkydiveMode(SkydiveMode.SHOW) },
                                label = { Text("Show (Guide)") },
                            )
                            FilterChip(
                                selected = s.skydiveMode == SkydiveMode.DO,
                                onClick = { s.updateSkydiveMode(SkydiveMode.DO) },
                                label = { Text("Do (Confirmed)") },
                            )
                        }
                        if (s.actions.isEmpty()) VoiceButton(s.busy) {
                            focus.clearFocus()
                            if (s.busy) s.stop() else mic("speak")
                        }
                        if (s.busy && s.actions.isNotEmpty()) TextButton(onClick = s::stop) { Text("Stop") }
                        if (s.actions.isEmpty() && !s.busy) {
                            Hint(
                                if (s.hasActiveKey && s.useGroqVoice) {
                                    val label = if (s.aiProvider == AiProvider.GEMINI) "Gemini Flash-Lite" else "Groq Whisper"
                                    "$label voice & low-token agent ready."
                                } else "Online voice · add a Gemini or Groq API key in Settings.",
                            )
                        }
                        OutlinedTextField(value = if (s.busy) s.partial else s.input, onValueChange = { s.change(it) }, enabled = !s.busy,
                            modifier = Modifier.fillMaxWidth(), shape = rounded, maxLines = 5,
                            placeholder = { Text("Type a command or ask naturally…") },
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { focus.clearFocus(); s.review(s.input) }),
                            trailingIcon = {
                                IconButton(enabled = !s.busy && s.input.isNotBlank(), onClick = { focus.clearFocus(); s.review(s.input) }) {
                                    Icon(Icons.Rounded.ArrowCircleUp, "Review command", tint = violet, modifier = Modifier.size(34.dp))
                                }
                            })
                        if (!s.busy && s.input.isNotBlank()) {
                            Button(onClick = { focus.clearFocus(); service("agent") }, modifier = Modifier.fillMaxWidth()) {
                                Text("Run with agent")
                            }
                            Hint("Returns to the previous app. The agent can share visible screen text with your selected AI provider.")
                        }
                        if (!s.busy) {
                            if (s.alternatives.isNotEmpty()) {
                                Hint("Other readings")
                                s.alternatives.forEach { option ->
                                    Line(option, Icons.Rounded.NorthWest) { s.review(option) }
                                }
                            }
                            if (s.input.isNotBlank() && s.actions.isEmpty()) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(onClick = { s.present(listOf(Action(Kind.NOTE, s.input))) }) { Text("Save as note") }
                                    TextButton(onClick = { s.present(listOf(Action(Kind.WEB, s.input))) }) { Text("Search web") }
                                }
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                listOf("Scan" to "", "Note" to "note ", "Reminder" to "remind me in ", "Event" to "event tomorrow at ", "Files" to "files").forEach { (title, value) ->
                                    AssistChip(onClick = {
                                        if (title == "Scan") navigate(1) else if (title == "Files") s.review(value) else s.change(value)
                                    }, label = { Text(title) })
                                }
                            }
                            if (s.pins.isNotEmpty()) {
                                Header("Pinned")
                                s.pins.take(4).forEach { Line(it, Icons.Rounded.PushPin) { s.review(it) } }
                            }
                            Header("Examples")
                            Panel {
                                examples.forEach { example -> Line(example, Icons.Rounded.NorthWest) { s.change(example); focus.clearFocus() } }
                            }
                        }
                    }
                    1 -> Scan(s, photo)
                    2 -> Library(s, context, bookmark, openDocument)
                    else -> Preferences(s, context, service, openAccessibility)
                }
            }
        }
    }
}

@Composable
private fun Review(s: PilotState, execute: () -> Unit) {
    val first = s.actions.first()
    Panel {
        Header(first.kind.label)
        Text(first.detail.take(500), fontSize = 19.sp, lineHeight = 26.sp)
        if (first.kind == Kind.APP) {
            val hits = s.apps.filter { it.label.contains(first.text, true) }
            val options = hits.ifEmpty { s.apps }
            if (s.chosen == null) {
                Hint("Choose an installed app")
                Column(Modifier.heightIn(max = 190.dp).verticalScroll(rememberScrollState())) {
                    options.forEach { app -> Line(app.label, Icons.Rounded.Apps) { s.chosen = app } }
                }
            } else TextButton(onClick = { s.chosen = null }) { Text("Selected · " + s.chosen!!.label + " · Change") }
        }
        if (first.kind == Kind.CLOUD) Hint("Copies this prompt to your clipboard. Paste it in ChatGPT to ask.")
        if (first.kind == Kind.REMINDER) Hint("Android can delay reminders to save battery.")
        if (s.actions.size > 1) Hint("Then " + s.actions.drop(1).joinToString(" → ") { it.kind.label })
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = execute, enabled = !s.busy && (first.kind != Kind.APP || s.chosen != null)) { Text(first.kind.button) }
            TextButton(onClick = { s.clearPlan(); s.notice = "" }, enabled = !s.busy) { Text("Cancel") }
            if (s.tab == 0 && s.input.isNotBlank()) {
                IconButton(onClick = { s.pin(s.input) }) {
                    Icon(Icons.Rounded.PushPin, if (s.input in s.pins) "Unpin" else "Pin command",
                        tint = if (s.input in s.pins) blue else muted)
                }
            }
        }
    }
}

@Composable
private fun Scan(s: PilotState, photo: () -> Unit) {
    Button(onClick = { if (s.busy) s.stop() else photo() }) { Text(if (s.busy) "Stop reading" else "Choose screenshot") }
    Hint("Share an image or text from another app, or paste below. Review detected details before continuing.")
    OutlinedTextField(s.source, { s.source = it.take(8000); s.lastImageUri = null; s.clearPlan() }, Modifier.fillMaxWidth(),
        enabled = !s.busy, minLines = 4, maxLines = 8, label = { Text("Extracted text") })
    Panel {
        Header("Ask AI Vision")
        var question by remember { mutableStateOf("") }
        if (!s.hasActiveKey) {
            Hint("Add your Gemini or Groq API key in Settings to ask visual questions about this screenshot.")
        }
        OutlinedTextField(
            value = question,
            onValueChange = { question = it },
            modifier = Modifier.fillMaxWidth(),
            enabled = !s.busy,
            singleLine = true,
            placeholder = { Text("e.g. Explain this screen or find any deadlines") },
        )
        Button(
            onClick = { s.askVisionOnImage(question) },
            enabled = !s.busy && s.hasActiveKey && (s.lastImageUri != null || s.source.isNotBlank()),
        ) {
            Text(if (s.aiProvider == AiProvider.GEMINI) "Ask Gemini Vision" else "Ask Groq Vision")
        }
    }
    val actions = remember(s.source) { suggestions(s.source) }
    if (actions.isNotEmpty()) Panel {
        actions.forEach { action ->
            Line(action.kind.label + " · " + action.text.take(42), Icons.Rounded.ArrowOutward) {
                s.notice = ""
                s.present(listOf(action))
            }
        }
    }
}

@Composable
private fun Library(s: PilotState, context: Context, bookmark: () -> Unit, openDocument: (android.net.Uri) -> Unit) {
    Header("Files")
    Line("Bookmark a file", Icons.Rounded.AttachFile, bookmark)
    var query by remember { mutableStateOf("") }
    if (s.documents.isNotEmpty()) {
        OutlinedTextField(query, { query = it }, label = { Text("Find a saved file") }, singleLine = true)
        s.documents.filter { it.substringAfter('\n').contains(query, true) }.forEach { item ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { openDocument(android.net.Uri.parse(item.substringBefore('\n'))) }, modifier = Modifier.weight(1f)) {
                    Text(item.substringAfter('\n'))
                }
                IconButton(onClick = { s.forgetDocument(item) }) { Icon(Icons.Rounded.Close, "Remove bookmark") }
            }
        }
    }
    Header("Notes")
    if (s.notes.isEmpty()) Hint("Save a note from Pilot or Scan.")
    s.notes.forEachIndexed { index, note ->
        Panel {
            Text(note)
            Row {
                TextButton(onClick = { context.copyText(note); s.notice = "Copied" }) { Text("Copy") }
                TextButton(onClick = {
                    s.notes = s.notes.toMutableList().apply { removeAt(index) }
                    context.save("notes", s.notes)
                }) { Text("Delete") }
            }
        }
    }
    Header("Reminders")
    val reminders = remember(s.revision) { context.store().all.filterKeys { it.startsWith("due_") } }
    if (reminders.isEmpty()) Hint("Your pending reminders will appear here.")
    reminders.forEach { (key, raw) ->
        val value = raw.toString()
        val time = Instant.ofEpochMilli(value.substringBefore('|').toLong()).atZone(ZoneId.systemDefault())
        Panel {
            Hint(time.format(DateTimeFormatter.ofPattern("d MMM · h:mm a")))
            Text(value.substringAfter('|'))
            TextButton(onClick = { ReminderReceiver.cancel(context, key); s.revision++ }) { Text("Cancel reminder") }
        }
    }
    Header("Routines")
    Hint("Join commands with “and then”. Review each step. Pin a preview to save it here.")
    var routine by remember { mutableStateOf("") }
    var steps by remember { mutableStateOf("") }
    Panel {
        OutlinedTextField(routine, { routine = it }, singleLine = true, label = { Text("Name, e.g. study time") })
        OutlinedTextField(steps, { steps = it }, label = { Text("Commands") },
            placeholder = { Text("timer 25 minutes and then open Calendar") })
        Button(onClick = {
            s.nameRoutine(routine, steps)
            if (routine.trim() in s.pins && s.notice.startsWith("Saved")) {
                routine = ""
                steps = ""
            }
        }) { Text("Save routine") }
    }
    s.pins.forEach { item ->
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { s.review(item) }, modifier = Modifier.weight(1f)) { Text(item) }
            IconButton(onClick = { s.pin(item) }) { Icon(Icons.Rounded.Close, "Remove shortcut") }
        }
    }
    if (s.history.isNotEmpty()) {
        Header("Recent commands")
        s.history.forEach { item -> Line(item, Icons.Rounded.History) { s.review(item) } }
    }
}

@Composable
private fun Preferences(
    s: PilotState,
    context: Context,
    service: (String) -> Unit,
    openAccessibility: () -> Unit,
) {
    var reset by remember { mutableStateOf(false) }
    var geminiKeyDraft by remember { mutableStateOf("") }
    var gChatDraft by remember(s.geminiChatModel) { mutableStateOf(s.geminiChatModel) }
    var gAudioDraft by remember(s.geminiAudioModel) { mutableStateOf(s.geminiAudioModel) }
    var gVisionDraft by remember(s.geminiVisionModel) { mutableStateOf(s.geminiVisionModel) }
    var gFallbackDraft by remember(s.geminiFallbackModelsCsv) { mutableStateOf(s.geminiFallbackModelsCsv) }

    var keyDraft by remember { mutableStateOf("") }
    var sttDraft by remember(s.groqSttModel) { mutableStateOf(s.groqSttModel) }
    var chatDraft by remember(s.groqChatModel) { mutableStateOf(s.groqChatModel) }
    var visionDraft by remember(s.groqVisionModel) { mutableStateOf(s.groqVisionModel) }
    var fallbackDraft by remember(s.groqFallbackModelsCsv) { mutableStateOf(s.groqFallbackModelsCsv) }

    val overlayOk = remember(s.revision) { Settings.canDrawOverlays(context) }
    val accOk = remember(s.revision) { PilotAccessibilityService.isRunning() }

    Panel {
        Header("AI Provider")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = s.aiProvider == AiProvider.GEMINI,
                onClick = { s.updateAiProvider(AiProvider.GEMINI) },
                label = { Text("Gemini (Low Token)") },
            )
            FilterChip(
                selected = s.aiProvider == AiProvider.GROQ,
                onClick = { s.updateAiProvider(AiProvider.GROQ) },
                label = { Text("Groq (Fallback)") },
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Use cloud voice (Mic/Live)", Modifier.weight(1f))
            Switch(s.useGroqVoice, { s.updateUseGroqVoice(it) })
        }
        if (s.sessionTokens > 0) {
            Hint("Gemini tokens · Last: ${s.lastTokens} · Session: ${s.sessionTokens}")
        }
    }

    if (s.aiProvider == AiProvider.GEMINI) {
        Panel {
            Header("Gemini API (BYOK)")
            Hint(
                if (s.hasGeminiKey) "Gemini API key stored securely with Android Keystore."
                else "Paste your Google Gemini API key for low-token planning, voice, and Vision.",
            )
            OutlinedTextField(
                value = geminiKeyDraft,
                onValueChange = { geminiKeyDraft = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
                label = { Text(if (s.hasGeminiKey) "Replace Gemini API key" else "Gemini API key") },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    s.saveGeminiKey(geminiKeyDraft)
                    geminiKeyDraft = ""
                }, enabled = geminiKeyDraft.isNotBlank()) { Text("Save Key") }
                OutlinedButton(onClick = { s.testGeminiKey() }, enabled = s.hasGeminiKey) { Text("Test") }
                if (s.hasGeminiKey) {
                    TextButton(onClick = { s.clearGeminiKey() }) { Text("Clear") }
                }
            }
            if (s.geminiTestStatus.isNotBlank()) {
                Text(s.geminiTestStatus, color = blue, fontSize = 13.sp)
            }
            OutlinedTextField(gChatDraft, { gChatDraft = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Gemini Planner model") })
            OutlinedTextField(gAudioDraft, { gAudioDraft = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Gemini Audio model") })
            OutlinedTextField(gVisionDraft, { gVisionDraft = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Gemini Vision model") })
            OutlinedTextField(gFallbackDraft, { gFallbackDraft = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Fallback Gemini models") })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { s.saveGeminiModels(gChatDraft, gAudioDraft, gVisionDraft, gFallbackDraft) }) { Text("Save models") }
                TextButton(onClick = { s.resetGeminiModels() }) { Text("Reset defaults") }
            }
        }
    } else {
        Panel {
            Header("Groq API (BYOK)")
            Hint(
                if (s.hasGroqKey) "Groq API key stored securely with Android Keystore."
                else "Paste your own Groq API key to enable Whisper voice, smart planning, and Vision.",
            )
            OutlinedTextField(
                value = keyDraft,
                onValueChange = { keyDraft = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Password,
                    autoCorrectEnabled = false,
                ),
                label = { Text(if (s.hasGroqKey) "Replace Groq API key" else "Groq API key (gsk_…)") },
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    s.saveGroqKey(keyDraft)
                    keyDraft = ""
                }, enabled = keyDraft.isNotBlank()) { Text("Save Key") }
                OutlinedButton(onClick = { s.testGroqKey() }, enabled = s.hasGroqKey) { Text("Test") }
                if (s.hasGroqKey) {
                    TextButton(onClick = { s.clearGroqKey() }) { Text("Clear") }
                }
            }
            if (s.groqTestStatus.isNotBlank()) {
                Text(s.groqTestStatus, color = blue, fontSize = 13.sp)
            }
            OutlinedTextField(sttDraft, { sttDraft = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Whisper STT model") })
            OutlinedTextField(chatDraft, { chatDraft = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Planner LLM model") })
            OutlinedTextField(visionDraft, { visionDraft = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Vision model") })
            OutlinedTextField(fallbackDraft, { fallbackDraft = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Fallback LLM models (comma-separated)") })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { s.saveGroqModels(sttDraft, chatDraft, visionDraft, fallbackDraft) }) { Text("Save models") }
                TextButton(onClick = { s.resetGroqModels() }) { Text("Reset defaults") }
            }
        }
    }

    Panel {
        Header("Visual backend · 4.0")
        val uiScope = rememberCoroutineScope()
        var endpoint by remember { mutableStateOf(context.store().getString("visual_endpoint","").orEmpty()) }
        var packages by remember { mutableStateOf(context.store().getString("visual_packages","").orEmpty()) }
        var pairingCode by remember { mutableStateOf("") }
        var pairingStatus by remember { mutableStateOf("") }
        var pairingBusy by remember { mutableStateOf(false) }
        var enabled by remember { mutableStateOf(context.visualConfig() != null) }
        var pairedCreds by remember { mutableStateOf(SecretStore.loadVisualPairing(context)) }
        val cfg = VisualConfig(endpoint.trim(), packages.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet())
        val valid = cfg.valid()
        val isPairedForEndpoint = pairedCreds?.isPairedFor(cfg.origin()) == true
        Hint("Pair this device with your trusted HTTPS backend using a single-use 5-minute pairing code. Credentials are encrypted with Android Keystore and refresh tokens rotate automatically.")
        OutlinedTextField(endpoint,{ endpoint = it },enabled = !enabled && !pairingBusy,singleLine = true,
            label = { Text("HTTPS endpoint (e.g. https://host/step)") },modifier = Modifier.fillMaxWidth())
        OutlinedTextField(packages,{ packages = it },enabled = !enabled && !pairingBusy,
            label = { Text("Allowed package names, comma separated") },modifier = Modifier.fillMaxWidth())
        Hint("Example package  com.sec.android.app.popupcalculator")
        if (isPairedForEndpoint) {
            Text(
                "Paired device: ${pairedCreds?.deviceId?.take(14)}… (short-lived session tokens active)",
                color = blue,
                fontSize = 13.sp,
            )
            OutlinedButton(
                enabled = !pairingBusy,
                onClick = {
                    pairingBusy = true
                    uiScope.launch {
                        val revoked = VisualAuthClient.revokeDevice(context, endpoint.trim()).isSuccess
                        pairedCreds = null
                        context.store().edit().putBoolean("visual_enabled", false).apply()
                        enabled = false
                        pairingStatus = if (revoked) "Device unpaired and revoked."
                            else "Unpaired locally. Server revocation unconfirmed."
                        pairingBusy = false
                    }
                },
            ) { Text("Unpair & Revoke") }
        } else {
            OutlinedTextField(
                value = pairingCode,
                onValueChange = { pairingCode = it.uppercase() },
                enabled = !pairingBusy && endpoint.trim().startsWith("https://"),
                singleLine = true,
                label = { Text("Single-use pairing code (XXXXX-XXXXX)") },
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedButton(
                enabled = !pairingBusy && endpoint.trim().startsWith("https://") && pairingCode.trim().length >= 6,
                onClick = {
                    pairingBusy = true
                    pairingStatus = "Pairing…"
                    uiScope.launch {
                        val res = VisualAuthClient.pairDevice(context, endpoint.trim(), pairingCode.trim())
                        pairedCreds = SecretStore.loadVisualPairing(context)
                        pairingStatus = res.fold(
                            onSuccess = { pairingCode = ""; "Paired (${it.take(12)}…)" },
                            onFailure = { it.message ?: "Pairing failed" },
                        )
                        pairingBusy = false
                    }
                },
            ) { Text(if (pairingBusy) "Pairing…" else "Pair Device") }
        }
        if (pairingStatus.isNotBlank()) {
            Text(pairingStatus, color = blue, fontSize = 13.sp)
        }
        Button(enabled = enabled || (valid && isPairedForEndpoint),onClick = {
            context.store().edit().putString("visual_endpoint",endpoint.trim())
                .putString("visual_packages",packages.trim()).putBoolean("visual_enabled",!enabled).apply()
            enabled = !enabled
        }) { Text(if (enabled) "Disable visual backend" else "Enable visual backend") }
        Hint("Uses the paired backend instead of direct Gemini or Groq calls for agent screen planning. Voice transcription and Scan remain separate. Stop cancels an active task.")
    }
    Panel {
        Header("Skydive Control & Permissions")
        var images by remember { mutableStateOf(context.store().getBoolean("agent_images",false)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Cloud screen vision", Modifier.weight(1f))
            Switch(images, {
                images = it
                context.store().edit().putBoolean("agent_images",it).apply()
            })
        }
        Hint("The agent can send screen text and recent conversation to your provider. Vision also sends full screenshots when needed. Leave off on private screens. Stop clears session memory.")
        Text("Overlay permission: ${if (overlayOk) "Enabled" else "Required"}", color = if (overlayOk) blue else muted, fontSize = 14.sp)
        Text("Accessibility service: ${if (accOk) "Running" else "Turn on for Show/Do across apps"}", color = if (accOk) blue else muted, fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { service("skydive") }) { Text("Start Skydive Bar") }
            OutlinedButton(onClick = { service("stop") }) { Text("Stop Service") }
        }
        Line("Enable Accessibility service", Icons.Rounded.AccessibilityNew, openAccessibility)
        Line("Floating bubble shortcut", Icons.Rounded.Layers) { service("bubble") }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Spoken guidance (TTS)", Modifier.weight(1f))
            Switch(s.ttsEnabled, { s.updateTtsEnabled(it) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Confirm every Do step", Modifier.weight(1f))
            Switch(s.confirmEveryDoStep, { s.updateConfirmEveryDoStep(it) })
        }
        Hint("When off, safe steps (open app, tap chat, scroll, type draft) run automatically. Sensitive actions (Send, Pay, Delete, Call) always ask first.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Auto-open matched apps", Modifier.weight(1f))
            Switch(s.autoLaunchApps, { s.updateAutoLaunchApps(it) })
        }
    }

    Panel {
        Header("Voice & activation")
        Hint("Choose your speech language above. Hindi also switches local screenshot OCR to Devanagari.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Listen again after local actions", Modifier.weight(1f))
            Switch(s.conversation, { s.conversation = it })
        }
    }

    Panel {
        Header("Privacy")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Remember recent commands", Modifier.weight(1f))
            Switch(s.rememberHistory, {
                s.rememberHistory = it
                context.store().edit().putBoolean("history_on", it).apply()
                if (!it) { s.history = emptyList(); context.save("history", emptyList()) }
            })
        }
        Hint("Screen text and optional screenshots are sent to your active AI provider (Gemini or Groq) only when you trigger a request. Accessibility skips Android-flagged password fields, and OCR applies best-effort redaction for common OTP/card patterns. Screenshots are skipped when a password field is detected, but uploaded images are not pixel-redacted.")
        TextButton(onClick = { reset = true }) { Text("Clear local data") }
    }

    if (reset) AlertDialog(
        onDismissRequest = { reset = false },
        title = { Text("Clear PocketPilot data?") },
        text = { Text("Deletes notes, bookmarks, pinned commands, history, and your saved Groq API key, and cancels PocketPilot reminders.") },
        confirmButton = {
            TextButton(onClick = {
                service("stop")
                s.stop()
                context.store().all.keys.filter { it.startsWith("due_") }.forEach { ReminderReceiver.cancel(context, it) }
                s.documents.toList().forEach { s.forgetDocument(it) }
                context.store().edit().clear().apply()
                SecretStore.clearAll(context)
                s.history = emptyList()
                s.notes = emptyList()
                s.pins = emptyList()
                s.hindi = false
                s.locale = "en-IN"
                s.rememberHistory = false
                s.lastAction = null
                s.source = ""
                s.lastImageUri = null
                s.aiAnswer = ""
                s.geminiTestStatus = ""
                s.groqTestStatus = ""
                s.refreshGroqState()
                s.change("")
                s.revision++
                reset = false
            }) { Text("Clear data") }
        },
        dismissButton = { TextButton(onClick = { reset = false }) { Text("Cancel") } },
    )
}
