package app.pocketpilot

import org.junit.Assert.assertEquals
import org.junit.Test

class TimerParserTest {
    @Test
    fun voiceCommandUsesTheSameValidation() {
        fun speech(text: String) = TimerParser.parse(TimerParser.normalizeSpeech(text))
        assertEquals(TimerCommand.Preview(720), speech("Set a timer for twelve minutes."))
        assertEquals(TimerCommand.Preview(720), speech("set a timer for 12 minutes"))
        assertEquals(TimerCommand.Invalid, speech("set a timer for twelve"))
        assertEquals(TimerCommand.Invalid, speech("set a timer for twelve minutes [unk]"))
        assertEquals(TimerCommand.Preview(45), speech("set a timer for forty-five seconds"))
        assertEquals(TimerCommand.Preview(21_600), speech("timer six hours"))
        assertEquals(TimerCommand.Preview(86_400), speech("timer twenty four hours"))
        assertEquals(TimerCommand.Preview(86_399), speech("timer eighty six thousand three hundred and ninety nine seconds"))
        assertEquals(TimerCommand.Preview(101), speech("timer one hundred and one seconds"))
        assertEquals(TimerCommand.Invalid, speech("timer twenty five hours"))
        assertEquals(TimerCommand.Invalid, speech("timer one two seconds"))
        assertEquals(TimerCommand.Invalid, speech("timer -5 seconds"))
        assertEquals(TimerCommand.Invalid, speech("timer zero seconds"))
    }
    @Test
    fun supportedCommandsConvertToSeconds() {
        val cases = mapOf(
            "timer 12 minutes" to 720,
            " Set a timer for 12 minutes " to 720,
            "TIMER 5S" to 5,
            "timer 1 hr" to 3600,
            "timer 1440 min" to 86400,
            "timer 24 hours" to 86400,
            "timer 86400s" to 86400,
        )
        cases.forEach { (input, seconds) ->
            assertEquals(input, TimerCommand.Preview(seconds), TimerParser.parse(input))
        }
    }

    @Test
    fun invalidCommandsDoNotProduceAnAction() {
        val cases = listOf(
            "", "timer", "timer 0s", "timer 1", "timer -5s", "timer 1.5h",
            "timer 1h 5m", "timer 25h", "timer 86401s", "timer 1441m",
            "timer 999999999999h", "timer 12m and 10m", "delete notes",
            " ".repeat(TimerParser.MAX_INPUT_LENGTH) + "timer 5s",
        )
        cases.forEach { input ->
            assertEquals(input, TimerCommand.Invalid, TimerParser.parse(input))
        }
    }
}

