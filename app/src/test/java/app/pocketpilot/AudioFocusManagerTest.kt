package app.pocketpilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioFocusManagerTest {
    private class FakeBackend(var grant: Boolean = true) : AudioFocusBackend {
        var requests = 0
        var abandons = 0

        override fun requestDucking(): Boolean {
            requests++
            return grant
        }

        override fun abandon() {
            abandons++
        }
    }

    @Test
    fun acquireAndReleaseAreIdempotent() {
        val backend = FakeBackend(grant = true)
        val controller = AudioFocusController(backend)

        assertFalse(controller.isHeld())
        controller.release()
        assertEquals(0, backend.abandons)

        assertTrue(controller.acquireDucking())
        assertTrue(controller.acquireDucking())
        assertTrue(controller.isHeld())
        assertEquals(1, backend.requests)

        controller.release()
        controller.release()
        assertFalse(controller.isHeld())
        assertEquals(1, backend.abandons)
    }

    @Test
    fun failedRequestDoesNotMarkHeldOrAbandon() {
        val backend = FakeBackend(grant = false)
        val controller = AudioFocusController(backend)

        assertFalse(controller.acquireDucking())
        assertFalse(controller.isHeld())
        assertEquals(1, backend.requests)

        controller.release()
        assertEquals(0, backend.abandons)
    }

    @Test
    fun withDuckingReleasesOnNormalReturn() {
        val backend = FakeBackend(grant = true)
        val controller = AudioFocusController(backend)

        val result = controller.withDucking {
            assertTrue(controller.isHeld())
            "ok"
        }

        assertEquals("ok", result)
        assertFalse(controller.isHeld())
        assertEquals(1, backend.requests)
        assertEquals(1, backend.abandons)
    }

    @Test
    fun withDuckingReleasesOnException() {
        val backend = FakeBackend(grant = true)
        val controller = AudioFocusController(backend)

        var caught = false
        try {
            controller.withDucking<Unit> {
                assertTrue(controller.isHeld())
                throw IllegalStateException("boom")
            }
        } catch (_: IllegalStateException) {
            caught = true
        }

        assertTrue(caught)
        assertFalse(controller.isHeld())
        assertEquals(1, backend.requests)
        assertEquals(1, backend.abandons)
    }
}
