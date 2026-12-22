package app.pocketpilot

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class GoalSessionTest {
    private val b = RectBox(20, 20, 120, 120)
    private val n = UiNodeSnapshot(1,"Like","","Button",true,false,false,b,"heart")
    private val screen = ScreenSnapshot("org.unknown","Unknown",listOf(n),0,width=1000,height=2000)
    private val click = SkydiveStep.UiClick(1,"Like",b,"Tap","org.unknown","heart")
    private fun state(vararg nodes: UiNodeSnapshot) = screen.copy(nodes=nodes.toList())

    @Test fun uniqueToggleIsGuardedAndAlreadyLikedIsIdempotent() {
        val goal = "like this video"
        val first = Grounding.togglePlan(goal,screen,SkydiveMode.DO)!!
        assertTrue(first.needsConfirmation)
        assertTrue(first.step is SkydiveStep.UiClick)
        assertTrue(Grounding.togglePlan(goal,state(n.copy(text="Unlike")),SkydiveMode.DO)!!.done)
        assertTrue(Grounding.togglePlan(goal,screen,SkydiveMode.SHOW)!!.step is SkydiveStep.UiHighlight)
        assertNull(Grounding.togglePlan(goal,state(n,n.copy(id=2)),SkydiveMode.DO))
    }

    @Test fun toggleNeedsActualEvidence() {
        val noise = n.copy(id=2,text="Next",resourceId="other")
        assertFalse(OutcomeVerifier.verify(click,screen,state(n,noise)).changed)
        assertFalse(OutcomeVerifier.verify(click,screen,state(noise)).changed)
        assertTrue(OutcomeVerifier.verify(click,screen,state(n.copy(text="Unlike"))).changed)
        assertTrue(OutcomeVerifier.verify(click,screen,state(n.copy(selected=true))).changed)
    }

    @Test fun visualCoordinatesCannotTapAmbiguousOrProtectedAreas() {
        assertEquals(n,Grounding.visualTarget(screen,60,30))
        assertNull(Grounding.visualTarget(screen,600,300))
        assertNull(Grounding.visualTarget(screen.copy(hasSensitiveField=true),60,30))
        assertNull(Grounding.visualTarget(state(n,n.copy(id=2)),60,30))
        assertNull(Grounding.visualTarget(screen,-1,30))
    }

    @Test fun visualClickRequiresApproval() {
        val raw = """{"step":{"type":"point","x":60,"y":30}}"""
        assertNull(SkydivePlanner.parseAgentDecisionJson(raw,SkydiveMode.DO,screen).step)
        val result = SkydivePlanner.parseAgentDecisionJson(raw,SkydiveMode.DO,state(n.copy(text="Tool")),hasImage=true)
        assertTrue(result.needsConfirmation)
        assertEquals(1,(result.step as SkydiveStep.UiClick).nodeId)
        assertNull(SkydivePlanner.parseAgentDecisionJson(raw,SkydiveMode.DO,state(),hasImage=true).step)
    }

    @Test fun wrongFieldOrPartialTextCannotVerify() {
        val field = n.copy(editable=true,resourceId="composer",text="hello")
        val step = SkydiveStep.UiType(1,"Message","hello",b,"Type","org.unknown","composer")
        assertTrue(OutcomeVerifier.verify(step,screen,state(field)).changed)
        for (wrong in listOf(field.copy(text="hello world"),field.copy(resourceId="search"),field.copy(editable=false))) {
            assertFalse(OutcomeVerifier.verify(step,screen,state(wrong)).changed)
        }
    }

    @Test fun packageChangeAloneCannotVerifyLaunch() {
        val launch = SkydiveStep.AppAction(Action(Kind.APP,"Notes"),"Open Notes")
        assertFalse(OutcomeVerifier.verify(launch,screen,screen.copy(packageName="com.browser")).changed)
    }

    @Test fun shortContextOnlyForRelatedGoals() {
        val m = GoalSession()
        m.remember("Open Rahul","Chat","Opened",100)
        m.remember("OTP 123456","SMS","Inbox",110)
        assertEquals("",m.context("open Maps",120))
        assertTrue(m.context("reply to him",130).contains("Rahul"))
        assertFalse(m.context("reply to him",130).contains("123456"))
        assertEquals("",m.context("reply to him",190000))
    }

    @Test fun learnedNavigationNeedsSameAppLabelAndResource() {
        val m = GoalSession()
        val item = n.copy(text="Discover",resourceId="tab")
        m.learn(state(item),click.copy(label="Discover",resourceId="tab"),state(item.copy(selected=true)))
        assertTrue(m.hint(state(item),"go to Discover").contains("#1"))
        assertEquals("",m.hint(state(item.copy(resourceId="different")),"Discover"))
        assertEquals("",m.hint(state(item).copy(packageName="other"),"Discover"))
        m.clear()
        assertEquals("",m.hint(state(item),"Discover"))
    }

    @Test fun failedLocalStepCannotRepeatThroughShortcut() = runBlocking {
        val failed = listOf(AgentStepHistory(1,"Tap Like",false,"org.unknown"))
        val result = SkydivePlanner.planNextAgentStep("like this video",failed,SkydiveMode.DO,screen,
            emptyList(),"","",emptyList(),"")
        assertEquals("local-hint",result.source)
    }

    @Test fun horizontalSwipeAndInvalidDirection() {
        fun parse(dir: String) = SkydivePlanner.parseAgentDecisionJson(
            """{"step":{"type":"scroll","direction":"$dir"}}""",SkydiveMode.DO,screen)
        assertEquals("left",(parse("left").step as SkydiveStep.UiScroll).direction)
        assertFalse(parse("unknown").step is SkydiveStep.UiScroll)
    }

    @Test fun unknownRecipientCannotUseLocalComposer() = runBlocking {
        val composer = n.copy(text="Message",resourceId="entry",editable=true,region="B")
        val result = SkydivePlanner.planNextAgentStep("message Rahul hello",emptyList(),SkydiveMode.DO,
            state(composer,n.copy(text="Other",region="T")),emptyList(),"","",emptyList(),"")
        assertFalse(result.step is SkydiveStep.UiType)
    }

    @Test fun sensitiveResourceIdOverridesInnocentLabel() {
        assertTrue(click.copy(label="Arrow",resourceId="send_message").isSensitive())
    }
}
