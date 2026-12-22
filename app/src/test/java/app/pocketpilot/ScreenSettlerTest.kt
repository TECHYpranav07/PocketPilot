package app.pocketpilot

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenSettlerTest {
    private val settler = ScreenSettler { System.nanoTime() / 1_000_000L }

    @Test
    fun selfEventsAreIgnored() = runBlocking {
        val waiting = async(start = CoroutineStart.UNDISPATCHED) { settler.waitForTransition(50L, 0L) }
        settler.onEvent(ScreenSettler.EVENT_VIEW_CLICKED, "pilot", "pilot")
        settler.onEvent(ScreenSettler.EVENT_WINDOW_CONTENT_CHANGED, "pilot", "pilot")
        settler.onEvent(ScreenSettler.EVENT_WINDOW_STATE_CHANGED, "pilot", "pilot")
        assertFalse(waiting.await())
    }

    @Test
    fun contentBurstRestartsQuietPeriod() = runBlocking {
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            val observed = settler.waitForTransition(1_000L, 120L)
            observed to System.nanoTime()
        }
        repeat(3) {
            settler.onEvent(ScreenSettler.EVENT_WINDOW_CONTENT_CHANGED, "mail", "pilot")
            delay(45L)
        }
        val last = System.nanoTime()
        settler.onEvent(ScreenSettler.EVENT_WINDOW_CONTENT_CHANGED, "mail", "pilot")
        val (observed, finished) = waiting.await()
        assertTrue(observed)
        assertTrue(finished - last >= 115_000_000L)
    }

    @Test
    fun timeoutWithoutEventsReturnsFalse() = runBlocking {
        assertFalse(settler.waitForTransition(30L))
    }

    @Test
    fun concurrentWaitersRespectCancellationAndOverallTimeout() = runBlocking {
        fun waitForEvent() = async(start = CoroutineStart.UNDISPATCHED) {
            settler.waitForTransition(100L, 1_000L)
        }
        val cancelled = waitForEvent()
        val first = waitForEvent()
        val second = waitForEvent()
        cancelled.cancelAndJoin()
        settler.onEvent(ScreenSettler.EVENT_VIEW_CLICKED, "", "pilot")
        assertTrue(first.await())
        assertTrue(second.await())
        assertFalse(settler.waitForTransition(30L))
    }
}
