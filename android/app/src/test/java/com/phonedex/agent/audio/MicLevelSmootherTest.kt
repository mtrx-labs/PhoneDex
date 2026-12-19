package com.phonedex.agent.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicLevelSmootherTest {

    @Test
    fun `throttles UI telemetry to configured interval while smoothing attack and release`() {
        val smoother = MicLevelSmoother(minIntervalMs = 80L, attackAlpha = 0.5f, releaseAlpha = 0.2f)

        // First sample emits immediately (smoothed from 0 toward 0.8 = 0.4)
        val first = smoother.update(rawLevel = 0.8f, nowMs = 0L)
        assertNotNull(first)
        assertEquals(0.4f, first!!, 0.001f)

        // 40 ms audio chunk arrives within 80 ms UI throttle window -> suppressed
        assertNull(smoother.update(rawLevel = 0.8f, nowMs = 40L))

        // At 80 ms, UI emits smoothly rising value
        val second = smoother.update(rawLevel = 0.8f, nowMs = 80L)
        assertNotNull(second)
        assertTrue(second!! > first)
        assertTrue(second < 0.8f)

        // Release falls more gradually than attack rises
        val third = smoother.update(rawLevel = 0f, nowMs = 160L)
        assertNotNull(third)
        assertTrue(third!! < second)
        assertTrue(third > 0f)
    }

    @Test
    fun `reset immediately clears microphone level to zero`() {
        val smoother = MicLevelSmoother(minIntervalMs = 80L, attackAlpha = 0.6f, releaseAlpha = 0.2f)
        val active = smoother.update(rawLevel = 0.9f, nowMs = 100L)
        assertNotNull(active)
        assertTrue(active!! > 0f)

        assertEquals(0f, smoother.reset(), 0.0001f)

        // Next update after reset starts cleanly from zero without waiting for throttle window
        val afterReset = smoother.update(rawLevel = 0.5f, nowMs = 110L)
        assertNotNull(afterReset)
        assertEquals(0.3f, afterReset!!, 0.001f)
    }

    @Test
    fun `1000ms of 40ms audio chunks emits within 10 to 15 Hz UI budget`() {
        val smoother = MicLevelSmoother()
        var uiEmissions = 0
        for (chunk in 0 until 25) {
            val raw = if (chunk % 2 == 0) 0.7f else 0.4f
            if (smoother.update(raw, nowMs = chunk * 40L) != null) {
                uiEmissions++
            }
        }
        assertTrue("Expected 10..15 UI updates/sec, got $uiEmissions", uiEmissions in 10..15)
    }

    @Test
    fun `speaker echo gate suppresses capture during playback and tail on speaker only`() {
        val gate = SpeakerEchoGate(echoTailMs = 350L)

        // Idle speaker -> open mic
        assertTrue(!gate.shouldSuppress(isPlaying = false, outputRoute = OutputRoute.BUILTIN_SPEAKER, hardwareAecActive = false, nowMs = 100L))

        // Playing on built-in speaker without hardware AEC -> suppress echo
        assertTrue(gate.shouldSuppress(isPlaying = true, outputRoute = OutputRoute.BUILTIN_SPEAKER, hardwareAecActive = false, nowMs = 200L))

        // Playing with isolated headset route -> keep full-duplex barge-in open
        assertTrue(!gate.shouldSuppress(isPlaying = true, outputRoute = OutputRoute.WIRED_HEADSET, hardwareAecActive = false, nowMs = 200L))

        // Playback ended -> remain suppressed for echo tail window
        gate.onPlaybackEnded(nowMs = 500L)
        assertTrue(gate.shouldSuppress(isPlaying = false, outputRoute = OutputRoute.BUILTIN_SPEAKER, hardwareAecActive = false, nowMs = 700L))
        assertTrue(!gate.shouldSuppress(isPlaying = false, outputRoute = OutputRoute.WIRED_HEADSET, hardwareAecActive = false, nowMs = 700L))

        // After echo tail expires -> open mic again
        assertTrue(!gate.shouldSuppress(isPlaying = false, outputRoute = OutputRoute.BUILTIN_SPEAKER, hardwareAecActive = false, nowMs = 850L))

        // Manual flush clears tail immediately
        gate.onPlaybackEnded(nowMs = 1000L)
        gate.onPlaybackFlushed()
        assertTrue(!gate.shouldSuppress(isPlaying = false, outputRoute = OutputRoute.BUILTIN_SPEAKER, hardwareAecActive = false, nowMs = 1010L))
    }
}
