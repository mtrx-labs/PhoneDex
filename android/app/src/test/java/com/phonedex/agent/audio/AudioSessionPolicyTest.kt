package com.phonedex.agent.audio

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioSessionPolicyTest {

    @Test
    fun `text-only session never allows microphone capture`() {
        val cfg = LiveSessionConfig(
            sessionId = "s-text",
            voiceInputEnabled = false,
            voiceOutputEnabled = false,
            wakeWordEnabled = false
        )
        assertFalse(cfg.allowsGeminiMicrophoneCapture(MicrophoneOwner.GEMINI_LIVE, micGranted = true, connected = true))
        assertFalse(cfg.allowsGeminiMicrophoneCapture(MicrophoneOwner.GEMINI_LIVE, micGranted = true, connected = false))
    }

    @Test
    fun `voice session requires ownership permission and connection`() {
        val cfg = LiveSessionConfig(
            sessionId = "s-voice",
            voiceInputEnabled = true,
            voiceOutputEnabled = true,
            wakeWordEnabled = true
        )
        assertTrue(cfg.allowsGeminiMicrophoneCapture(MicrophoneOwner.GEMINI_LIVE, micGranted = true, connected = true))
        assertFalse(cfg.allowsGeminiMicrophoneCapture(MicrophoneOwner.WAKE_WORD, micGranted = true, connected = true))
        assertFalse(cfg.allowsGeminiMicrophoneCapture(MicrophoneOwner.GEMINI_LIVE, micGranted = false, connected = true))
        assertFalse(cfg.allowsGeminiMicrophoneCapture(MicrophoneOwner.NONE, micGranted = true, connected = true))
    }

    @Test
    fun `microphone arbiter hands off wake word to gemini and back`() {
        val arbiter = MicrophoneArbiter()
        assertTrue(arbiter.acquireWakeWord())
        // Gemini cannot steal the mic while wake word owns it.
        assertFalse(arbiter.acquireGemini())
        // Wake-word detection releases the mic before the session starts.
        arbiter.releaseWakeWord()
        assertTrue(arbiter.acquireGemini())
        assertFalse(arbiter.acquireWakeWord())
        // Session ends or is interrupted -> Gemini releases -> wake word resumes.
        arbiter.releaseGemini()
        assertTrue(arbiter.acquireWakeWord())
        arbiter.releaseWakeWord()
        assertTrue(arbiter.acquireGemini())
        arbiter.releaseAll()
        assertTrue(arbiter.acquireWakeWord())
    }

    @Test
    fun `wake word capture requires no active session and granted mic`() {
        val cfg = LiveSessionConfig(
            sessionId = "s",
            voiceInputEnabled = true,
            voiceOutputEnabled = true,
            wakeWordEnabled = true
        )
        assertTrue(cfg.allowsWakeWordCapture(MicrophoneOwner.WAKE_WORD, micGranted = true, sessionActive = false))
        assertFalse(cfg.allowsWakeWordCapture(MicrophoneOwner.WAKE_WORD, micGranted = false, sessionActive = false))
        assertFalse(cfg.allowsWakeWordCapture(MicrophoneOwner.WAKE_WORD, micGranted = true, sessionActive = true))
    }
}
