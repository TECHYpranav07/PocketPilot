package app.pocketpilot

import java.util.Locale

sealed interface TimerCommand {
    data class Preview(val seconds: Int) : TimerCommand, ClockPreview
    data object Invalid : TimerCommand
}

object TimerParser {
    private val small = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(' ')
    private val tens = "twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
    private val spokenSyntax = Regex("""(?:set\s+(?:a\s+)?)?timer\s+(?:for\s+)?(.+?)\s+(seconds?|minutes?|hours?)""")
    val voiceGrammar = (small + tens + listOf(
        "hundred", "thousand", "and", "set a timer for", "timer",
        "second", "seconds", "minute", "minutes", "hour", "hours",
        "set an alarm for", "alarm", "a m", "p m", "am", "pm", "[unk]",
    )).joinToString(prefix = "[", postfix = "]") { "\"$it\"" }

    fun normalizeSpeech(text: String): String {
        val normalized = text.trim().trimEnd('.').lowercase(Locale.ROOT)
            .replace(Regex("(?<=[a-z])-(?=[a-z])"), " ")
        val match = spokenSyntax.matchEntire(normalized) ?: return normalized
        val words = match.groupValues[1].split(Regex("""\s+"""))
        val amount = words.singleOrNull()?.toIntOrNull() ?: spokenNumber(words) ?: return normalized
        return "timer $amount ${match.groupValues[2]}"
    }

    private fun spokenNumber(words: List<String>): Int? {
        fun underHundred(parts: List<String>): Int? {
            if (parts.size == 1) {
                val index = small.indexOf(parts[0])
                if (index >= 0) return index
            }
            if (parts.size !in 1..2) return null
            val tensIndex = tens.indexOf(parts[0])
            if (tensIndex < 0) return null
            val ones = if (parts.size == 2) small.indexOf(parts[1]).takeIf { it in 1..9 } ?: return null else 0
            return (tensIndex + 2) * 10 + ones
        }

        fun underThousand(parts: List<String>): Int? {
            if (parts.getOrNull(1) != "hundred") return underHundred(parts)
            val hundreds = small.indexOf(parts[0]).takeIf { it in 1..9 } ?: return null
            val rest = parts.drop(2)
            if (rest.isEmpty()) return hundreds * 100
            val remainder = underHundred(if (rest.first() == "and") rest.drop(1) else rest)
            return hundreds * 100 + (remainder?.takeIf { it > 0 } ?: return null)
        }

        val split = words.indexOf("thousand")
        if (split < 0) return underThousand(words)
        val thousands = underHundred(words.take(split))?.takeIf { it > 0 } ?: return null
        val rest = words.drop(split + 1)
        if (rest.isEmpty()) return thousands * 1000
        val remainder = underThousand(if (rest.first() == "and") rest.drop(1) else rest)
        return thousands * 1000 + (remainder?.takeIf { it > 0 } ?: return null)
    }
    const val MAX_INPUT_LENGTH = 120
    private const val MAX_SECONDS = 86_400
    private val syntax = Regex(
        """(?:set\s+(?:a\s+)?)?timer\s+(?:for\s+)?([0-9]{1,5})\s*(seconds?|secs?|s|minutes?|mins?|m|hours?|hrs?|h)""",
        RegexOption.IGNORE_CASE,
    )

    fun parse(input: String): TimerCommand {
        if (input.length > MAX_INPUT_LENGTH) return TimerCommand.Invalid
        val match = syntax.matchEntire(input.trim()) ?: return TimerCommand.Invalid
        val amount = match.groupValues[1].toInt()
        val factor = when (match.groupValues[2].first().lowercaseChar()) {
            'h' -> 3600
            'm' -> 60
            else -> 1
        }
        if (amount !in 1..(MAX_SECONDS / factor)) return TimerCommand.Invalid
        return TimerCommand.Preview(amount * factor)
    }
}
