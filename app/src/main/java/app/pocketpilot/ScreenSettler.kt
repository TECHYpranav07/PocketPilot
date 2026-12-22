package app.pocketpilot

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

class ScreenSettler(private val clockMs: () -> Long = System::currentTimeMillis) {
    companion object {
        const val EVENT_VIEW_CLICKED = 1
        const val EVENT_WINDOW_STATE_CHANGED = 32
        const val EVENT_WINDOW_CONTENT_CHANGED = 2048
    }

    private val waiters = mutableSetOf<Channel<Unit>>()
    @Volatile
    private var lastEventAtMs = 0L

    fun onEvent(eventType: Int, packageName: String, selfPackage: String) {
        if (packageName == selfPackage) return
        when (eventType) {
            EVENT_VIEW_CLICKED, EVENT_WINDOW_STATE_CHANGED, EVENT_WINDOW_CONTENT_CHANGED -> {
                val active = synchronized(waiters) {
                    lastEventAtMs = clockMs()
                    waiters.toList()
                }
                active.forEach { it.trySend(Unit) }
            }
        }
    }

    suspend fun waitForTransition(timeoutMs: Long = 900L, debounceMs: Long = 140L): Boolean {
        val signal = Channel<Unit>(Channel.CONFLATED)
        synchronized(waiters) { waiters.add(signal) }
        var observed = false
        try {
            withTimeoutOrNull(timeoutMs) {
                signal.receive()
                observed = true
                while (true) {
                    val remaining = debounceMs - (clockMs() - lastEventAtMs).coerceAtLeast(0L)
                    if (remaining <= 0L) break
                    if (withTimeoutOrNull(remaining) { signal.receive() } == null) break
                }
            }
            return observed
        } finally {
            synchronized(waiters) { waiters.remove(signal) }
            signal.cancel()
        }
    }
}
