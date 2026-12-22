package app.pocketpilot

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class Kind(val label: String, val button: String) {
    CLOCK("Clock", "Open Clock"), APP("Application", "Launch app"),
    NOTE("Local note", "Save note"), DIAL("Phone", "Open dialer"),
    SMS("Text message", "Open draft"), WHATSAPP("WhatsApp", "Open draft"),
    EMAIL("Email", "Open draft"), MAP("Location", "Open map"),
    WEB("Web search", "Search"), EVENT("Calendar event", "Open editor"),
    REMINDER("Local reminder", "Schedule"), FILE("Files", "Choose file"),
    COPY("Text", "Copy"), CLOUD("Ask ChatGPT", "Open ChatGPT"),
    TRANSLATE("Translate online", "Open Translate"), SHARE("Share", "Choose app")
}

data class Action(
    val kind: Kind, val text: String, val recipient: String = "",
    val time: LocalDateTime? = null, val clock: ClockPreview? = null,
) {
    val detail: String get() = listOfNotNull(
        recipient.takeIf { it.isNotBlank() },
        time?.format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy · h:mm a", Locale.ENGLISH)),
        text,
    ).joinToString("\n")
}

object Commands {
    private val recipient = Regex("""^(\+?[\d][\d ()-]{4,20}\d)\s+(.+)$""", RegexOption.DOT_MATCHES_ALL)
    private val email = Regex("""^([^\s@]+@[^\s@]+\.[^\s@]+)\s+(.+)$""", RegexOption.DOT_MATCHES_ALL)
    private val date = Regex("""(?i)^(today|tomorrow|\d{4}-\d\d-\d\d)\s+(?:at\s+)?(\d{1,2})(?::(\d\d))?\s*([ap]\.?\s*m\.?)?\s+(.+)$""")
    private val relative = Regex("""(?i)^in\s+(.+?)\s+(seconds?|minutes?|hours?)\s+(?:to\s+)?(.+)$""")
    private val spokenHours = "one two three four five six seven eight nine ten eleven twelve".split(" ")
    private val spokenTime = Regex("""(?i)\b(one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve)\s+([ap]\s*m)\b""")
    private val aliases = mapOf(
        "open" to Kind.APP, "launch" to Kind.APP, "खोलो" to Kind.APP, "kholo" to Kind.APP,
        "save note" to Kind.NOTE, "take a note" to Kind.NOTE, "save a note" to Kind.NOTE,
        "note" to Kind.NOTE, "नोट" to Kind.NOTE, "नोट लिखो" to Kind.NOTE,
        "call" to Kind.DIAL, "dial" to Kind.DIAL, "कॉल" to Kind.DIAL,
        "map" to Kind.MAP, "navigate to" to Kind.MAP, "रास्ता" to Kind.MAP,
        "search" to Kind.WEB, "search for" to Kind.WEB, "खोजो" to Kind.WEB, "ढूंढो" to Kind.WEB,
        "text" to Kind.SMS, "sms" to Kind.SMS, "whatsapp" to Kind.WHATSAPP,
        "email" to Kind.EMAIL, "event" to Kind.EVENT, "calendar" to Kind.EVENT,
        "remind me" to Kind.REMINDER, "reminder" to Kind.REMINDER,
        "copy" to Kind.COPY, "share" to Kind.SHARE, "ask" to Kind.CLOUD,
        "translate" to Kind.TRANSLATE,
    ).entries.sortedByDescending { it.key.length }

