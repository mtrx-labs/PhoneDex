package com.phonedex.agent.projection

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VisualFramePolicyTest {

    @Test
    fun `frames are only sent for active connected sessions on screen changes`() {
        val gate = VisualFrameGate()
        assertFalse(gate.shouldSend("h1", 1000, false, true, true, true, 500, 1000))
        assertFalse(gate.shouldSend("h1", 1000, true, false, true, true, 500, 1000))
        assertFalse(gate.shouldSend("h1", 1000, true, true, false, true, 500, 1000))
        assertFalse(gate.shouldSend("h1", 1000, true, true, true, false, 500, 1000))
        assertTrue(gate.shouldSend("h1", 1000, true, true, true, true, 500, 1000))
    }

    @Test
    fun `duplicate frames are suppressed`() {
        val gate = VisualFrameGate()
        assertTrue(gate.shouldSend("same", 1000, true, true, true, true, 500, 1000))
        assertFalse(gate.shouldSend("same", 2000, true, true, true, true, 500, 2000))
        assertEqualsInt(1, gate.dropCount)
    }

    @Test
    fun `stale frames and rate limit are enforced`() {
        val gate = VisualFrameGate()
        assertTrue(gate.shouldSend("a", 2000, true, true, true, true, 500, 2000))
        // Older captured frame is rejected.
        assertFalse(gate.shouldSend("b", 1500, true, true, true, true, 500, 3000))
        // New frame within interval is dropped.
        assertFalse(gate.shouldSend("b", 2500, true, true, true, true, 500, 2200))
        // After interval a new unique frame is sent.
        assertTrue(gate.shouldSend("b", 3000, true, true, true, true, 500, 2700))
    }

    @Test
    fun `ending a session stops frames and resets deduplication`() {
        val gate = VisualFrameGate()
        assertTrue(gate.shouldSend("same", 1000, true, true, true, true, 500, 1000))
        gate.onSessionEnded()
        assertFalse(gate.shouldSend("same", 2000, false, true, true, true, 500, 2000))
        assertTrue(gate.shouldSend("same", 3000, true, true, true, true, 500, 3000))
    }

    private fun assertEqualsInt(expected: Int, actual: Int) {
        org.junit.Assert.assertEquals(expected, actual)
    }
}
