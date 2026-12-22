package app.pocketpilot

enum class AiProvider { GEMINI, GROQ }

enum class SkydiveMode {
    SHOW,
    DO,
}

enum class VoiceConfirmDecision { CONFIRM, CANCEL, STOP }

enum class AgentRuntimeState { IDLE, LISTENING, PLANNING, EXECUTING, VERIFYING, CONFIRMING, STOPPED }

data class AgentStepHistory(
    val stepNumber: Int,
    val actionSummary: String,
    val succeeded: Boolean,
    val screenPackage: String,
)

data class AgentDecision(
    val done: Boolean,
    val summary: String,
    val step: SkydiveStep?,
    val needsConfirmation: Boolean,
    val source: String,
    val continueAfterLocal: Boolean = false,
)

fun parseVoiceDecision(transcript: String): VoiceConfirmDecision? {
    val phrase = transcript.lowercase().trim()
        .replace(Regex("""[\p{P}\s]+$"""), "")
        .replace(Regex("""\s+"""), " ")
        .replace('’', '\'')
    return when (phrase) {
        "yes", "yeah", "yep", "confirm", "send", "send it", "go ahead", "ok", "okay",
        "proceed", "do it", "haan", "ha", "han", "kar do", "bhej do" -> VoiceConfirmDecision.CONFIRM
        "no", "nope", "cancel", "don't", "dont", "skip", "nahi", "na", "mat karo",
        "rehne do" -> VoiceConfirmDecision.CANCEL
        "stop", "halt", "abort", "quit", "exit", "ruko", "band karo",
        "stop listening" -> VoiceConfirmDecision.STOP
        else -> null
    }
}

data class RectBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int,
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    fun isValid(): Boolean = right > left && bottom > top
}

data class UiNodeSnapshot(
    val id: Int,
    val text: String,
    val contentDesc: String,
    val className: String,
    val clickable: Boolean,
    val editable: Boolean,
    val scrollable: Boolean,
    val bounds: RectBox,
    val resourceId: String = "",
    val selected: Boolean = false,
    val region: String = "M",
) {
    fun displayLabel(): String {
        val raw = text.ifBlank { contentDesc }.trim()
        if (raw.isNotEmpty()) return raw.take(80)
        return resourceId.substringAfterLast('/').trim().ifBlank {
            className.substringAfterLast('.').ifBlank { "control" }
        }
    }

    fun matchText(): String = listOf(text, contentDesc, resourceId).filter { it.isNotBlank() }.joinToString(" ").trim()
}

data class ScreenSnapshot(
    val packageName: String,
    val appLabel: String,
    val nodes: List<UiNodeSnapshot>,
    val capturedAtMs: Long,
    val hasSensitiveField: Boolean = false,
    val width: Int = 0,
    val height: Int = 0,
) {
    fun toCompactPrompt(maxNodes: Int = 32): String = buildString {
        appendLine("App: ${appLabel.ifBlank { packageName }} ($packageName)")
        if (hasSensitiveField) {
            appendLine("Note: This screen contains a password field (redacted).")
        }
        appendLine("Visible controls (${minOf(nodes.size, maxNodes)} of ${nodes.size}):")
        val visible = nodes.take(maxNodes)
        for (region in listOf("T", "M", "B")) {
            val group = visible.filter { it.region == region }
            if (group.isEmpty()) continue
            append("$region: ")
            group.forEachIndexed { index, node ->
                if (index > 0) append(" | ")
                append("[#${node.id}]")
                if (node.clickable) append('c')
                if (node.editable) append('e')
                if (node.scrollable) append('s')
                if (node.selected) append('*')
                val label = node.text.ifBlank { node.contentDesc }.trim().take(80)
                    .replace('\n', ' ').replace('\r', ' ').replace('"', '\'')
                if (label.isNotEmpty()) append(" \"$label\"")
                val id = node.resourceId.substringAfterLast('/').take(24)
                if (id.isNotBlank() && !id.equals(label, true) &&
                    (node.text.isBlank() || node.clickable || node.editable)
                ) append(" #$id")
            }
            appendLine()
        }
    }.trimEnd()
}

private val volatileLabel = Regex("""\b\d{1,2}:\d{2}(?::\d{2})?(?:\s*[ap]m)?\b|\b\d+(?:[.,]\d+)*[km]?\+?""")
private val labelSpaces = Regex("""\s+""")

private fun String.stableLabel() = lowercase().replace(volatileLabel, "#")
    .replace(labelSpaces, " ").trim().take(48)

