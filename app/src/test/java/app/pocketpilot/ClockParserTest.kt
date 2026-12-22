package app.pocketpilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ClockParserTest {
    @Test
    fun convertsSpokenAndTypedAlarmTimes() {
        assertEquals(ClockPreview.Alarm(7), ClockParser.parse("set an alarm for seven a m"))
        assertEquals(ClockPreview.Alarm(7), ClockParser.parse("Set an alarm for 7 a.m."))
        assertEquals(ClockPreview.Alarm(0), ClockParser.parse("alarm twelve am"))
        assertEquals(ClockPreview.Alarm(12), ClockParser.parse("alarm twelve pm"))
        for (hour in 1..12) {
            assertEquals(ClockPreview.Alarm(hour % 12), ClockParser.parse("alarm $hour am"))
            assertEquals(ClockPreview.Alarm(hour % 12 + 12), ClockParser.parse("alarm $hour pm"))
        }
    }

    @Test
    fun rejectsInvalidOrAmbiguousAlarms() {
        for (command in listOf(
            "alarm seven", "alarm zero am", "alarm 13 pm", "alarm 7:15 am", "alarm seven am [unk]",
        )) {
            assertNull(command, ClockParser.parse(command))
        }
    }

    @Test
    fun clockParserStillAcceptsTimerCommands() {
        assertEquals(TimerCommand.Preview(720), ClockParser.parse("timer 12 minutes"))
    }
}
