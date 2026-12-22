package app.pocketpilot

class GoalSession {
    data class TurnRecord(val goal: String, val app: String, val outcome: String, val packageName: String = "")

    private val turns = ArrayDeque<String>()
    private val structuredTurns = ArrayDeque<TurnRecord>()
    private val hints = linkedMapOf<Pair<String,String>,String>()
    private var last = -1L
    var lastGoal: String = ""
        private set
    var previousAppLabel: String = ""
        private set
    var lastAppLabel: String = ""
        private set

    fun clear() {
        turns.clear()
        structuredTurns.clear()
        hints.clear()
        last = -1
        lastGoal = ""
        previousAppLabel = ""
        lastAppLabel = ""
    }

    fun context(goal: String, now: Long): String {
        if (last >= 0 && now - last > 180000L) clear()
        if (!Regex(
                """(?i)\b(it|them|him|her|that|same|again|continue|previous|reply|there|those|second|third|first|summarize|draft|professional|shorter|formal|repeat|wapas|dobara|isko|usko|phir)\b""",
            ).containsMatchIn(goal)
        ) return ""
        return turns.joinToString("\n")
    }

    fun recentTurnsForBackend(now: Long): List<TurnRecord> {
        if (last >= 0 && now - last > 180000L) {
            clear()
            return emptyList()
        }
        return structuredTurns.toList()
    }

    fun remember(goal: String, app: String, outcome: String, now: Long, packageName: String = "") {
        if (last >= 0 && now - last > 180000L) clear()
        last = now
        val line = redactSensitiveText("$app | $goal | $outcome", false)
        if ("[REDACTED" in line || privateText(line)) return
        if (app.isNotBlank() && !app.equals(lastAppLabel, true)) {
            if (lastAppLabel.isNotBlank()) previousAppLabel = lastAppLabel
            lastAppLabel = app
        }
        lastGoal = goal.take(200)
        if (turns.size >= 5) turns.removeFirst()
        turns.addLast(line.take(280))
        if (structuredTurns.size >= 5) structuredTurns.removeFirst()
        structuredTurns.addLast(TurnRecord(goal.take(200), app.take(80), outcome.take(200), packageName.take(80)))
    }

    fun resolveMetaFollowUp(goal: String, now: Long): String? {
        if (last >= 0 && now - last > 180000L) {
            clear()
            return null
        }
        val lower = goal.trim().lowercase().trimEnd('.', '!', '?')
        if (lower in setOf("repeat", "repeat that", "repeat the previous task", "do that again", "dobara karo", "phir se karo")) {
            return lastGoal.takeIf { it.isNotBlank() }
        }
        if (lower in setOf("go back to what i was doing", "return to previous app", "back to previous app", "wapas jao")) {
            val targetApp = previousAppLabel.ifBlank { lastAppLabel }
            return targetApp.takeIf { it.isNotBlank() }?.let { "open $it" }
        }
        return null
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
