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

    data class ApprovalCheckResult(val valid: Boolean, val diagnosticCode: String)

    /**
     * Target-scoped revalidation after user confirmation.
     * Prevents spurious "Approval expired" failures caused by harmless status-bar clock ticks
     * or blinking cursors, while strictly rejecting package switches, sensitive fields,
     * unexpected header/dialog changes, and moved/missing targets.
     */
    fun revalidateApprovedTarget(
        step: SkydiveStep,
        before: ScreenSnapshot?,
        after: ScreenSnapshot?,
    ): ApprovalCheckResult {
        if (before == null || after == null) return ApprovalCheckResult(false, "snapshot_missing")
        if (after.hasSensitiveField) return ApprovalCheckResult(false, "sensitive_field")
        if (after.packageName != before.packageName) return ApprovalCheckResult(false, "package_changed")

        // For sensitive actions, keep strict top-header and editable-field integrity checks
        val beforeHeaders = before.nodes.filter { it.region == "T" && !it.editable }.map { it.displayLabel().lowercase() }
        val afterHeaders = after.nodes.filter { it.region == "T" && !it.editable }.map { it.displayLabel().lowercase() }
        if (step.isSensitive()) {
            if (beforeHeaders != afterHeaders) return ApprovalCheckResult(false, "sensitive_header_changed")
            val beforeEdits = before.nodes.filter { it.editable }.map { it.text }
            val afterEdits = after.nodes.filter { it.editable }.map { it.text }
            if (beforeEdits != afterEdits) return ApprovalCheckResult(false, "sensitive_draft_changed")
        } else if (beforeHeaders.isNotEmpty() && afterHeaders.isNotEmpty() &&
            beforeHeaders.intersect(afterHeaders.toSet()).isEmpty()
        ) {
            // Complete replacement of top header indicates an unexpected modal/screen transition
            return ApprovalCheckResult(false, "header_replaced")
        }

        fun boundsClose(a: RectBox, b: RectBox): Boolean =
            kotlin.math.abs(a.centerX - b.centerX) <= 48 && kotlin.math.abs(a.centerY - b.centerY) <= 48

        return when (step) {
            is SkydiveStep.UiClick -> {
                val matched = after.nodes.any { node ->
                    node.clickable &&
                        boundsClose(node.bounds, step.bounds) &&
                        ((step.resourceId.isNotBlank() && node.resourceId == step.resourceId) ||
                            node.displayLabel().equals(step.label, true))
                }
                if (matched) ApprovalCheckResult(true, "ok") else ApprovalCheckResult(false, "click_target_changed")
            }
            is SkydiveStep.UiType -> {
                val matched = after.nodes.any { node ->
                    node.editable &&
                        boundsClose(node.bounds, step.bounds) &&
                        ((step.resourceId.isNotBlank() && node.resourceId == step.resourceId) ||
                            node.displayLabel().equals(step.label, true))
                }
                if (matched) ApprovalCheckResult(true, "ok") else ApprovalCheckResult(false, "type_target_changed")
            }
            else -> ApprovalCheckResult(true, "ok")
        }
    }

    fun normalizeMathDisplay(raw: String): String = raw
        .lowercase()
        .replace("plus", "+")
        .replace("minus", "-")
        .replace("×", "*")
        .replace("÷", "/")
        .replace("−", "-")
        .replace(",", "")
        .replace(Regex("""\s+"""), "")
}
