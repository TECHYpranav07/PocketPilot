package app.pocketpilot

class GoalSession {
    private val turns = ArrayDeque<String>()
    private val hints = linkedMapOf<Pair<String,String>,String>()
    private var last = -1L
    fun clear() { turns.clear(); hints.clear(); last = -1 }

    fun context(goal: String, now: Long): String {
        if (now - last > 180000L) clear()
        if (!Regex("""(?i)\b(it|them|him|her|that|same|again|continue|previous|reply|there|those)\b""").containsMatchIn(goal)) return ""
        return turns.joinToString("\n")
    }

    fun remember(goal: String, app: String, outcome: String, now: Long) {
        context(goal, now)
        last = now
        val line = redactSensitiveText("$app | $goal | $outcome", false)
        if ("[REDACTED" in line) return
        if (turns.size >= 3) turns.removeFirst()
        turns.addLast(line.take(280))
    }

    fun learn(before: ScreenSnapshot, step: SkydiveStep, after: ScreenSnapshot) {
        if (step !is SkydiveStep.UiClick || step.isSensitive() || step.resourceId.isBlank() ||
            before.packageName != after.packageName || before.hasSensitiveField || after.hasSensitiveField) return
        val selected = after.nodes.singleOrNull { it.resourceId == step.resourceId } ?: return
        if (!selected.selected || !selected.displayLabel().equals(step.label,true)) return
        if (hints.size >= 32) hints.remove(hints.keys.first())
        hints[before.packageName to step.label.lowercase()] = step.resourceId
    }

    fun hint(screen: ScreenSnapshot?, goal: String): String {
        if (screen == null || screen.hasSensitiveField) return ""
        val candidate = screen.nodes.singleOrNull {
            val label = it.displayLabel().lowercase()
            it.clickable && label.length >= 3 && goal.contains(label,true) &&
                hints[screen.packageName to label] == it.resourceId
        } ?: return ""
        return "Previously verified navigation control #" + candidate.id + ". Check current state."
    }
}

object Grounding {
    private val toggle = Regex("""(?i)^(?:please )?(like|unlike|save|unsave|follow|unfollow|mute|unmute)(?: (?:this|the|current|that))?(?: (?:post|video|reel|clip|account|item|track|song|it))?[.!?]?$""")
    private val pairs = mapOf("like" to "unlike","save" to "unsave","follow" to "unfollow","mute" to "unmute")
    private fun inverse(word: String) = pairs[word] ?: pairs.entries.find { it.value == word }?.key
    private fun UiNodeSnapshot.verb() = displayLabel().substringBefore(',').trim().lowercase()

    fun togglePlan(goal: String, screen: ScreenSnapshot, mode: SkydiveMode): AgentDecision? {
        val verb = toggle.matchEntire(goal.trim())?.groupValues?.get(1)?.lowercase() ?: return null
        val opposite = inverse(verb)
        val node = screen.nodes.singleOrNull { it.clickable && (it.verb() == verb || it.verb() == opposite) } ?: return null
        val label = node.displayLabel()
        if (node.verb() != verb || (node.selected && !verb.startsWith("un"))) {
            return AgentDecision(true,"Already in requested state",null,false,"local")
        }
        val step = if (mode == SkydiveMode.DO)
            SkydiveStep.UiClick(node.id,label,node.bounds,"Tap $label",screen.packageName,node.resourceId)
        else SkydiveStep.UiHighlight(node.id,label,node.bounds,"Tap $label",screen.packageName,node.resourceId)
        return AgentDecision(false,step.instruction,step,true,"local")
    }

    fun toggleResult(previous: UiNodeSnapshot, after: ScreenSnapshot): Boolean? {
        val opposite = inverse(previous.verb()) ?: return null
        val current = after.nodes.singleOrNull {
            (previous.resourceId.isBlank() || it.resourceId == previous.resourceId) &&
                kotlin.math.abs(it.bounds.centerX - previous.bounds.centerX) < 40 &&
                kotlin.math.abs(it.bounds.centerY - previous.bounds.centerY) < 40 && it.clickable
        } ?: return false
        return current.verb() == opposite || (current.verb() == previous.verb() && current.selected != previous.selected &&
            current.selected == !previous.verb().startsWith("un"))
    }

    fun visualTarget(screen: ScreenSnapshot, x: Int, y: Int): UiNodeSnapshot? {
        if (screen.hasSensitiveField || x !in 0..1000 || y !in 0..1000 ||
            screen.width <= 0 || screen.height <= 0) return null
        val px = screen.width * x / 1000
        val py = screen.height * y / 1000
        return screen.nodes.singleOrNull {
            val b = it.bounds
            it.clickable && px in b.left until b.right && py in b.top until b.bottom &&
                b.width.toLong() * b.height < screen.width.toLong() * screen.height / 3
        }
    }
}
