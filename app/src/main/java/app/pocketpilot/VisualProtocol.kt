package app.pocketpilot

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID

data class VisualConfig(val endpoint: String, val packages: Set<String>) {
    fun valid(): Boolean = runCatching {
        val url = URI(endpoint)
        url.scheme == "https" && !url.host.isNullOrBlank() && url.userInfo == null &&
            url.fragment == null && url.query == null && packages.isNotEmpty() &&
            packages.all { it.matches(Regex("""[A-Za-z][\w]*(?:\.[\w]+)+""")) }
    }.getOrDefault(false)

    fun origin(): String = runCatching {
        val url = URI(endpoint)
        val portPart = if (url.port > 0) ":${url.port}" else ""
        "${url.scheme}://${url.host}$portPart"
    }.getOrDefault("")

    fun allows(screen: ScreenSnapshot) = valid() && screen.packageName in packages &&
        screen.packageName !in setOf("app.pocketpilot","com.android.systemui","com.android.permissioncontroller",
            "com.google.android.permissioncontroller") && !screen.hasSensitiveField &&
        screen.nodes.none { privateText(it.matchText()) }
}

fun privateText(text: String): Boolean = "[REDACTED" in redactSensitiveText(text,false) ||
    Regex("""(?i)\b(otp|password|passcode|pin|cvv|verification code|security code|one.time code|api key|recovery phrase)\b""")
        .containsMatchIn(text)

data class VisualLine(val text: String, val box: RectBox)
data class VisualFrame(val jpeg: String, val lines: List<VisualLine>)

fun ScreenSnapshot.sameView(other: ScreenSnapshot?) = other != null && !other.hasSensitiveField &&
    packageName == other.packageName && width == other.width && height == other.height && nodes == other.nodes

fun ScreenSnapshot.sameStableView(other: ScreenSnapshot?) = other != null && !other.hasSensitiveField &&
    packageName == other.packageName && width == other.width && height == other.height &&
    screenFingerprint() == other.screenFingerprint()

fun acceptsVisualChange(step: SkydiveStep, local: OutcomeVerifier.VerificationResult, textChanged: Boolean): Boolean {
    if (local.changed) return true
    if (!textChanged || step.isSensitive() || local.reason != "Screen unchanged") return false
    return step is SkydiveStep.UiClick || step is SkydiveStep.UiScroll
}

