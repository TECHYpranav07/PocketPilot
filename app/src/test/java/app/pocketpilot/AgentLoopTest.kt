package app.pocketpilot

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentLoopTest {
    private val screen = ScreenSnapshot(
        packageName = "example.chat",
        appLabel = "Chat",
        nodes = listOf("Search", "Draft", "Send", "Delete").mapIndexed { index, label ->
            UiNodeSnapshot(
                id = index + 1, text = label, contentDesc = "", className = "View",
                clickable = index != 1, editable = index == 1, scrollable = false,
                bounds = RectBox(0, index * 50, 120, index * 50 + 40),
            )
        },
        capturedAtMs = 0L,
    )
    private val click = """{"type":"click","node_id":1}"""
    private val type = """{"type":"type","node_id":2,"text":"hello"}"""

    private fun next(step: String, mode: SkydiveMode = SkydiveMode.DO) =
        SkydivePlanner.parseAgentDecisionJson(
            """{"done":false,"needs_confirmation":false,"step":$step}""", mode, screen,
        )

    @Test
    fun agentPromptRequiresSilentFactualCompletion() {
        val prompt = SkydivePlanner.buildAgentSystemPrompt(
            "open WhatsApp", emptyList(), listOf("WhatsApp"), "2026-12-22T12:00",
        )
        assertTrue(prompt.contains("Never ask follow-up questions"))
        assertTrue(prompt.contains("""Never use "sir", polite filler, or conversational replies"""))
        assertTrue(prompt.contains("""Never emit an "answer" step that asks a question or suggests next steps"""))
        assertTrue(prompt.contains("immediately return done with a 2-5 word factual status"))
        assertTrue(prompt.contains("""{"done": true, "summary": "Opened WhatsApp"}"""))
    }

    @Test
    fun completionIgnoresAnyStep() {
        val raw = "```json\n" + """{"done":true,"summary":"Finished","step":$click}""" + "\n```"
        val decision = SkydivePlanner.parseAgentDecisionJson(raw, SkydiveMode.DO, screen)
        assertTrue(decision.done)
        assertNull(decision.step)
        assertEquals("Finished", decision.summary)
        assertFalse(decision.needsConfirmation)
        assertEquals("groq-agent", decision.source)
    }

    @Test
    fun clickAndDraftTargetCurrentPackage() {
        val search = next(click)
        assertFalse(search.done)
        assertFalse(search.needsConfirmation)
        assertEquals(screen.packageName, (search.step as SkydiveStep.UiClick).packageName)
        val draft = next(type)
        val step = draft.step as SkydiveStep.UiType
        assertFalse(draft.done)
        assertEquals("hello", step.textToType)
        assertEquals(screen.packageName, step.packageName)
        assertFalse(step.isSensitive())
        assertFalse(draft.needsConfirmation)
    }

    @Test
    fun repeatedPlannerClickStopsAfterReturningToSameScreen() {
        val runtime = AgentRuntime()
        runtime.beginSession()
        val step = requireNotNull(next(click).step)
        assertFalse(runtime.recordAndCheckLoop(screen.screenFingerprint(), step.verifiedSummary()))
        val other = screen.copy(packageName = "example.search")
        assertFalse(runtime.recordAndCheckLoop(other.screenFingerprint(), "System: Go back"))
        val returned = screen.copy(capturedAtMs = 800L)
        assertTrue(runtime.recordAndCheckLoop(returned.screenFingerprint(), step.verifiedSummary()))
    }

    @Test
    fun commandsProduceOneAction() {
        val open = next("""{"type":"command","command":"open Camera"}""")
        assertFalse(open.done)
        assertEquals(Kind.APP, (open.step as SkydiveStep.AppAction).action.kind)
        assertTrue(next("""{"type":"command","command":"call 5550100"}""").needsConfirmation)
    }

    @Test
    fun unknownNodesAndMissingStepsStop() {
        for (step in listOf("""{"type":"click","node_id":999,"instruction":"Tap it"}""",
            """{"type":"click","node_id":999}""", "null")) {
            val result = next(step)
            assertTrue(result.done)
            assertTrue(result.step is SkydiveStep.SpeakAnswer)
        }
    }

    @Test
    fun malformedOutputIsBounded() {
        val raw = "bad".repeat(100)
        val result = SkydivePlanner.parseAgentDecisionJson(raw, SkydiveMode.DO, null)
        assertTrue(result.done)
        assertEquals("groq-fallback", result.source)
        assertEquals(raw.take(240), result.summary)
        assertEquals(SkydiveStep.SpeakAnswer(result.summary), result.step)
    }

    @Test
    fun sensitiveLabelOrInstructionOverridesModel() {
        for (id in listOf(3, 4)) {
            assertTrue(next("""{"type":"click","node_id":$id}""").needsConfirmation)
        }
        assertTrue(next("""{"type":"click","node_id":1,"instruction":"Tap Send"}""").needsConfirmation)
    }

    @Test
    fun showModeHighlightsBothActions() {
        for (obj in listOf(click, type)) {
            val highlight = next(obj, SkydiveMode.SHOW).step as SkydiveStep.UiHighlight
            assertEquals(screen.packageName, highlight.packageName)
        }
    }

    @Test
    fun voiceDecisionsMatchCompleteEnglishAndHinglishPhrases() {
        for (text in listOf(" Yes! ", "go ahead", "HAAN", "bhej do.")) {
            assertEquals(VoiceConfirmDecision.CONFIRM, parseVoiceDecision(text))
        }
        for (text in listOf("No", "don't", "nahi", "mat karo!")) {
            assertEquals(VoiceConfirmDecision.CANCEL, parseVoiceDecision(text))
        }
        for (text in listOf("STOP.", "stop listening", "ruko", "band karo")) {
            assertEquals(VoiceConfirmDecision.STOP, parseVoiceDecision(text))
        }
        assertNull(parseVoiceDecision("don't send it"))
        assertNull(parseVoiceDecision("maybe"))
    }

    @Test
    fun multiStepGoalsSkipLocalPlanning() {
        assertTrue(SkydivePlanner.isSingleStepLocalCandidate("open Camera"))
        assertFalse(SkydivePlanner.isSingleStepLocalCandidate("open WhatsApp and go to Aditya chat and scroll up"))
        assertFalse(SkydivePlanner.isSingleStepLocalCandidate("open WhatsApp and type hello"))
        assertFalse(SkydivePlanner.isSingleStepLocalCandidate("launch WhatsApp scroll up"))
    }

    @Test
    fun onlyFirstTextStepCanUseLocalShortcut() = runBlocking {
        suspend fun plan(history: List<AgentStepHistory>, image: String? = null) =
            SkydivePlanner.planNextAgentStep(
                "open Camera", history, SkydiveMode.DO, screen, emptyList(), "", "primary",
                emptyList(), "vision", image,
            )
        assertEquals("local", plan(emptyList()).source)
        assertEquals("local-hint", plan(emptyList(), "image").source)
        val prior = AgentStepHistory(1, "Open Camera", true, screen.packageName)
        assertEquals("local-hint", plan(listOf(prior)).source)
    }
}
