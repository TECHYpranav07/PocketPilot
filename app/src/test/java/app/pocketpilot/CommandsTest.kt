package app.pocketpilot

import java.time.LocalDateTime
import org.junit.Assert.*
import org.junit.Test

class CommandsTest {
    @Test fun recognizesProviderFormattingWithoutChangingFreeText() {
        assertEquals(ClockPreview.Alarm(7), Commands.parse("Set an alarm for 7:00 AM.")?.clock)
        assertEquals(TimerCommand.Preview(720), Commands.parse("Set a 12-minute timer.")?.clock)
        assertEquals(Action(Kind.APP, "Camera"), Commands.parse("Open Camera."))
        assertEquals(Action(Kind.NOTE, "Meet Sam!"), Commands.parse("Take a note Meet Sam!"))
        assertNull(Commands.parse("alarm 7:30 AM"))
    }
    private val now = LocalDateTime.of(2026, 12, 31, 21, 0)

    @Test fun retainsClockActionsAndRejectsAmbiguousTimes() {
        assertEquals(ClockPreview.Alarm(7), Commands.parse("set an alarm for seven a m")?.clock)
        assertEquals(TimerCommand.Preview(45), Commands.parse("set a timer for forty five seconds")?.clock)
        assertNull(Commands.parse("alarm seven"))
        assertNull(Commands.parse("timer 2 hours 15 minutes"))
    }

    @Test fun routinesAreValidatedBeforeAnyStep() {
        val actions = Commands.plan("note Pack lunch and then open Camera")
        assertEquals(listOf(Kind.NOTE, Kind.APP), actions.map { it.kind })
        assertEquals("Pack lunch", actions.first().text)
        assertTrue(Commands.plan("note Buy bread and then launch").isEmpty())
        assertTrue(Commands.plan("note bread\n".repeat(7)).isEmpty())
        assertTrue(Commands.plan("set an alarm for [unk]").isEmpty())
    }

    @Test fun calendarAndRemindersUseExplicitDatesAndLocalTime() {
        assertEquals(now.plusMinutes(10), Commands.parse("remind me in ten minutes to stretch", now)?.time)
        assertEquals(now.plusHours(12), Commands.parse("event tomorrow at nine am Class", now)?.time)
        assertEquals(now.plusHours(4), Commands.parse("event 2027-01-01 01:00 Class", now)?.time)
        assertNull(Commands.parse("event today 2 pm Class", now))
        assertNull(Commands.parse("event 2027-02-29 13:00 Class", now))
        assertNull(Commands.parse("event tomorrow 8 Class", now))
        assertNull(Commands.parse("event tomorrow 25:00 Class", now))
    }

    @Test fun typedDraftsKeepRecipientAndBodySeparate() {
        assertEquals(Action(Kind.SMS, "On my way", "5550100"), Commands.parse("text 5550100 On my way"))
        assertEquals(Action(Kind.EMAIL, "Notes", "a@example.com"), Commands.parse("email a@example.com Notes"))
        assertEquals(Action(Kind.WHATSAPP, "Hello", "+15550100"), Commands.parse("whatsapp +15550100 Hello"))
        assertEquals(Action(Kind.DIAL, "5550100"), Commands.parse("call five five five zero one zero zero"))
        assertNull(Commands.parse("email user@example.com"))
        assertNull(Commands.parse("call *123#"))
    }

    @Test fun parsesLanguagesAndPreservesUserText() {
        assertEquals(Action(Kind.APP, "Camera"), Commands.parse("Camera kholo"))
        assertEquals(TimerCommand.Preview(300), Commands.parse("पाँच मिनट का टाइमर लगाओ")?.clock)
        assertEquals(Action(Kind.NOTE, "दूध लाना"), Commands.parse("नोट दूध लाना"))
        assertEquals(Action(Kind.NOTE, "Camera kholo"), Commands.parse("note Camera kholo"))
        assertEquals(Action(Kind.MAP, "Hyderabad"), Commands.parse("navigate to Hyderabad"))
        assertEquals(Action(Kind.WEB, "train timetable"), Commands.parse("search for train timetable"))
    }

    @Test fun sharedTextRequiresExplicitAction() {
        val result = suggestions("open Camera\nLocation: Hall A\n2099-12-12 09:30")
        assertFalse(result.any { it.kind == Kind.APP })
        assertEquals("Hall A", result.first { it.kind == Kind.MAP }.text)
        assertEquals(9, result.first { it.kind == Kind.EVENT }.time?.hour)
        assertFalse(result.any { it.kind == Kind.DIAL })
        assertTrue(suggestions(" ").isEmpty())
    }
}
