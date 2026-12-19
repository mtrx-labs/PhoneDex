package com.phonedex.agent.service

import com.phonedex.agent.ui.screens.formatScreenSummaryHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptAndOverlaySyncTest {

    @Test
    fun `partial transcripts update active message with stable id and keep prior references`() {
        val reducer = TranscriptReducer(maxHistory = 60)
        val initial = reducer.append(emptyList(), "user", "Open Settings", isFinal = true, nowMs = 1L)!!
        val partial1 = reducer.append(initial, "agent", "Opening", isFinal = false, nowMs = 2L)!!
        assertEquals(2, partial1.size)
        val activeId = partial1.last().id

        val partial2 = reducer.append(partial1, "agent", " Settings", isFinal = false, nowMs = 3L)!!
        assertEquals(2, partial2.size)
        assertSame(initial[0], partial2[0])
        assertEquals(activeId, partial2.last().id)
        assertEquals("Opening Settings", partial2.last().text)
        assertFalse(partial2.last().isFinal)

        val finalList = reducer.append(partial2, "agent", "Opening Settings now.", isFinal = true, nowMs = 4L)!!
        assertEquals(2, finalList.size)
        assertSame(initial[0], finalList[0])
        assertEquals(activeId, finalList.last().id)
        assertEquals("Opening Settings now.", finalList.last().text)
        assertTrue(finalList.last().isFinal)
    }

    @Test
    fun `empty partial update is ignored and blank final preserves accumulated text`() {
        val reducer = TranscriptReducer()
        assertNull(reducer.append(emptyList(), "agent", "", isFinal = false, nowMs = 1L))

        val partial = reducer.append(emptyList(), "agent", "Hello world", isFinal = false, nowMs = 2L)!!
        assertNull(reducer.append(partial, "agent", "", isFinal = false, nowMs = 3L))

        val finalized = reducer.append(partial, "agent", "", isFinal = true, nowMs = 4L)!!
        assertEquals("Hello world", finalized.single().text)
        assertTrue(finalized.single().isFinal)
    }

    @Test
    fun `transcript history stays bounded with unique ids`() {
        val reducer = TranscriptReducer(maxHistory = 5)
        var list = emptyList<TranscriptMessage>()
        for (i in 1..10) {
            list = reducer.append(list, "user", "msg $i", isFinal = true, nowMs = i.toLong())!!
        }
        assertEquals(5, list.size)
        assertEquals(listOf("msg 6", "msg 7", "msg 8", "msg 9", "msg 10"), list.map { it.text })
        assertEquals(5, list.map { it.id }.toSet().size)
    }

    @Test
    fun `overlay sync gates rapid partial tokens while keeping final and critical events immediate`() {
        val gate = OverlaySyncGate(minPartialIntervalMs = 250L, minPartialDeltaChars = 8)

        // First partial syncs immediately
        assertTrue(
            gate.shouldSync(
                state = "listening", task = "Check", action = null, transcript = "Hi",
                isMuted = false, pendingApprovalId = null, errorText = null,
                nowMs = 0L, force = false, isTranscriptFinal = false
            )
        )

        // Rapid partial token 40 ms later is suppressed
        assertFalse(
            gate.shouldSync(
                state = "listening", task = "Check", action = null, transcript = "Hi there",
                isMuted = false, pendingApprovalId = null, errorText = null,
                nowMs = 40L, force = false, isTranscriptFinal = false
            )
        )

        // Small delta even after 250 ms is suppressed
        assertFalse(
            gate.shouldSync(
                state = "listening", task = "Check", action = null, transcript = "Hi there!",
                isMuted = false, pendingApprovalId = null, errorText = null,
                nowMs = 300L, force = false, isTranscriptFinal = false
            )
        )

        // Material delta after interval syncs
        assertTrue(
            gate.shouldSync(
                state = "listening", task = "Check", action = null, transcript = "Hi there, checking now",
                isMuted = false, pendingApprovalId = null, errorText = null,
                nowMs = 320L, force = false, isTranscriptFinal = false
            )
        )

        // Final transcript always syncs immediately even within interval
        assertTrue(
            gate.shouldSync(
                state = "listening", task = "Check", action = null, transcript = "Hi there, checking now.",
                isMuted = false, pendingApprovalId = null, errorText = null,
                nowMs = 330L, force = false, isTranscriptFinal = true
            )
        )

        // Critical approval change syncs immediately even with unchanged transcript
        assertTrue(
            gate.shouldSync(
                state = "awaiting_approval", task = "Check", action = "Send", transcript = "Hi there, checking now.",
                isMuted = false, pendingApprovalId = "req-1", errorText = null,
                nowMs = 335L, force = true, isTranscriptFinal = false
            )
        )
    }

    @Test
    fun `finalizing open transcript starts a new bubble on next turn`() {
        val reducer = TranscriptReducer()
        val turn1 = reducer.append(emptyList(), "agent", "I'm doing well, thank you for", isFinal = false, nowMs = 1L)!!
        val (finalizedTurn1, msg) = reducer.finalize(turn1, speaker = "agent", nowMs = 2L)!!
        assertTrue(msg.isFinal)
        assertEquals(turn1.single().id, msg.id)
        assertEquals("I'm doing well, thank you for", msg.text)

        // Second finalize is a no-op
        assertNull(reducer.finalize(finalizedTurn1, speaker = "agent", nowMs = 3L))

        // Next agent output starts a separate bubble instead of concatenating
        val turn2 = reducer.append(finalizedTurn1, "agent", "How can I help you out today?", isFinal = false, nowMs = 4L)!!
        assertEquals(2, turn2.size)
        assertEquals("I'm doing well, thank you for", turn2[0].text)
        assertTrue(turn2[0].isFinal)
        assertEquals("How can I help you out today?", turn2[1].text)
        assertFalse(turn2[1].isFinal)
        assertNotEquals(turn2[0].id, turn2[1].id)
    }

    @Test
    fun `screen summary header omits screen observation revision`() {
        val header = formatScreenSummaryHeader("com.android.settings", 12)
        assertEquals("com.android.settings • 12 elements", header)
        assertFalse(header.contains(" v"))

        val single = formatScreenSummaryHeader("com.android.settings", 1)
        assertEquals("com.android.settings • 1 element", single)
        assertNotEquals(header, single)
    }
}
