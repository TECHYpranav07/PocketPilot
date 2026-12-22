package app.pocketpilot

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PhoneUiIntelligenceTest {
    private fun node(id: Int, label: String, region: String = "M", resourceId: String = "") =
        UiNodeSnapshot(id, label, "", "Button", true, false, false, RectBox(10, 20, 90, 80),
            resourceId = resourceId, region = region)

    private val reels = node(121, "", "B", "clips_tab")
    private val instagram = ScreenSnapshot("com.instagram.android", "Instagram", listOf(reels), 0L)
    private val goal = "go to Instagram and open reels section"
    private val whatsapp = ScreenSnapshot("com.whatsapp", "WhatsApp", listOf(node(1, "Aditya")), 0L)
    private val entry = node(2, "Message", "B", "entry").copy(editable = true, className = "EditText")
    private val conversation = whatsapp.copy(nodes = listOf(entry, node(3, "Send", "B"), node(4,"Aditya","T")))

    private suspend fun next(
        request: String,
        screen: ScreenSnapshot?,
        history: List<AgentStepHistory> = emptyList(),
        mode: SkydiveMode = SkydiveMode.DO,
    ) = SkydivePlanner.planNextAgentStep(request, history, mode, screen, emptyList(), "", "", emptyList(), "")

    private fun AgentDecision.success(number: Int, pkg: String = "com.whatsapp") =
        AgentStepHistory(number, requireNotNull(step).verifiedSummary(), true, pkg)

    @Test fun standaloneReelSectionUsesVisibleTab() = runBlocking {
        val main = instagram.copy(nodes = listOf(node(4, "", "B").copy(contentDesc = "Reels, 4 of 5")))
        val tap = next("open reel section", main)
        assertEquals("local", tap.source)
        assertEquals(4, (tap.step as SkydiveStep.UiClick).nodeId)
        assertFalse(tap.continueAfterLocal)
        assertTrue(next("switch to reels", main, mode = SkydiveMode.SHOW).step is SkydiveStep.UiHighlight)
    }

    @Test fun backsOutOfMessagesToFindReels() = runBlocking {
        val inbox = instagram.copy(nodes = listOf(node(1, "Messages")))
        for (request in listOf("go back to reel section", goal)) {
            val back = next(request, inbox)
            assertEquals("back", (back.step as SkydiveStep.UiSystem).systemAction)
            assertTrue(back.continueAfterLocal)
            assertFalse(back.needsConfirmation)
            val history = listOf(back.success(1, inbox.packageName))
            val tap = next(request, instagram, history)
            assertEquals("local", tap.source)
            assertEquals(reels.id, (tap.step as SkydiveStep.UiClick).nodeId)
            assertFalse(next(request, inbox, history + back.success(2, inbox.packageName)).step is SkydiveStep.UiSystem)
        }
    }

    @Test fun opensWhatsappContactAndDraftsLocally() = runBlocking {
        val request = "open WhatsApp and open Aditya chat, say hi"
        val launch = next(request, null)
        val action = (launch.step as SkydiveStep.AppAction).action
        assertEquals(Kind.APP, action.kind)
        assertEquals("WhatsApp", action.text)
        assertTrue(launch.continueAfterLocal)
        val history = listOf(launch.success(1, "launcher"))
        val open = next(request, whatsapp, history)
        assertEquals("Aditya", (open.step as SkydiveStep.UiClick).label)
        assertTrue(open.continueAfterLocal)
        val draft = next(request, conversation, history + open.success(2))
        assertEquals("hi", (draft.step as SkydiveStep.UiType).textToType)
        assertFalse(draft.needsConfirmation)
        assertFalse(draft.continueAfterLocal)
        assertTrue(listOf(launch, open, draft).all { it.source == "local" })
    }

    @Test fun sendRequiresConfirmationAfterDraft() = runBlocking {
        val request = "open WhatsApp and open Aditya chat and send hello"
        val draft = next(request, conversation)
        assertEquals("hello", (draft.step as SkydiveStep.UiType).textToType)
        assertTrue(draft.continueAfterLocal)
        assertFalse(draft.needsConfirmation)
        val history = listOf(draft.success(1))
        val filled = conversation.copy(nodes = conversation.nodes.map { if (it.editable) it.copy(text="hello") else it })
        assertFalse(next(request, conversation, history).step is SkydiveStep.UiClick)
        val send = next(request, filled, history)
        assertEquals("Send", (send.step as SkydiveStep.UiClick).label)
        assertTrue(send.needsConfirmation)
        assertFalse(send.continueAfterLocal)
        assertTrue(next(request, filled, history, SkydiveMode.SHOW).step is SkydiveStep.UiHighlight)
    }

    @Test fun contactSearchDoesNotCountAsDraft() = runBlocking {
        val request = "open Aditya chat and send hello"
        val search = whatsapp.copy(nodes = listOf(entry.copy(text = "Search messages", resourceId = "search")))
        val query = next(request, search)
        assertEquals("Aditya", (query.step as SkydiveStep.UiType).textToType)
        val history = listOf(query.success(1))
        val open = next(request, whatsapp, history)
        val draft = next(request, conversation, history + open.success(2))
        assertEquals("hello", (draft.step as SkydiveStep.UiType).textToType)
        assertTrue(next("message Aditya hi", conversation, mode = SkydiveMode.SHOW).step is SkydiveStep.UiHighlight)
    }

    @Test fun parsesShortChatCommandsAndLeavesAppLaunchesAlone() {
        for (app in listOf("Camera", "Spotify")) {
            assertNull(AppPlaybooks.parseStandaloneNav("open $app"))
            assertNull(AppPlaybooks.parseLocalChatIntent("open $app"))
        }
        assertEquals(AppPlaybooks.LocalChatIntent("WhatsApp", "Aditya", "hi", false),
            AppPlaybooks.parseLocalChatIntent("open WhatsApp, message Aditya hi"))
        assertEquals(AppPlaybooks.LocalChatIntent(null, "Aditya", null, false),
            AppPlaybooks.parseLocalChatIntent("open Aditya chat"))
    }

    @Test fun reservesNavigationAndRenumbersAfterLongFeed() {
        val feed = (1..120).map { node(it, "Post $it").copy(selected = true, editable = true) }
        val ranked = UiTreeRanker.rankAndPrune(feed + node(121, "Reels", "B") + node(122, "Search", "T"))
        assertEquals((1..30).toList(), ranked.map { it.id })
        assertEquals(listOf("Reels", "Search"), ranked.takeLast(2).map { it.text })
    }

    @Test fun capsDuplicatesAndUsesGoalHint() {
        val raw = List(10) { node(it, "Like") } + node(11, "Share") + node(12, "Save")
        assertEquals(2, UiTreeRanker.rankAndPrune(raw).count { it.text == "Like" })
        assertEquals("Save", UiTreeRanker.rankAndPrune(raw, 1, "tap save").single().text)
    }

    @Test fun parsesSectionsButLeavesChatWorkflowsAlone() {
        for (request in listOf(goal, "open Instagram reels", "open Instagram and go to reels tab please")) {
            assertEquals("Instagram" to "reels", AppPlaybooks.parseCompoundAppNav(request))
        }
        assertEquals("YouTube" to "shorts", AppPlaybooks.parseCompoundAppNav("open YouTube shorts"))
        assertEquals("WhatsApp" to "updates", AppPlaybooks.parseCompoundAppNav("go to WhatsApp updates"))
        assertEquals("Instagram" to "search", AppPlaybooks.parseCompoundAppNav("open Instagram and tap search"))
        assertNull(AppPlaybooks.parseCompoundAppNav("open WhatsApp and go to Aditya chat and type hello"))
        assertNull(AppPlaybooks.parseCompoundAppNav("open Instagram and scroll down"))
    }

    @Test fun opensAppThenClicksUnlabelledTabLocally() = runBlocking {
        suspend fun decide(history: List<AgentStepHistory>, screen: ScreenSnapshot?) =
            SkydivePlanner.planNextAgentStep(goal, history, SkydiveMode.DO, screen, emptyList(),
                "", "", emptyList(), "")

        val open = decide(emptyList(), null)
        val launch = open.step as SkydiveStep.AppAction
        assertEquals(Kind.APP, launch.action.kind)
        assertEquals("Instagram", launch.action.text)
        assertEquals("local", open.source)
        assertTrue(open.continueAfterLocal)
        val history = listOf(AgentStepHistory(1, launch.verifiedSummary(), true, "launcher"))
        val tap = decide(history, instagram)
        assertEquals("local", tap.source)
        assertFalse(tap.continueAfterLocal)
        assertEquals("clips_tab", (tap.step as SkydiveStep.UiClick).resourceId)
        val done = decide(history, instagram.copy(nodes = listOf(reels.copy(selected = true))))
        assertTrue(done.done)
        assertNull(done.step)
    }

    @Test fun rejectsTiedNavigationTargets() {
        val ambiguous = instagram.copy(nodes = listOf(reels, reels.copy(id = 122)))
        assertNull(AppPlaybooks.resolveLocalNavigationTarget("reels", ambiguous))
    }

    @Test fun resourceOnlySendRequiresConfirmation() {
        val screen = ScreenSnapshot("com.whatsapp", "WhatsApp", listOf(node(1, "", "B", "send_button")), 0L)
        val decision = SkydivePlanner.parseAgentDecisionJson(
            """{"done":false,"step":{"type":"click","node_id":1}}""", SkydiveMode.DO, screen,
        )
        assertEquals("send_button", (decision.step as SkydiveStep.UiClick).resourceId)
        assertTrue(decision.needsConfirmation)
    }

    @Test fun limitsAgentContextToRecentHistoryAndRelevantApps() {
        val history = (1..4).map { AgentStepHistory(it, "Attempt $it", true, "launcher") }
        val prompt = SkydivePlanner.buildAgentSystemPrompt(
            goal, history, listOf("Instagram", "Camera"), "now", instagram.packageName,
        )
        assertTrue(prompt.contains("clips_tab"))
        assertTrue(prompt.contains("Apps: Instagram"))
        assertFalse(prompt.contains("Camera"))
        assertFalse(prompt.contains(goal))
        assertFalse(prompt.contains("Attempt 1"))
        assertTrue(prompt.contains("Attempt 2"))
    }

    @Test fun promptGroupsRegionsWithoutCoordinates() {
        val prompt = instagram.copy(nodes = listOf(node(1, "Search", "T"),
            node(2, "Feed").copy(clickable = false, scrollable = true), reels.copy(selected = true))).toCompactPrompt()
        assertTrue(prompt.contains("App: Instagram (com.instagram.android)"))
        assertTrue(prompt.contains("Visible controls (3 of 3):"))
        assertTrue(prompt.contains("T: [#1]c \"Search\""))
        assertTrue(prompt.contains("M: [#2]s \"Feed\""))
        assertTrue(prompt.contains("B: [#121]c* #clips_tab"))
        assertFalse(prompt.contains("@"))
    }
}
