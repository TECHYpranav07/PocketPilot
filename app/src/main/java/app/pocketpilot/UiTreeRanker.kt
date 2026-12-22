package app.pocketpilot

object UiTreeRanker {
    private val stopWords = setOf("the", "and", "open", "tap", "click", "go", "to", "in", "my", "section", "tab")
    private val words = Regex("""[\p{L}\p{N}]{3,}""")
    private val whitespace = Regex("""\s+""")

    private data class Key(
        val region: String,
        val label: String,
        val clickable: Boolean,
        val editable: Boolean,
        val scrollable: Boolean,
    )

    fun rankAndPrune(
        raw: List<UiNodeSnapshot>,
        maxNodes: Int = 30,
        goalHint: String = "",
    ): List<UiNodeSnapshot> {
        if (maxNodes <= 0) return emptyList()
        val tokens = words.findAll(goalHint.lowercase()).map { it.value }.toSet() - stopWords
        val counts = mutableMapOf<Key, Int>()
        val ranked = raw.indices.mapNotNull { index ->
            val node = raw[index]
            val label = node.text.ifBlank { node.contentDesc }.trim().lowercase().replace(whitespace, " ")
            val key = Key(node.region, label.ifBlank { node.resourceId.lowercase() },
                node.clickable, node.editable, node.scrollable)
            val count = counts[key] ?: 0
            if (count >= 2) return@mapNotNull null
            counts[key] = count + 1

            var score = 0
            if (node.editable) score += 80
            val match = node.matchText().lowercase()
            if (tokens.any { it in match }) score += 90
            if (node.selected) score += 30
            if (node.clickable) score += 40
            if (label.isNotEmpty()) score += 25
            if (node.resourceId.isNotBlank()) score += 20
            if (node.scrollable) score += 15
            if (node.region == "B" || node.region == "T") score += 35
            if (label.isEmpty() && !node.clickable && !node.editable && !node.scrollable) score -= 50
            index to score
        }.sortedByDescending { it.second }.map { it.first }

        val bottom = ranked.filter { raw[it].region == "B" }.take(8)
        val top = ranked.filter { raw[it].region == "T" }.take(6)
        return (bottom + top + ranked).distinct().take(maxNodes).sorted()
            .mapIndexed { index, original -> raw[original].copy(id = index + 1) }
    }
}