class VisualProtocol(
    private val goal: String,
    private val mode: SkydiveMode,
    private val capabilities: List<String> = DEFAULT_CAPABILITIES,
) {
    companion object {
        val DEFAULT_CAPABILITIES = listOf(
            "open_app", "click", "type", "scroll", "swipe", "back", "verify", "complete", "stop",
        )
    }

    private val session = UUID.randomUUID().toString()
    private var pending: String? = null
    private var count = 0

    fun localOcr(screen: ScreenSnapshot, lines: List<VisualLine>): AgentDecision? {
        val query = Regex("""(?i)^(?:tap|click) (.+)$""").matchEntire(goal.trim())?.groupValues?.get(1) ?: return null
        val line = lines.singleOrNull { it.text.trim().equals(query,true) } ?: return null
        val target = Grounding.visualTarget(screen,line.box.centerX,line.box.centerY) ?: return null
        if (target.editable) return null
        val label = target.displayLabel()
        val step = SkydiveStep.UiClick(target.id,label,target.bounds,"Tap $query",screen.packageName,target.resourceId)
        return AgentDecision(false,step.instruction,step,true,"ocr")
    }

    fun request(
        screen: ScreenSnapshot,
        frame: VisualFrame,
        previous: String?,
        localChange: Boolean,
        contextTurns: List<GoalSession.TurnRecord> = emptyList(),
        allowedApps: List<String> = emptyList(),
    ): JSONObject {
        require(pending == null && ++count <= 13 && !screen.hasSensitiveField)
        require(screen.width > 0 && screen.height > 0)
        require(!privateText(goal) && !privateText(previous.orEmpty()) &&
            !privateText(frame.lines.joinToString(" ") { it.text }) && !privateText(screen.toCompactPrompt()))
        require(frame.jpeg.length in 1..1_500_000 && goal.length <= 2000)
        val id = UUID.randomUUID().toString()
        pending = id
        fun coords(b: RectBox) = JSONArray(listOf(b.left,b.top,b.right,b.bottom))
        val controls = screen.nodes.map { n ->
            val b = n.bounds
            JSONObject().put("id",n.id).put("label",n.displayLabel()).put("click",n.clickable)
                .put("edit",n.editable).put("selected",n.selected).put("scroll",n.scrollable)
                .put("box",coords(RectBox(b.left*1000/screen.width,b.top*1000/screen.height,
                    b.right*1000/screen.width,b.bottom*1000/screen.height)))
                .apply {
                    if (n.resourceId.isNotBlank()) put("resource_id", n.resourceId.take(64))
                    if (n.region in setOf("T", "M", "B")) put("region", n.region)
                }
        }
        val ocr = frame.lines.take(60).map { JSONObject().put("text",it.text.take(160)).put("box",coords(it.box)) }
        val payload = JSONObject().put("version",1).put("session",session).put("id",id).put("goal",goal)
            .put("mode",mode.name).put("phase",if (previous == null) "plan" else "verify")
            .put("previous",previous?.take(400)).put("local_change",localChange)
            .put("package",screen.packageName).put("controls",JSONArray(controls)).put("ocr",JSONArray(ocr))
            .put("jpeg",frame.jpeg)
            .put("capabilities", JSONArray(capabilities))
        if (contextTurns.isNotEmpty()) {
            val safeTurns = contextTurns.filter {
                it.packageName.isNotBlank() && it.packageName == screen.packageName &&
                    !privateText(it.goal) && !privateText(it.outcome) && !privateText(it.app)
            }.takeLast(3)
            if (safeTurns.isNotEmpty()) {
                payload.put(
                    "context_turns",
                    JSONArray(safeTurns.map { t ->
                        JSONObject().put("goal", t.goal.take(200)).put("app", t.app.take(80)).put("outcome", t.outcome.take(200))
                    }),
                )
            }
        }
        if (allowedApps.isNotEmpty()) {
            payload.put("allowed_apps", JSONArray(allowedApps.take(30)))
        }
        return payload
    }

    fun response(raw: String, screen: ScreenSnapshot, verifying: Boolean): AgentDecision {
        val expected = requireNotNull(pending)
        pending = null
        val obj = JSONObject(raw)
        require(obj.getString("id") == expected && obj.get("version") == 1)
        if (obj.has("succeeded") && obj.opt("succeeded") != true) {
            return AgentDecision(true,"Task blocked or incomplete",null,false,"visual-stop")
        }
        if (verifying) require(obj.opt("verified") == true)
        val summary = obj.optString("summary").take(180)
        if (obj.opt("done") == true) {
            require(!obj.has("step") && summary.isNotBlank())
            return AgentDecision(true,summary,null,false,"visual")
        }
        require(obj.opt("done") == false)
        val action = obj.getJSONObject("step")
        val type = action.getString("type")
        require(type in setOf("click","type","point","scroll","swipe","system","open"))
        if (type == "swipe") {
            val dir = action.getString("direction").trim().lowercase()
            require(dir in setOf("up","down","left","right"))
            return AgentDecision(false,"Swipe $dir",SkydiveStep.UiScroll(dir,"Swipe $dir"),true,"visual")
        }
        if (type == "open") {
            val name = action.getString("app").trim()
            require(name.length in 1..100)
            return AgentDecision(false,"Open $name",SkydiveStep.AppAction(Action(Kind.APP,name),"Open $name"),true,"visual")
        }
        if (type == "system") require(action.getString("action") == "back")
        if (type == "point") require(action.get("x") is Int && action.get("y") is Int)
        if (type == "type" || type == "click") {
            val node = screen.nodes.single { it.id == action.get("node_id") }
            if (type == "type") {
                val value = action.getString("text")
                require(node.editable && value.isNotBlank() && value.length <= 120 && !privateText(value))
            } else require(node.clickable)
        }
        action.remove("instruction")
        val parsed = SkydivePlanner.parseAgentDecisionJson(obj.toString(),mode,screen,hasImage=true)
        require(!parsed.done && parsed.step != null && parsed.step !is SkydiveStep.SpeakAnswer)
        return parsed.copy(source="visual",needsConfirmation=true)
    }
}
