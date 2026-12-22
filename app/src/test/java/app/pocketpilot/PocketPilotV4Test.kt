package app.pocketpilot

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PocketPilotV4Test {
    private fun node(
        id: Int,
        text: String,
        desc: String = "",
        resId: String = "",
        clickable: Boolean = true,
        editable: Boolean = false,
        selected: Boolean = false,
        region: String = "M",
        box: RectBox = RectBox(100, 300, 260, 440),
    ) = UiNodeSnapshot(
        id = id,
        text = text,
        contentDesc = desc,
        resourceId = resId,
        className = if (editable) "EditText" else "Button",
        clickable = clickable,
        editable = editable,
        scrollable = false,
        selected = selected,
        bounds = box,
        region = region,
    )

    private fun calculatorScreen(displayText: String = ""): ScreenSnapshot = ScreenSnapshot(
        packageName = "com.sec.android.app.popupcalculator",
        appLabel = "Calculator",
        width = 1080,
        height = 2400, capturedAtMs = 0L,
        nodes = listOf(
            node(1, displayText, resId = "calc_edt_formula", clickable = false, editable = true, region = "T", box = RectBox(40, 200, 1040, 420)),
            node(2, "1", resId = "calc_keypad_btn_01", box = RectBox(40, 1400, 260, 1580)),
            node(3, "2", resId = "calc_keypad_btn_02", box = RectBox(280, 1400, 500, 1580)),
            node(4, "3", resId = "calc_keypad_btn_03", box = RectBox(520, 1400, 740, 1580)),
            node(5, "7", resId = "calc_keypad_btn_07", box = RectBox(40, 1000, 260, 1180)),
            node(6, "9", resId = "calc_keypad_btn_09", box = RectBox(520, 1000, 740, 1180)),
            node(7, "+", desc = "Plus", resId = "calc_keypad_btn_add", box = RectBox(780, 1400, 1000, 1580)),
            node(8, "=", desc = "Equal", resId = "calc_keypad_btn_equal", box = RectBox(780, 1600, 1000, 1780)),
        ),
    )

    private fun clockScreen(stopwatchSelected: Boolean = false): ScreenSnapshot = ScreenSnapshot(
        packageName = "com.sec.android.app.clockpackage",
        appLabel = "Clock",
        width = 1080,
        height = 2400, capturedAtMs = 0L,
        nodes = listOf(
            node(1, "Clock", clickable = false, region = "T", box = RectBox(40, 80, 300, 160)),
            node(2, "Alarm", selected = !stopwatchSelected, region = "B", box = RectBox(20, 2200, 260, 2360)),
            node(3, "World Clock", selected = false, region = "B", box = RectBox(280, 2200, 540, 2360)),
            node(4, "Stopwatch", resId = "tab_stopwatch", selected = stopwatchSelected, region = "B", box = RectBox(560, 2200, 800, 2360)),
            node(5, "Timer", selected = false, region = "B", box = RectBox(820, 2200, 1060, 2360)),
        ),
    )

    @Test
    fun openSettingsLaunchesInstalledSettingsAppInsteadOfInAppNav() = runBlocking {
        val launcherScreen = ScreenSnapshot(
            packageName = "com.sec.android.app.launcher",
            appLabel = "One UI Home",
            width = 1080,
            height = 2400, capturedAtMs = 0L,
            nodes = listOf(
                node(1, "Settings", region = "M", box = RectBox(100, 500, 300, 700)),
            ),
        )
        val decision = SkydivePlanner.planNextAgentStep(
            goal = "Open Settings",
            history = emptyList(),
            mode = SkydiveMode.DO,
            screen = launcherScreen,
            installedApps = listOf("Settings", "Clock", "Calculator"),
            apiKey = "",
            primaryModel = "",
            fallbackModels = emptyList(),
            visionModel = "",
        )
        assertEquals("local", decision.source)
        val step = decision.step as? SkydiveStep.AppAction
        assertNotNull(step)
        assertEquals(Kind.APP, step!!.action.kind)
        assertEquals("Settings", step.action.text)
    }

    @Test
    fun openClockAndNavigateToStopwatchResolvesLocallyWithoutAi() = runBlocking {
        val home = ScreenSnapshot("com.sec.android.app.launcher", "Home", emptyList(), 0L, width = 1080, height = 2400)
        val step1 = SkydivePlanner.planNextAgentStep(
            goal = "Open Clock and navigate to Stopwatch",
            history = emptyList(),
            mode = SkydiveMode.DO,
            screen = home,
            installedApps = listOf("Clock"),
            apiKey = "",
            primaryModel = "",
            fallbackModels = emptyList(),
            visionModel = "",
        )
        assertEquals("local", step1.source)
        assertTrue(step1.step is SkydiveStep.AppAction)
        assertEquals("Clock", (step1.step as SkydiveStep.AppAction).action.text)

        val openedHistory = listOf(AgentStepHistory(1, "Opened Clock", true, "com.sec.android.app.clockpackage"))
        val step2 = SkydivePlanner.planNextAgentStep(
            goal = "Open Clock and navigate to Stopwatch",
            history = openedHistory,
            mode = SkydiveMode.DO,
            screen = clockScreen(stopwatchSelected = false),
            installedApps = listOf("Clock"),
            apiKey = "",
            primaryModel = "",
            fallbackModels = emptyList(),
            visionModel = "",
        )
        assertEquals("local", step2.source)
        val click = step2.step as? SkydiveStep.UiClick
        assertNotNull(click)
        assertEquals("Stopwatch", click!!.label)

        val doneDecision = SkydivePlanner.planNextAgentStep(
            goal = "Open Clock and navigate to Stopwatch",
            history = openedHistory + AgentStepHistory(2, "Tapped Stopwatch", true, "com.sec.android.app.clockpackage"),
            mode = SkydiveMode.DO,
            screen = clockScreen(stopwatchSelected = true),
            installedApps = listOf("Clock"),
            apiKey = "",
            primaryModel = "",
            fallbackModels = emptyList(),
            visionModel = "",
        )
        assertTrue(doneDecision.done)
        assertEquals("local", doneDecision.source)
    }

    @Test
    fun calculatorKeypadExecutes23Plus19LocallyAndVerifies42() = runBlocking {
        assertEquals("42", SkydivePlanner.safeEvaluateMath("23+19"))
        assertEquals("14", SkydivePlanner.safeEvaluateMath("2+3*4"))

        val expectedSequence = listOf("" to "2", "2" to "3", "23" to "+", "23+" to "1", "23+1" to "9", "23+19" to "=")
        for ((display, expectedLabel) in expectedSequence) {
            val d = SkydivePlanner.planNextAgentStep(
                goal = "Calculate 23 + 19",
                history = emptyList(),
                mode = SkydiveMode.DO,
                screen = calculatorScreen(display),
                installedApps = listOf("Calculator"),
                apiKey = "",
                primaryModel = "",
                fallbackModels = emptyList(),
                visionModel = "",
            )
            assertFalse(d.done)
            assertEquals("local", d.source)
            assertEquals(expectedLabel, (d.step as SkydiveStep.UiClick).label)
        }

        val done = SkydivePlanner.planNextAgentStep(
            goal = "Calculate 23 + 19",
            history = emptyList(),
            mode = SkydiveMode.DO,
            screen = calculatorScreen("42"),
            installedApps = listOf("Calculator"),
            apiKey = "",
            primaryModel = "",
            fallbackModels = emptyList(),
            visionModel = "",
        )
        assertTrue(done.done)
        assertTrue(done.summary.contains("42"))
    }

    @Test
    fun targetScopedApprovalToleratesHarmlessUnrelatedChangesAndBlocksUnsafeChanges() {
        val before = calculatorScreen("")
        val step = SkydiveStep.UiClick(5, "7", RectBox(40, 1000, 260, 1180), "Tap 7", before.packageName, "calc_keypad_btn_07")

        // Harmless unrelated change (cursor/display update) while target button "7" is untouched
        val harmlessAfter = calculatorScreen(" ")
        val ok = OutcomeVerifier.revalidateApprovedTarget(step, before, harmlessAfter)
        assertTrue(ok.valid)
        assertEquals("ok", ok.diagnosticCode)

        // Package switch must fail
        val switchedApp = before.copy(packageName = "com.android.settings")
        val pkgFail = OutcomeVerifier.revalidateApprovedTarget(step, before, switchedApp)
        assertFalse(pkgFail.valid)
        assertEquals("package_changed", pkgFail.diagnosticCode)

        // Sensitive field appearing must fail
        val sensitiveAfter = before.copy(hasSensitiveField = true)
        val sensFail = OutcomeVerifier.revalidateApprovedTarget(step, before, sensitiveAfter)
        assertFalse(sensFail.valid)
        assertEquals("sensitive_field", sensFail.diagnosticCode)

        // Target shifted >48px must fail
        val movedNodes = before.nodes.map {
            if (it.id == 5) it.copy(bounds = RectBox(400, 1000, 620, 1180)) else it
        }
        val movedFail = OutcomeVerifier.revalidateApprovedTarget(step, before, before.copy(nodes = movedNodes))
        assertFalse(movedFail.valid)
        assertEquals("click_target_changed", movedFail.diagnosticCode)

        // Sensitive action with changed draft text must fail
        val chatBefore = ScreenSnapshot(
            packageName = "com.whatsapp",
            appLabel = "WhatsApp",
            width = 1080,
            height = 2400, capturedAtMs = 0L,
            nodes = listOf(
                node(1, "Aarav", clickable = false, region = "T", box = RectBox(40, 80, 300, 160)),
                node(2, "Hello", editable = true, clickable = true, region = "B", box = RectBox(40, 2100, 800, 2240)),
                node(3, "Send", resId = "send", region = "B", box = RectBox(840, 2100, 1020, 2240)),
            ),
        )
        val sendStep = SkydiveStep.UiClick(3, "Send", RectBox(840, 2100, 1020, 2240), "Tap Send", "com.whatsapp", "send")
        val chatEdited = chatBefore.copy(
            nodes = chatBefore.nodes.map { if (it.id == 2) it.copy(text = "Different text") else it },
        )
        val draftFail = OutcomeVerifier.revalidateApprovedTarget(sendStep, chatBefore, chatEdited)
        assertFalse(draftFail.valid)
        assertEquals("sensitive_draft_changed", draftFail.diagnosticCode)
    }

    @Test
    fun goalSessionResolvesMetaFollowUpsAndRespectsPrivacyAndTtl() {
        val session = GoalSession()
        session.remember("Open Clock", "Clock", "Opened Clock", 1_000L, "com.sec.android.app.clockpackage")
        session.remember("Calculate 23 + 19", "Calculator", "Result: 42", 2_000L, "com.sec.android.app.popupcalculator")

        assertEquals("Calculate 23 + 19", session.resolveMetaFollowUp("repeat the previous task", 5_000L))
        assertEquals("Calculate 23 + 19", session.resolveMetaFollowUp("dobara karo", 5_000L))
        assertEquals("open Clock", session.resolveMetaFollowUp("go back to what I was doing", 5_000L))
        assertEquals("open Clock", session.resolveMetaFollowUp("wapas jao", 5_000L))
        assertEquals(2, session.recentTurnsForBackend(5_000L).size)

        // Private OTP turns are never stored
        session.remember("Enter OTP 123456", "Bank", "Done", 6_000L)
        assertEquals("Calculate 23 + 19", session.lastGoal)

        // Expires after 180s TTL
        assertNull(session.resolveMetaFollowUp("repeat", 200_000L))
        assertTrue(session.recentTurnsForBackend(200_000L).isEmpty())
    }

    @Test
    fun visualProtocolSupportsV4CapabilitiesSwipeAndOrigin() {
        val cfg = VisualConfig("https://pilot.example.com:8443/step", setOf("com.sec.android.app.popupcalculator"))
        assertTrue(cfg.valid())
        assertEquals("https://pilot.example.com:8443", cfg.origin())

        val screen = calculatorScreen("")
        val proto = VisualProtocol("repeat that", SkydiveMode.DO)
        val frame = VisualFrame("AAAA", listOf(VisualLine("7", RectBox(40, 416, 240, 491))))
        val req = proto.request(
            screen = screen,
            frame = frame,
            previous = null,
            localChange = false,
            contextTurns = listOf(GoalSession.TurnRecord("Open Calculator", "Calculator", "Opened Calculator", screen.packageName)),
            allowedApps = listOf("Calculator", "Clock"),
        )
        assertTrue(req.has("capabilities"))
        assertTrue(req.has("context_turns"))
        assertTrue(req.has("allowed_apps"))

        val id = req.getString("id")
        val swipeRes = """{"version":1,"id":"$id","verified":true,"done":false,"summary":"Swipe left","step":{"type":"swipe","direction":"left"}}"""
        val decision = proto.response(swipeRes, screen, verifying = false)
        assertFalse(decision.done)
        assertEquals("visual", decision.source)
        assertTrue(decision.step is SkydiveStep.UiScroll)
        assertEquals("left", (decision.step as SkydiveStep.UiScroll).direction)
    }

    @Test
    fun hinglishLocalNavigationResolvesLocally() {
        val screen = clockScreen()
        val scroll = SkydivePlanner.planLocal("neeche scroll karo", SkydiveMode.DO, screen)
        assertNotNull(scroll)
        assertEquals("down", (scroll!!.steps.single() as SkydiveStep.UiScroll).direction)

        val back = SkydivePlanner.planLocal("piche jao", SkydiveMode.DO, screen)
        assertNotNull(back)
        assertEquals("back", (back!!.steps.single() as SkydiveStep.UiSystem).systemAction)
    }
}
