package com.phonedex.agent.audio

/** Single owner of the device microphone at any point in time. */
enum class MicrophoneOwner {
    NONE,
    WAKE_WORD,
    GEMINI_LIVE
}

/**
 * Explicit per-session configuration. A text-only session sets
 * voiceInputEnabled=false and must never capture microphone audio.
 */
data class LiveSessionConfig(
    val sessionId: String,
    val voiceInputEnabled: Boolean,
    val voiceOutputEnabled: Boolean,
    val wakeWordEnabled: Boolean,
    val visualInputEnabled: Boolean = true
) {
    fun allowsGeminiMicrophoneCapture(
        owner: MicrophoneOwner,
        micGranted: Boolean,
        connected: Boolean
    ): Boolean = voiceInputEnabled && micGranted && connected && owner == MicrophoneOwner.GEMINI_LIVE

    fun allowsWakeWordCapture(owner: MicrophoneOwner, micGranted: Boolean, sessionActive: Boolean): Boolean =
        wakeWordEnabled && micGranted && !sessionActive && owner == MicrophoneOwner.WAKE_WORD
}

/**
 * Deterministic microphone ownership handoff:
 * wake-word owns mic while idle -> releases on detection -> Gemini Live owns mic
 * during session -> releases on end/interrupt -> wake-word resumes.
 */
class MicrophoneArbiter {
    var owner: MicrophoneOwner = MicrophoneOwner.NONE
        private set

    fun acquireWakeWord(): Boolean {
        if (owner == MicrophoneOwner.WAKE_WORD) return true
        if (owner != MicrophoneOwner.NONE) return false
        owner = MicrophoneOwner.WAKE_WORD
        return true
    }

    fun releaseWakeWord() {
        if (owner == MicrophoneOwner.WAKE_WORD) owner = MicrophoneOwner.NONE
    }

    /** Returns true when Gemini Live now owns the microphone. */
    fun acquireGemini(): Boolean {
        if (owner == MicrophoneOwner.GEMINI_LIVE) return true
        // Wake word must release first; never let both owners capture at once.
        if (owner == MicrophoneOwner.WAKE_WORD) {
            // Caller is expected to stop the wake detector first. Refuse the handoff
            // unless the wake owner was released.
            return false
        }
        if (owner != MicrophoneOwner.NONE) return false
        owner = MicrophoneOwner.GEMINI_LIVE
        return true
    }

    fun releaseGemini() {
        if (owner == MicrophoneOwner.GEMINI_LIVE) owner = MicrophoneOwner.NONE
    }

    fun releaseAll() {
        owner = MicrophoneOwner.NONE
    }
}
