package app.pocketpilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OutcomeVerifierTest {
    private val bounds = RectBox(0, 0, 100, 50)
    private val node = UiNodeSnapshot(1, "Inbox", "", "View", true, false, false, bounds)
    private val screen = ScreenSnapshot("example.mail", "Mail", listOf(node), 1L)
    private val click = SkydiveStep.UiClick(1, "Inbox", bounds, "Tap Inbox")
    private val type = SkydiveStep.UiType(2, "Draft", "hello", bounds, "Type hello")

    private fun withNode(value: UiNodeSnapshot) = screen.copy(nodes = listOf(value))

    @Test
    fun fingerprintIgnoresCaptureTimeAndVolatileLabels() {
        val first = withNode(node.copy(text = "Inbox (4) 10:45"))
        val later = withNode(node.copy(text = "  INBOX (17) 11:05")).copy(capturedAtMs = 100L)
        assertEquals(first.screenFingerprint(), later.screenFingerprint())
        for (changed in listOf(withNode(node.copy(selected = true)), withNode(node.copy(text = "Sent")),
            screen.copy(packageName = "other"), screen.copy(hasSensitiveField = true))) {
            assertNotEquals(screen.screenFingerprint(), changed.screenFingerprint())
        }
    }

    @Test
    fun clickDetectsSelectionAndDisappearanceOutsideKeyNodes() {
        val controls = (2..17).map { node.copy(id = it, text = "Tab", selected = true) }
        val before = screen.copy(nodes = controls + node)
        val gone = screen.copy(nodes = controls)
        val selected = screen.copy(nodes = controls + node.copy(selected = true))
        assertEquals(before.screenFingerprint(), gone.screenFingerprint())
        assertEquals(before.screenFingerprint(), selected.screenFingerprint())
        assertTrue(OutcomeVerifier.verify(click, before, gone).changed)
        assertTrue(OutcomeVerifier.verify(click, before, selected).changed)
        assertFalse(OutcomeVerifier.verify(click, selected, selected).changed)
        assertFalse(OutcomeVerifier.verify(click, before, before).changed)
    }

    @Test
    fun typingChecksEditableContentAndNodeChanges() {
        val draft = node.copy(id = 2, editable = true, text = "Draft")
        val before = withNode(draft)
        val typed = withNode(draft.copy(text = "hello"))
        assertFalse(OutcomeVerifier.verify(type, before, before).changed)
        assertTrue(OutcomeVerifier.verify(type, before, typed).changed)
        assertTrue(OutcomeVerifier.verify(type, typed, typed).changed)
        assertFalse(OutcomeVerifier.verify(type, before, withNode(draft.copy(id = 3))).changed)
    }

    @Test
    fun navigationRequiresStructuralOrPackageChange() {
        for (step in listOf(SkydiveStep.UiSystem("back", "Back"), SkydiveStep.UiScroll("down", "Scroll"))) {
            assertFalse(OutcomeVerifier.verify(step, screen, screen.copy(capturedAtMs = 9L)).changed)
            assertTrue(OutcomeVerifier.verify(step, screen, screen.copy(packageName = "other")).changed)
            assertTrue(OutcomeVerifier.verify(step, screen, withNode(node.copy(text = "Sent"))).changed)
        }
    }

    @Test
    fun appLaunchChecksPackageLabelAndPlaybook() {
        fun launch(name: String) = SkydiveStep.AppAction(Action(Kind.APP, name), "Launch")
        val messages = screen.copy(packageName = "com.google.android.apps.messaging")
        assertTrue(OutcomeVerifier.verify(launch("Messages"), messages, messages).changed)
        assertTrue(OutcomeVerifier.verify(launch("mail"), screen, screen.copy(packageName = "other")).changed)
        val compact = screen.copy(packageName = "org.examplemail")
        assertTrue(OutcomeVerifier.verify(launch("example mail"), compact, compact).changed)
        assertTrue(OutcomeVerifier.verify(launch("Mail"), messages, messages).changed)
        assertFalse(OutcomeVerifier.verify(launch("Camera"), screen, screen).changed)
    }

    @Test
    fun missingSnapshotFailsOnlyStepsThatNeedObservation() {
        val result = OutcomeVerifier.verify(click, screen, null)
        assertFalse(result.changed)
        assertEquals("No screen snapshot after action", result.reason)
        assertTrue(OutcomeVerifier.verify(SkydiveStep.SpeakAnswer("Done"), null, null).changed)
        assertTrue(OutcomeVerifier.verify(SkydiveStep.AppAction(Action(Kind.NOTE, "note"), ""), null, null).changed)
    }

    @Test
    fun runtimeResetsVisitedPairsPerSession() {
        val runtime = AgentRuntime()
        assertEquals(AgentRuntimeState.IDLE, runtime.state)
        val first = runtime.beginSession()
        runtime.transition(AgentRuntimeState.PLANNING)
        assertEquals(AgentRuntimeState.PLANNING, runtime.state)
        repeat(2) { assertFalse(runtime.recordAndCheckLoop(" ", "Tap")) }
        assertFalse(runtime.recordAndCheckLoop(" screen ", " Tap "))
        assertFalse(runtime.recordAndCheckLoop("other", "tap"))
        assertFalse(runtime.recordAndCheckLoop("screen", "back"))
        assertTrue(runtime.recordAndCheckLoop("screen", "tap"))
        assertEquals(first + 1, runtime.beginSession())
        assertFalse(runtime.recordAndCheckLoop("screen", "tap"))
    }
}
