package com.phonedex.agent.projection

/**
 * Pure, testable policy for controlled visual frame streaming.
 * Enforces: session gating, connection gating, screen-change gating, duplicate
 * frame suppression, stale frame rejection, and configurable minimum interval.
 * Only one latest frame is ever held (backpressure by dropping older frames).
 */
class VisualFrameGate {
    private var lastSentHash: String? = null
    private var lastSentCapturedAtMs: Long = 0L
    private var lastSentWallMs: Long = 0L
    private var droppedFrames: Int = 0

    val dropCount: Int get() = droppedFrames

    fun onSessionStarted() {
        lastSentHash = null
        lastSentCapturedAtMs = 0L
        lastSentWallMs = 0L
        droppedFrames = 0
    }

    fun onSessionEnded() {
        lastSentHash = null
        lastSentCapturedAtMs = 0L
        lastSentWallMs = 0L
    }

    /**
     * Returns true only if this frame should be uploaded. Does not mutate state
     * when the session is inactive/not connected.
     */
    fun shouldSend(
        frameHash: String,
        capturedAtMs: Long,
        sessionActive: Boolean,
        connected: Boolean,
        visualEnabled: Boolean,
        screenChanged: Boolean,
        minIntervalMs: Int,
        nowMs: Long
    ): Boolean {
        if (!sessionActive || !connected || !visualEnabled || !screenChanged) return false
        if (capturedAtMs <= 0L) return false
        // Reject stale frames captured before the last sent frame.
        if (lastSentCapturedAtMs > 0L && capturedAtMs <= lastSentCapturedAtMs) {
            droppedFrames++
            return false
        }
        // Duplicate content (identical screen) is not uploaded.
        if (frameHash == lastSentHash) {
            droppedFrames++
            return false
        }
        val interval = minIntervalMs.coerceIn(100, 10_000)
        if (lastSentWallMs > 0L && nowMs - lastSentWallMs < interval) {
            droppedFrames++
            return false
        }
        lastSentHash = frameHash
        lastSentCapturedAtMs = capturedAtMs
        lastSentWallMs = nowMs
        return true
    }
}
