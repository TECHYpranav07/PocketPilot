package app.pocketpilot

import java.util.Locale

sealed interface ClockPreview {
    data class Alarm(val hour: Int) : ClockPreview
}

object ClockParser {
    private val alarm = Regex("""(?:set\s+an?\s+)?alarm\s+(?:for\s+)?([a-z]+|[0-9]{1,2})\s*(a\.?\s*m\.?|p\.?\s*m\.?)""")
    private val hours = "one two three four five six seven eight nine ten eleven twelve".split(' ')

    fun parse(input: String): ClockPreview? {
        if (input.length > TimerParser.MAX_INPUT_LENGTH) return null
        val match = alarm.matchEntire(input.trim().lowercase(Locale.ROOT))
            ?: return TimerParser.parse(input) as? TimerCommand.Preview
        val spokenHour = match.groupValues[1]
        val hour = spokenHour.toIntOrNull() ?: (hours.indexOf(spokenHour) + 1)
        if (hour !in 1..12) return null
        return ClockPreview.Alarm(hour % 12 + if (match.groupValues[2].startsWith('p')) 12 else 0)
    }
}
