package app.pocketpilot

import org.junit.Assert.assertEquals
import org.junit.Test

class TimerRangeTest {
    @Test
    fun everySupportedDurationResolvesInTextAndSpeech() {
        checkRange("second", 1, 86_400)
        checkRange("minute", 60, 1_440)
        checkRange("hour", 3_600, 24)
    }

    private fun checkRange(unit: String, secondsPerUnit: Int, limit: Int) {
        for (amount in 1..limit) {
            val suffix = if (amount == 1) unit else "${unit}s"
            val typed = "timer $amount $suffix"
            val spoken = "set a timer for ${numberWords(amount)} $suffix"
            val expected = TimerCommand.Preview(amount * secondsPerUnit)
            assertEquals(typed, expected, TimerParser.parse(typed))
            assertEquals(spoken, expected, TimerParser.parse(TimerParser.normalizeSpeech(spoken)))
        }

        for (amount in listOf(0, limit + 1)) {
            val typed = "timer $amount ${unit}s"
            val spoken = "timer ${numberWords(amount)} ${unit}s"
            assertEquals(typed, TimerCommand.Invalid, TimerParser.parse(typed))
            assertEquals(spoken, TimerCommand.Invalid, TimerParser.parse(TimerParser.normalizeSpeech(spoken)))
        }
    }

    // Generate English fixtures independently of the production parser.
    private fun numberWords(number: Int): String {
        if (number < 20) return small[number]
        val (divisor, group) = when {
            number >= 1_000 -> 1_000 to " thousand"
            number >= 100 -> 100 to " hundred"
            else -> 10 to ""
        }
        val prefix = if (divisor == 10) tens[number / 10] else numberWords(number / divisor) + group
        val remainder = number % divisor
        return if (remainder == 0) prefix else "$prefix ${numberWords(remainder)}"
    }

    private val small = "zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen".split(' ')
    private val tens = listOf("", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety")
}
