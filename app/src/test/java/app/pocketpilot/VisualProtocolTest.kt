package app.pocketpilot

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class VisualProtocolTest {
    private val config = VisualConfig("https://visual.example.test/step",setOf("demo.calc"))
    private val button = UiNodeSnapshot(7,"Seven","","Button",true,false,false,RectBox(0,200,100,300))
    private val screen = ScreenSnapshot("demo.calc","Calc",listOf(button),1,width=500,height=1000)
    private val line = VisualLine("Seven",RectBox(30,210,170,290))
    private val frame = VisualFrame("jpegFixture",listOf(line))
    private val protocol = VisualProtocol("tap Seven",SkydiveMode.DO)
    private fun plan() = protocol.request(screen,frame,null,false)
    private fun reply(req: JSONObject, step: String) = JSONObject().put("version",1)
        .put("id",req.getString("id")).put("done",false).put("step",JSONObject(step)).toString()
    private val click = """{"type":"click","node_id":7}"""

    @Test fun noFrameTokenWithoutPairing() {
        for (empty in listOf(null, "", " ")) {
            assertThrows(IllegalArgumentException::class.java) { requireVisualToken(empty) }
        }
        assertEquals("fixture", requireVisualToken("fixture"))
    }

    @Test fun blockedResultDoesNotFinishAsSuccess() {
        val request = plan()
        val response = JSONObject().put("id",request.getString("id")).put("version",1)
            .put("done",true).put("succeeded",false).put("summary","Blocked")
        assertEquals("visual-stop",protocol.response(response.toString(),screen,false).source)
    }

    @Test fun contextualTurnsStayInTheirSourceApp() {
        val memory = GoalSession()
        memory.remember("seven","Calculator","Entered",1,screen.packageName)
        memory.remember("unrelated","Notes","draft",2,"other.app")
        val request = protocol.request(screen,frame,null,false,memory.recentTurnsForBackend(4))
        val turns = request.getJSONArray("context_turns")
        assertEquals(1,turns.length())
        assertEquals("seven",turns.getJSONObject(0).getString("goal"))
    }

    @Test fun scopedHttps() {
        assertTrue(config.allows(screen))
        for (bad in listOf("http://example.org","https://user@example.org","https://example.org/?token=x","file:///tmp")) {
            assertFalse(config.copy(endpoint=bad).valid())
        }
        assertFalse(config.allows(screen.copy(packageName="demo.calc.other")))
        assertFalse(config.allows(screen.copy(hasSensitiveField=true)))
        assertFalse(config.allows(screen.copy(nodes=listOf(button.copy(text="OTP 123456")))))
    }

    @Test fun noPrivatePayload() {
        assertThrows(IllegalArgumentException::class.java) {
            protocol.request(screen,frame.copy(lines=listOf(line.copy(text="Password"))),null,false)
        }
        assertThrows(IllegalArgumentException::class.java) {
            VisualProtocol("my pin 1234",SkydiveMode.DO).request(screen,frame,null,false)
        }
    }

    @Test fun planThenVerifyWithUpdatedFrame() {
        val req = plan()
        assertEquals("plan",req.getString("phase"))
        assertEquals(200,req.getJSONArray("controls").getJSONObject(0).getJSONArray("box").getInt(2))
        assertEquals("Seven",req.getJSONArray("ocr").getJSONObject(0).getString("text"))
        val decision = protocol.response(reply(req,click),screen,false)
        assertTrue(decision.needsConfirmation)
        assertEquals(7,(decision.step as SkydiveStep.UiClick).nodeId)
        val after = screen.copy(nodes=listOf(button.copy(selected=true)))
        val verify = protocol.request(after,frame.copy(jpeg="fresh"),"Tap Seven",true)
        assertEquals("verify",verify.getString("phase"))
        assertEquals("fresh",verify.getString("jpeg"))
        assertEquals(req.getString("session"),verify.getString("session"))
        assertNotEquals(req.getString("id"),verify.getString("id"))
        val done = JSONObject().put("version",1).put("id",verify.getString("id")).put("verified",true)
            .put("done",true).put("summary","Entered seven")
        assertTrue(protocol.response(done.toString(),after,true).done)
    }

    @Test fun combinedVerifyAndNextStep() {
        val req = protocol.request(screen,frame,"Scroll",true)
        val raw = JSONObject(reply(req,click)).put("verified",true).toString()
        assertTrue(protocol.response(raw,screen,true).needsConfirmation)
    }

    @Test fun failedVerificationCannotAct() {
        val req = protocol.request(screen,frame,"Scroll",true)
        val raw = JSONObject(reply(req,click)).put("verified",false).toString()
        assertThrows(IllegalArgumentException::class.java) { protocol.response(raw,screen,true) }
    }

    @Test fun wrongIdAndReplayBlocked() {
        val req = plan()
        val valid = reply(req,click)
        assertThrows(IllegalArgumentException::class.java) {
            protocol.response(JSONObject(valid).put("id","old").toString(),screen,false)
        }
        assertThrows(IllegalArgumentException::class.java) { protocol.response(valid,screen,false) }
    }

    @Test fun unsupportedActionsFailClosed() {
        for (raw in listOf("""{"type":"command","command":"call 123"}""","""{"type":"system","action":"home"}""",
            """{"type":"type","node_id":7,"text":"a"}""","""{"type":"click","node_id":88}""",
            """{"type":"point","x":950,"y":500}""")) {
            val req = plan()
            assertTrue(runCatching { protocol.response(reply(req,raw),screen,false) }.isFailure)
        }
    }

    @Test fun localOcrOnlyUnique() {
        assertEquals("ocr",protocol.localOcr(screen,listOf(line))?.source)
        assertNull(protocol.localOcr(screen,listOf(line,line)))
        assertNull(protocol.localOcr(screen.copy(nodes=listOf(button,button.copy(id=8))),listOf(line)))
    }

    @Test fun showModeNeverProducesClick() {
        val show = VisualProtocol("find seven",SkydiveMode.SHOW)
        val req = show.request(screen,frame,null,false)
        val step = show.response(reply(req,"""{"type":"point","x":100,"y":250}"""),screen,false).step
        assertTrue(step is SkydiveStep.UiHighlight)
    }

    @Test fun visualEvidenceCannotOverrideSensitiveOrWrongField() {
        val tap = SkydiveStep.UiClick(7,"Seven",button.bounds,"Tap")
        val unchanged = OutcomeVerifier.VerificationResult(false,"Screen unchanged")
        assertTrue(acceptsVisualChange(tap,unchanged,true))
        assertFalse(acceptsVisualChange(tap,unchanged,false))
        assertFalse(acceptsVisualChange(tap.copy(label="Send"),unchanged,true))
        assertFalse(acceptsVisualChange(tap,unchanged.copy(reason="State not verified"),true))
        assertFalse(acceptsVisualChange(SkydiveStep.UiType(7,"Draft","hello",button.bounds,"Type"),unchanged,true))
    }

    @Test fun staleScreenBlocked() {
        assertTrue(screen.sameView(screen.copy(capturedAtMs=999)))
        assertFalse(screen.sameView(screen.copy(nodes=listOf(button.copy(text="Delete")))))
        assertFalse(screen.sameView(screen.copy(hasSensitiveField=true)))
    }
}
