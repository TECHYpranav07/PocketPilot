package app.pocketpilot

class AgentRuntime {
    @Volatile
    var state = AgentRuntimeState.IDLE
        private set

    @Volatile
    var sessionId = 0L
        private set

    private val visited = mutableSetOf<Pair<String, String>>()

    fun transition(next: AgentRuntimeState) {
        state = next
    }

    @Synchronized
    fun beginSession(): Long {
        visited.clear()
        return ++sessionId
    }

    @Synchronized
    fun recordAndCheckLoop(fingerprint: String, actionSummary: String): Boolean {
        if (fingerprint.isBlank()) return false
        return !visited.add(fingerprint.trim() to actionSummary.trim().lowercase())
    }
}