    fun parse(raw: String, now: LocalDateTime = LocalDateTime.now()): Action? {
        val line = raw.trim()
        if (line.isEmpty() || line.length > 8000 || line.contains("[unk]")) return null
        val clockInput = if (line.length <= TimerParser.MAX_INPUT_LENGTH) {
            val cleaned = localClock(line.trimEnd('.', '!', '?'))
                .replace(Regex("""(?i)^set (?:a )?(\d+|[a-z]+(?: [a-z]+)?)\s*[- ](seconds?|minutes?|hours?) timer$"""), "timer $1 $2")
                .replace(Regex("""(?i)(\d{1,2}):00\s*(?=[ap]\.?\s*m\.?$)"""), "$1 ")
            TimerParser.normalizeSpeech(cleaned)
        } else ""
        ClockParser.parse(clockInput)?.let {
            val label = when (it) {
                is TimerCommand.Preview -> java.time.Duration.ofSeconds(it.seconds.toLong()).let { d ->
                    listOf(d.toHours() to "hour", d.toMinutes() % 60 to "minute", d.seconds % 60 to "second")
                        .filter { pair -> pair.first > 0 }.joinToString(" ") { (n, unit) -> "$n $unit" + if (n == 1L) "" else "s" }
                }
                is ClockPreview.Alarm -> "Alarm · " + LocalTime.of(it.hour, 0).format(DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH))
            }
            return Action(Kind.CLOCK, label, clock = it)
        }
        if (line.lowercase() in listOf("files", "find file", "open files", "फाइल")) return Action(Kind.FILE, "Browse or search device files")
        val (prefix, kind) = aliases.firstOrNull { line.startsWith(it.key + " ", true) } ?: run {
            val suffix = listOf(" kholo", " खोलो", " खोलें").firstOrNull { line.endsWith(it, true) } ?: return null
            return Action(Kind.APP, line.dropLast(suffix.length).trim())
        }
        val body = line.drop(prefix.length).trim()
        if (body.isBlank()) return null
        return when (kind) {
            Kind.APP -> body.trimEnd('.', '?', '!').takeIf { it.isNotBlank() }?.let { Action(kind, it) }
            Kind.DIAL -> number(body)?.let { Action(kind, it) }
            Kind.EMAIL, Kind.SMS, Kind.WHATSAPP -> {
                val parts = (if (kind == Kind.EMAIL) email else recipient).matchEntire(body) ?: return null
                val address = if (kind == Kind.EMAIL) parts.groupValues[1] else number(parts.groupValues[1]) ?: return null
                Action(kind, parts.groupValues[2], address)
            }
            Kind.EVENT, Kind.REMINDER -> scheduled(kind, body, now)
            else -> Action(kind, body)
        }
    }

    private val hindiNumbers = "शून्य एक दो तीन चार पांच छह सात आठ नौ दस ग्यारह बारह तेरह चौदह पंद्रह सोलह सत्रह अठारह उन्नीस बीस".split(" ")
    private fun localClock(input: String): String {
        val match = Regex("""(?i)^([\p{L}\p{M}0-9]+)\s+(मिनट|सेकंड|घंटे|घंटा|minute[s]?|seconds?|ghante)(?:\s+(?:का|ka))?\s+(?:टाइमर|timer)(?:\s+(?:लगाओ|lagao))?$""")
            .matchEntire(input) ?: return input
        val rawNumber = match.groupValues[1].replace("पाँच", "पांच")
        val amount = hindiNumbers.indexOf(rawNumber).takeIf { it >= 0 }?.toString() ?: rawNumber
        val unit = when (match.groupValues[2].lowercase()) {
            "मिनट", "minute", "minutes" -> "minutes"
            "सेकंड", "second", "seconds" -> "seconds"
            else -> "hours"
        }
        return "timer $amount $unit"
    }

    private val digitNames = "zero one two three four five six seven eight nine".split(" ")
    private fun number(body: String): String? {
        val digits = body.lowercase().split(" ").joinToString("") { token ->
            when (token) {
                "plus" -> "+"
                "oh" -> "0"
                in digitNames -> digitNames.indexOf(token).toString()
                else -> token
            }
        }
        return digits.replace(Regex("""[()-]"""), "").takeIf { it.matches(Regex("""\+?\d{3,15}""")) }
    }

    private fun scheduled(kind: Kind, body: String, now: LocalDateTime): Action? {
        if (kind == Kind.REMINDER) relative.matchEntire(body)?.let {
            val duration = TimerParser.normalizeSpeech("timer " + it.groupValues[1] + " " + it.groupValues[2])
            val seconds = (TimerParser.parse(duration) as? TimerCommand.Preview)?.seconds ?: return null
            return Action(kind, it.groupValues[3], time = now.plusSeconds(seconds.toLong()))
        }
        val normalized = spokenTime.replaceFirstTime(body)
        val parts = date.matchEntire(normalized)?.groupValues ?: return null
        val day = when (parts[1].lowercase()) {
            "today" -> now.toLocalDate()
            "tomorrow" -> now.toLocalDate().plusDays(1)
            else -> runCatching { LocalDate.parse(parts[1]) }.getOrNull() ?: return null
        }
        var hour = parts[2].toInt()
        if (parts[4].isNotEmpty()) {
            if (hour !in 1..12) return null
            hour = hour % 12 + if (parts[4].startsWith("p", true)) 12 else 0
        } else if (parts[3].isEmpty()) return null
        val minute = parts[3].toIntOrNull() ?: 0
        if (hour !in 0..23 || minute !in 0..59) return null
        val time = day.atTime(hour, minute)
        if (time <= now) return null
        return Action(kind, parts[5], time = time)
    }

    private fun Regex.replaceFirstTime(body: String): String {
        val match = find(body) ?: return body
        val hour = spokenHours.indexOf(match.groupValues[1].lowercase()) + 1
        return body.replaceRange(match.range, "$hour " + match.groupValues[2])
    }

    fun plan(input: String, now: LocalDateTime = LocalDateTime.now()): List<Action> {
        val steps = input.split(Regex("""(?i)\s+and then\s+|\r?\n""")).filter { it.isNotBlank() }
        if (steps.size !in 1..6) return emptyList()
        return steps.map { parse(it, now) ?: return emptyList() }
    }
}
