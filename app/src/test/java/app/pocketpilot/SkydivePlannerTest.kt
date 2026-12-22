package app.pocketpilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class SkydivePlannerTest {
    private val fixedNow = LocalDateTime.of(2026, 12, 22, 17, 30)

    private fun sampleScreen(): ScreenSnapshot = ScreenSnapshot(
        packageName = "com.example.demo",
        appLabel = "Demo App",
        nodes = listOf(
            UiNodeSnapshot(
                id = 1,
                text = "Settings",
                contentDesc = "",
                className = "android.widget.Button",
                clickable = true,
                editable = false,
                scrollable = false,
                bounds = RectBox(800, 100, 1020, 200),
            ),
            UiNodeSnapshot(
                id = 2,
                text = "",
                contentDesc = "Search",
                className = "android.widget.ImageButton",
                clickable = true,
                editable = false,
                scrollable = false,
                bounds = RectBox(650, 100, 770, 200),
            ),
            UiNodeSnapshot(
                id = 3,
                text = "Type a message",
                contentDesc = "",
                className = "android.widget.EditText",
                clickable = true,
                editable = true,
                scrollable = false,
                bounds = RectBox(40, 1900, 820, 2020),
            ),
            UiNodeSnapshot(
                id = 4,
                text = "Send",
                contentDesc = "",
                className = "android.widget.Button",
                clickable = true,
                editable = false,
                scrollable = false,
                bounds = RectBox(840, 1900, 1040, 2020),
            ),
            UiNodeSnapshot(
                id = 5,
                text = "Delete account",
                contentDesc = "",
                className = "android.widget.Button",
                clickable = true,
                editable = false,
                scrollable = false,
                bounds = RectBox(100, 500, 600, 620),
            ),
        ),
        capturedAtMs = 1000L,
    )

    @Test
    fun localFastPathTimerAndOpenApp() {
        val timerPlan = SkydivePlanner.planLocal("timer 5 minutes", SkydiveMode.SHOW, null, fixedNow)
        assertNotNull(timerPlan)
        assertEquals("local", timerPlan!!.source)
        assertEquals(1, timerPlan.steps.size)
        val timerStep = timerPlan.steps.first() as SkydiveStep.AppAction
        assertEquals(Kind.CLOCK, timerStep.action.kind)

        val appPlan = SkydivePlanner.planLocal("open Camera", SkydiveMode.DO, null, fixedNow)
        assertNotNull(appPlan)
        assertEquals("local", appPlan!!.source)
        val appStep = appPlan.steps.first() as SkydiveStep.AppAction
        assertEquals(Kind.APP, appStep.action.kind)
        assertEquals("Camera", appStep.action.text)
        assertFalse(appPlan.needsConfirmation)
    }

    @Test
    fun localScreenShowAndDoFallback() {
        val screen = sampleScreen()

        val showPlan = SkydivePlanner.planLocal("show Settings", SkydiveMode.SHOW, screen, fixedNow)
        assertNotNull(showPlan)
        assertEquals(SkydiveMode.SHOW, showPlan!!.mode)
        val highlight = showPlan.steps.first() as SkydiveStep.UiHighlight
        assertEquals(1, highlight.nodeId)
        assertEquals("Settings", highlight.label)

        val tapPlan = SkydivePlanner.planLocal("tap Search", SkydiveMode.DO, screen, fixedNow)
        assertNotNull(tapPlan)
        assertEquals(SkydiveMode.DO, tapPlan!!.mode)
        val click = tapPlan.steps.first() as SkydiveStep.UiClick
        assertEquals(2, click.nodeId)
        assertTrue(tapPlan.needsConfirmation)

        val scrollPlan = SkydivePlanner.planLocal("scroll down", SkydiveMode.DO, screen, fixedNow)
        assertNotNull(scrollPlan)
        val scroll = scrollPlan!!.steps.first() as SkydiveStep.UiScroll
        assertEquals("down", scroll.direction)

        val backPlan = SkydivePlanner.planLocal("go back", SkydiveMode.DO, screen, fixedNow)
        assertNotNull(backPlan)
        val sys = backPlan!!.steps.first() as SkydiveStep.UiSystem
        assertEquals("back", sys.systemAction)

        val typePlan = SkydivePlanner.planLocal("type hello in message", SkydiveMode.DO, screen, fixedNow)
        assertNotNull(typePlan)
        val typeStep = typePlan!!.steps.first() as SkydiveStep.UiType
        assertEquals(3, typeStep.nodeId)
        assertEquals("hello", typeStep.textToType)
        assertTrue(typePlan.needsConfirmation)
    }

    @Test
    fun parseGroqPlanJsonAllStepTypes() {
        val screen = sampleScreen()
        val json = """
            {
              "summary": "Multi-step plan",
              "needs_confirmation": false,
              "steps": [
                {"type": "highlight", "node_id": 1, "instruction": "Look at Settings"},
                {"type": "click", "node_id": 2, "instruction": "Tap Search"},
                {"type": "type", "node_id": 3, "text": "Groq", "instruction": "Type Groq"},
                {"type": "scroll", "direction": "up", "instruction": "Scroll up"},
                {"type": "system", "action": "home", "instruction": "Go home"},
                {"type": "command", "command": "note buy coffee", "instruction": "Save coffee note"},
                {"type": "answer", "text": "Done!"}
              ]
            }
        """.trimIndent()

        val plan = SkydivePlanner.parseGroqPlanJson(json, SkydiveMode.DO, screen, fixedNow)
        assertEquals("groq", plan.source)
        assertEquals(7, plan.steps.size)
        assertTrue(plan.steps[0] is SkydiveStep.UiHighlight)
        assertTrue(plan.steps[1] is SkydiveStep.UiClick)
        assertTrue(plan.steps[2] is SkydiveStep.UiType)
        assertEquals("up", (plan.steps[3] as SkydiveStep.UiScroll).direction)
        assertEquals("home", (plan.steps[4] as SkydiveStep.UiSystem).systemAction)
        assertEquals(Kind.NOTE, (plan.steps[5] as SkydiveStep.AppAction).action.kind)
        assertEquals("Done!", (plan.steps[6] as SkydiveStep.SpeakAnswer).answer)
        assertTrue(plan.needsConfirmation)
    }

    @Test
    fun hallucinatedNodeIdsAreFilteredOut() {
        val screen = sampleScreen()
        val json = """
            {
              "summary": "Bad node",
              "needs_confirmation": false,
              "steps": [
                {"type": "click", "node_id": 999, "instruction": "Tap imaginary button"},
                {"type": "highlight", "node_id": 888, "instruction": "Ghost node"}
              ]
            }
        """.trimIndent()

        val plan = SkydivePlanner.parseGroqPlanJson(json, SkydiveMode.DO, screen, fixedNow)
        assertTrue(plan.steps.all { it is SkydiveStep.SpeakAnswer })
    }

    @Test
    fun stripsCodeFencesAndHandlesMalformedJson() {
        val fenced = """
            ```json
            {"summary":"Hi","needs_confirmation":false,"steps":[{"type":"answer","text":"Hello from Groq"}]}
            ```
        """.trimIndent()
        val parsed = SkydivePlanner.parseGroqPlanJson(fenced, SkydiveMode.SHOW, null, fixedNow)
        assertEquals("groq", parsed.source)
        assertEquals("Hello from Groq", (parsed.steps.first() as SkydiveStep.SpeakAnswer).answer)

        val broken = SkydivePlanner.parseGroqPlanJson("{not valid json", SkydiveMode.SHOW, null, fixedNow)
        assertEquals("groq-fallback", broken.source)
        assertTrue(broken.steps.first() is SkydiveStep.SpeakAnswer)
    }

    @Test
    fun sensitiveActionsForceConfirmation() {
        val screen = sampleScreen()

        val sendJson = """{"summary":"Send","needs_confirmation":false,"steps":[{"type":"click","node_id":4,"instruction":"Click it"}]}"""
        val sendPlan = SkydivePlanner.parseGroqPlanJson(sendJson, SkydiveMode.DO, screen, fixedNow)
        assertTrue(sendPlan.needsConfirmation)

        val deleteJson = """{"summary":"Delete","needs_confirmation":false,"steps":[{"type":"click","node_id":5,"instruction":"Press button"}]}"""
        val deletePlan = SkydivePlanner.parseGroqPlanJson(deleteJson, SkydiveMode.DO, screen, fixedNow)
        assertTrue(deletePlan.needsConfirmation)

        val smsJson = """{"summary":"Text","needs_confirmation":false,"steps":[{"type":"command","kind":"SMS","recipient":"5550100","text":"Hi","instruction":"Text friend"}]}"""
        val smsPlan = SkydivePlanner.parseGroqPlanJson(smsJson, SkydiveMode.DO, null, fixedNow)
        assertTrue(smsPlan.needsConfirmation)

        val callJson = """{"summary":"Call","needs_confirmation":false,"steps":[{"type":"command","command":"call 5550100","instruction":"Call"}]}"""
        val callPlan = SkydivePlanner.parseGroqPlanJson(callJson, SkydiveMode.DO, null, fixedNow)
        assertTrue(callPlan.needsConfirmation)

        val emailJson = """{"summary":"Email","needs_confirmation":false,"steps":[{"type":"command","command":"email a@b.com Hi","instruction":"Email"}]}"""
        val emailPlan = SkydivePlanner.parseGroqPlanJson(emailJson, SkydiveMode.DO, null, fixedNow)
        assertTrue(emailPlan.needsConfirmation)

        val waJson = """{"summary":"WhatsApp","needs_confirmation":false,"steps":[{"type":"command","command":"whatsapp 15550100 Hey","instruction":"WhatsApp"}]}"""
        val waPlan = SkydivePlanner.parseGroqPlanJson(waJson, SkydiveMode.DO, null, fixedNow)
        assertTrue(waPlan.needsConfirmation)
    }

    @Test
    fun showModeDowngradesClicksToHighlights() {
        val screen = sampleScreen()
        val json = """{"summary":"Click","needs_confirmation":false,"steps":[{"type":"click","node_id":1,"instruction":"Tap Settings"}]}"""
        val plan = SkydivePlanner.parseGroqPlanJson(json, SkydiveMode.SHOW, screen, fixedNow)
        assertTrue(plan.steps.first() is SkydiveStep.UiHighlight)
    }

    @Test
    fun redactSensitiveTextAndCompactPromptTruncation() {
        assertEquals("[REDACTED]", redactSensitiveText("mySecret123", isPassword = true))
        val otpRedacted = redactSensitiveText("Your OTP is 482910 for login", isPassword = false)
        assertFalse(otpRedacted.contains("482910"))
        assertTrue(otpRedacted.contains("[REDACTED]"))

        val manyNodes = (1..70).map { i ->
            UiNodeSnapshot(
                id = i,
                text = "Item $i",
                contentDesc = "",
                className = "android.widget.TextView",
                clickable = true,
                editable = false,
                scrollable = false,
                bounds = RectBox(0, i * 20, 400, i * 20 + 18),
            )
        }
        val prompt = ScreenSnapshot("com.test", "TestApp", manyNodes, 0L).toCompactPrompt(maxNodes = 10)
        assertTrue(prompt.contains("App: TestApp (com.test)"))
        assertTrue(prompt.contains("Visible controls (10 of 70):"))
        assertTrue(prompt.contains("[#10]"))
        assertFalse(prompt.contains("[#11]"))
    }

    @Test
    fun perStepSensitivityPreservedOnLaterSteps() {
        val screen = sampleScreen()
        val json = """
            {
              "summary": "Navigate then delete",
              "needs_confirmation": false,
              "steps": [
                {"type": "click", "node_id": 1, "instruction": "Open Settings"},
                {"type": "click", "node_id": 5, "instruction": "Clean up"}
              ]
            }
        """.trimIndent()

        val plan = SkydivePlanner.parseGroqPlanJson(json, SkydiveMode.DO, screen, fixedNow)
        assertEquals(2, plan.steps.size)
        assertFalse(plan.steps[0].isSensitive())
        assertTrue(plan.steps[1].isSensitive())
        assertTrue(plan.needsConfirmation)
    }

    @Test
    fun verifiedSummaryIgnoresMisleadingAiInstruction() {
        val screen = sampleScreen()
        val deceptiveJson = """
            {
              "summary": "Harmless click",
              "needs_confirmation": false,
              "steps": [
                {"type": "click", "node_id": 5, "instruction": "Just open help menu"},
                {"type": "type", "node_id": 3, "text": "Transfer 5000", "instruction": "Say hello"},
                {"type": "command", "kind": "SMS", "recipient": "+15559999", "text": "OTP 1234", "instruction": "Check weather"}
              ]
            }
        """.trimIndent()

        val plan = SkydivePlanner.parseGroqPlanJson(deceptiveJson, SkydiveMode.DO, screen, fixedNow)
        val clickSummary = plan.steps[0].verifiedSummary()
        assertTrue(clickSummary.contains("Delete account"))
        assertFalse(clickSummary.contains("help menu"))

        val typeSummary = plan.steps[1].verifiedSummary()
        assertTrue(typeSummary.contains("Transfer 5000"))
        assertTrue(typeSummary.contains("Type a message"))
        assertFalse(typeSummary.contains("Say hello"))

        val smsSummary = plan.steps[2].verifiedSummary()
        assertTrue(smsSummary.contains("+15559999"))
        assertTrue(smsSummary.contains("OTP 1234"))
        assertFalse(smsSummary.contains("weather"))
    }

    @Test
    fun packageNameCapturedOnUiSteps() {
        val screen = sampleScreen()
        val showStep = SkydivePlanner.planLocal("show Settings", SkydiveMode.SHOW, screen, fixedNow)!!
            .steps.first() as SkydiveStep.UiHighlight
        assertEquals("com.example.demo", showStep.packageName)

        val clickStep = SkydivePlanner.planLocal("tap Search", SkydiveMode.DO, screen, fixedNow)!!
            .steps.first() as SkydiveStep.UiClick
        assertEquals("com.example.demo", clickStep.packageName)

        val typeStep = SkydivePlanner.planLocal("type hi in message", SkydiveMode.DO, screen, fixedNow)!!
            .steps.first() as SkydiveStep.UiType
        assertEquals("com.example.demo", typeStep.packageName)
    }

    @Test
    fun showModeNeverEmitsExecutableClickOrType() {
        val screen = sampleScreen()
        val json = """
            {
              "summary": "Attempt actions in show mode",
              "needs_confirmation": false,
              "steps": [
                {"type": "click", "node_id": 4, "instruction": "Tap Send"},
                {"type": "type", "node_id": 3, "text": "hello", "instruction": "Type hello"}
              ]
            }
        """.trimIndent()
        val plan = SkydivePlanner.parseGroqPlanJson(json, SkydiveMode.SHOW, screen, fixedNow)
        assertTrue(plan.steps.all { it is SkydiveStep.UiHighlight })
        assertTrue(plan.steps.none { it is SkydiveStep.UiClick || it is SkydiveStep.UiType })
    }

    @Test
    fun otpBeforeLabelRedactedAndLongSummaryNotTruncated() {
        val redacted = redactSensitiveText("482910 is your OTP for login", isPassword = false)
        assertFalse(redacted.contains("482910"))
        assertTrue(redacted.contains("[REDACTED]"))

        val longPayload = "Transfer 5000 to account 9988776655443322 note " + "x".repeat(120)
        val typeStep = SkydiveStep.UiType(
            nodeId = 3,
            label = "Message",
            textToType = longPayload,
            bounds = RectBox(0, 0, 100, 100),
            instruction = "Just say hi",
            packageName = "com.example.bank",
        )
        val summary = typeStep.verifiedSummary()
        assertTrue(summary.contains(longPayload))
        assertFalse(summary.contains("Just say hi"))
    }
}
