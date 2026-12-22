package app.pocketpilot

object OutcomeVerifier {
    data class VerificationResult(val changed: Boolean, val reason: String)

    fun verify(step: SkydiveStep, before: ScreenSnapshot?, after: ScreenSnapshot?): VerificationResult {
        if (step is SkydiveStep.SpeakAnswer || step is SkydiveStep.UiHighlight ||
            (step is SkydiveStep.AppAction && step.action.kind != Kind.APP)
        ) return VerificationResult(true, "No screen change required")
        if (after == null) return VerificationResult(false, "No screen snapshot after action")

        if (step is SkydiveStep.AppAction) {
            val name = step.action.text.trim()
            val hint = AppPlaybooks.appPackageHint(name)
            val matches = name.isNotBlank() && (after.appLabel.contains(name, true) ||
                after.packageName.contains(name.lowercase().replace(" ", "")) ||
                (hint.isNotBlank() && after.packageName == hint))
            return VerificationResult(matches, if (matches) "Target app active" else "Target app not observed")
        }

        if (before == null) return VerificationResult(false, "Missing initial screen")
        if (step is SkydiveStep.UiType) {
            val fields = after.nodes.filter { it.editable }
            val field = fields.singleOrNull {
                if (step.resourceId.isNotBlank()) it.resourceId == step.resourceId
                else it.bounds == step.bounds || (it.id == step.nodeId && fields.size == 1)
            }
            val match = after.packageName == before.packageName && field?.text == step.textToType.trim()
            return VerificationResult(match, if (match) "Draft verified" else "Draft not verified")
        }
        if (step is SkydiveStep.UiClick) {
            fun matches(node: UiNodeSnapshot): Boolean = when {
                step.resourceId.isNotBlank() -> node.resourceId == step.resourceId
                step.label.isNotBlank() -> node.displayLabel().equals(step.label, true)
                else -> node.id == step.nodeId
            }
            fun target(screen: ScreenSnapshot) = screen.nodes.firstOrNull { it.id == step.nodeId && matches(it) }
                ?: screen.nodes.firstOrNull(::matches)
            val previous = target(before)
            if (previous != null) Grounding.toggleResult(previous, after)?.let {
                val verified = it && before.packageName == after.packageName
                return VerificationResult(verified, if (verified) "State verified" else "State not verified")
            }
            val current = target(after)
            if (previous != null && current == null) return VerificationResult(true, "Target disappeared")
            if (previous?.selected != true && current?.selected == true) {
                return VerificationResult(true, "Target selected")
            }
        }
        if (after.screenFingerprint() != before.screenFingerprint()) return VerificationResult(true, "Screen changed")
        return VerificationResult(false, "Screen unchanged")
    }
}