fun ScreenSnapshot.screenFingerprint(): String {
    val keyNodes = nodes.sortedByDescending {
        when {
            it.selected || it.editable -> 3
            it.region == "T" || it.region == "B" -> 2
            it.clickable -> 1
            else -> 0
        }
    }.take(16)
    return buildString {
        append(packageName).append('|').append(hasSensitiveField)
        for (node in keyNodes) {
            append('|').append(node.region)
            if (node.selected) append('*')
            if (node.editable) append('e')
            if (node.clickable) append('c')
            if (node.scrollable) append('s')
            append(':').append(node.className.substringAfterLast('.'))
            append(':').append(node.resourceId.substringAfterLast('/'))
            append(':').append(node.text.stableLabel())
            append(':').append(node.contentDesc.stableLabel())
        }
    }
}

sealed class SkydiveStep {
    abstract val instruction: String

    data class AppAction(val action: Action, override val instruction: String) : SkydiveStep()
    data class UiHighlight(
        val nodeId: Int,
        val label: String,
        val bounds: RectBox,
        override val instruction: String,
        val packageName: String = "",
        val resourceId: String = "",
    ) : SkydiveStep()

    data class UiClick(
        val nodeId: Int,
        val label: String,
        val bounds: RectBox,
        override val instruction: String,
        val packageName: String = "",
        val resourceId: String = "",
    ) : SkydiveStep()

    data class UiType(
        val nodeId: Int,
        val label: String,
        val textToType: String,
        val bounds: RectBox,
        override val instruction: String,
        val packageName: String = "",
        val resourceId: String = "",
    ) : SkydiveStep()

    data class UiScroll(
        val direction: String,
        override val instruction: String,
    ) : SkydiveStep()

    data class UiSystem(
        val systemAction: String,
        override val instruction: String,
    ) : SkydiveStep()

    data class SpeakAnswer(val answer: String) : SkydiveStep() {
        override val instruction: String get() = answer
    }
}

fun SkydiveStep.verifiedSummary(): String = when (this) {
    is SkydiveStep.AppAction -> {
        val detail = action.detail.replace("\n", " · ")
        "${action.kind.label}: $detail"
    }
    is SkydiveStep.UiHighlight -> "Highlight \"$label\""
    is SkydiveStep.UiClick -> {
        val pkgNote = if (packageName.isNotBlank()) " in ${packageName.substringAfterLast('.')}" else ""
        "Tap \"$label\"$pkgNote"
    }
    is SkydiveStep.UiType -> {
        val pkgNote = if (packageName.isNotBlank()) " in ${packageName.substringAfterLast('.')}" else ""
        "Type \"$textToType\" into \"$label\"$pkgNote"
    }
    is SkydiveStep.UiScroll -> "Scroll $direction"
    is SkydiveStep.UiSystem -> when (systemAction.lowercase()) {
        "back" -> "System: Go back"
        "home" -> "System: Go home"
        "recents" -> "System: Open recent apps"
        else -> "System: $systemAction"
    }
    is SkydiveStep.SpeakAnswer -> answer
}

fun SkydiveStep.isSensitive(): Boolean = when (this) {
    is SkydiveStep.UiType -> false
    is SkydiveStep.AppAction -> SkydivePlanner.isSensitiveAction(action)
    is SkydiveStep.UiClick -> SkydivePlanner.isSensitiveLabel("$label $resourceId")
    else -> false
}

data class SkydivePlan(
    val summary: String,
    val mode: SkydiveMode,
    val steps: List<SkydiveStep>,
    val needsConfirmation: Boolean,
    val source: String,
)

private val otpRegex = Regex("""(?i)\b(otp|one[- ]time password|verification code|cvv|pin|passcode)\b.*?\b\d{4,8}\b""")
private val otpBeforeRegex = Regex("""(?i)\b\d{4,8}\b.{0,24}\b(otp|one[- ]time password|verification code|cvv|pin|passcode)\b""")
private val cardRegex = Regex("""\b(?:\d[ -]*?){13,19}\b""")

fun redactSensitiveText(text: String, isPassword: Boolean): String {
    if (isPassword) return "[REDACTED]"
    var out = text
    if (otpRegex.containsMatchIn(out) || otpBeforeRegex.containsMatchIn(out)) {
        out = out.replace(Regex("""\b\d{4,8}\b"""), "[REDACTED]")
    }
    if (cardRegex.containsMatchIn(out)) {
        out = out.replace(cardRegex, "[REDACTED_NUMBER]")
    }
    return out
}
