package com.phonedex.agent.service

import com.phonedex.agent.core.CapabilitySnapshot
import com.phonedex.agent.core.PermissionManager
import com.phonedex.agent.core.RustAgentBridge
import com.phonedex.agent.core.SecurityPolicyConfigDto
import com.phonedex.agent.data.AgentSettings
import com.phonedex.agent.data.GeminiSettings
import com.phonedex.agent.data.SettingsRepository
import com.phonedex.agent.data.WakeWordSettings
import com.phonedex.agent.data.local.HistoryRepository
import com.phonedex.agent.audio.PcmAudioEngine
import com.phonedex.agent.audio.SherpaWakeWordEngine
import com.phonedex.agent.gemini.ConnectionState
import com.phonedex.agent.gemini.GeminiLiveClient
import com.phonedex.agent.gemini.GeminiLiveEvent
import com.phonedex.agent.overlay.FloatingOverlayController
import com.phonedex.agent.system.AndroidHostCommandExecutor
import io.mockk.coEvery
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import io.mockk.Runs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression tests for transcript handling and microphone telemetry decoupling in
 * [AgentOrchestrator]. Runs on the JVM (Robolectric for Android class loading) with mocked collaborators.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AgentOrchestratorTest {

    private class Harness(
        val orchestrator: AgentOrchestrator,
        val geminiEvents: MutableSharedFlow<GeminiLiveEvent>,
        val micSource: MutableStateFlow<Float>,
        val isCapturing: MutableStateFlow<Boolean>,
        val overlayController: FloatingOverlayController
    )

    private fun TestScope.harness(): Harness {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val appScope = CoroutineScope(SupervisorJob() + dispatcher)
        val ioDispatcher = dispatcher

        val rustBridge = mockk<RustAgentBridge>(relaxed = true)
        val geminiClient = mockk<GeminiLiveClient>(relaxed = true)
        val audioEngine = mockk<PcmAudioEngine>(relaxed = true)
        val wakeWordEngine = mockk<SherpaWakeWordEngine>(relaxed = true)
        val overlayController = mockk<FloatingOverlayController>(relaxed = true)
        val permissionManager = mockk<PermissionManager>(relaxed = true)
        val settingsRepository = mockk<SettingsRepository>(relaxed = true)
        val historyRepository = mockk<HistoryRepository>(relaxed = true)

        val agentEvents = MutableSharedFlow<JsonObject>(replay = 0, extraBufferCapacity = 1)
        val hostCommands = MutableSharedFlow<Pair<String, JsonObject>>(replay = 0, extraBufferCapacity = 1)
        val geminiEvents = MutableSharedFlow<GeminiLiveEvent>(replay = 0, extraBufferCapacity = 1)
        val connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
        val micSource = MutableStateFlow(0f)
        val isCapturing = MutableStateFlow(true)
        val isMuted = MutableStateFlow(false)
        val isPlaying = MutableStateFlow(false)
        val wakeListening = MutableStateFlow(false)
        val wakeModelReady = MutableStateFlow(false)

        every { rustBridge.agentEvents } returns agentEvents
        every { rustBridge.hostCommands } returns hostCommands
        every { geminiClient.events } returns geminiEvents
        every { geminiClient.connectionState } returns connectionState
        every { audioEngine.micLevel } returns micSource
        every { audioEngine.isCapturing } returns isCapturing
        every { audioEngine.isMuted } returns isMuted
        every { audioEngine.isPlaying } returns isPlaying
        every { wakeWordEngine.isListening } returns wakeListening
        every { wakeWordEngine.modelReady } returns wakeModelReady
        every { settingsRepository.agentSettings } returns MutableStateFlow(AgentSettings())
        every { settingsRepository.geminiSettings } returns MutableStateFlow(GeminiSettings())
        every { settingsRepository.wakeWordSettings } returns MutableStateFlow(WakeWordSettings())
        every { settingsRepository.securityPolicy } returns MutableStateFlow(SecurityPolicyConfigDto())
        every { permissionManager.snapshot() } returns CapabilitySnapshot()
        every { historyRepository.conversations } returns MutableStateFlow(emptyList())
        every { historyRepository.executions } returns MutableStateFlow(emptyList())
        coEvery { historyRepository.saveTurn(any(), any(), any()) } just Runs
        coEvery { historyRepository.saveAuditEntry(any()) } just Runs

        val orchestrator = AgentOrchestrator(
            context = mockk(relaxed = true),
            rustBridge = rustBridge,
            geminiClient = geminiClient,
            audioEngine = audioEngine,
            wakeWordEngine = wakeWordEngine,
            hostExecutor = mockk<AndroidHostCommandExecutor>(relaxed = true),
            overlayController = overlayController,
            permissionManager = permissionManager,
            settingsRepository = settingsRepository,
            historyRepository = historyRepository,
            json = Json,
            appScope = appScope,
            ioDispatcher = ioDispatcher
        )
        return Harness(orchestrator, geminiEvents, micSource, isCapturing, overlayController)
    }

    // ---- Partial transcripts: update active message, never duplicate (#5) ----

    @Test
    fun `partial transcript updates active message without duplicating`() = runTest {
        val h = harness()
        advanceUntilIdle()

        h.geminiEvents.emit(GeminiLiveEvent.InputTranscript("Open", isFinal = false))
        advanceUntilIdle()
        val afterFirst = h.orchestrator.sessionSnapshot.value.transcripts
        assertEquals(1, afterFirst.size)
        assertEquals("Open", afterFirst.first().text)
        assertFalse(afterFirst.first().isFinal)
        val firstId = afterFirst.first().id

        h.geminiEvents.emit(GeminiLiveEvent.InputTranscript(" Settings", isFinal = false))
        advanceUntilIdle()
        val afterSecond = h.orchestrator.sessionSnapshot.value.transcripts
        assertEquals("Active partial is updated in place, not appended", 1, afterSecond.size)
        assertEquals("Open Settings", afterSecond.first().text)
        assertFalse(afterSecond.first().isFinal)
        assertEquals(firstId, afterSecond.first().id)
    }

    // ---- Final transcripts preserved and ordered (#6) ----

    @Test
    fun `final transcripts are preserved and correctly ordered`() = runTest {
        val h = harness()
        advanceUntilIdle()

        h.geminiEvents.emit(GeminiLiveEvent.InputTranscript("Open Settings", isFinal = true))
        h.geminiEvents.emit(GeminiLiveEvent.OutputTranscript("Done", isFinal = true))
        h.geminiEvents.emit(GeminiLiveEvent.InputTranscript("Now", isFinal = false))
        h.geminiEvents.emit(GeminiLiveEvent.OutputTranscript("OK", isFinal = true))
        advanceUntilIdle()

        val turns = h.orchestrator.sessionSnapshot.value.transcripts
        assertEquals(4, turns.size)
        assertEquals(
            listOf("user" to "Open Settings", "agent" to "Done", "user" to "Now", "agent" to "OK"),
            turns.map { it.speaker to it.text }
        )
        assertTrue(turns[0].isFinal)
        assertTrue(turns[1].isFinal)
        assertFalse(turns[2].isFinal)
        assertTrue(turns[3].isFinal)
        assertEquals(listOf("Open Settings", "Done", "Now", "OK"), turns.map { it.text })
    }

    // ---- Transcript history is bounded to 60 entries (#6) ----

    @Test
    fun `transcript history is bounded to the most recent 60 entries`() = runTest {
        val h = harness()
        advanceUntilIdle()

        repeat(70) { i ->
            h.geminiEvents.emit(GeminiLiveEvent.OutputTranscript("t$i", isFinal = true))
        }
        advanceUntilIdle()

        val turns = h.orchestrator.sessionSnapshot.value.transcripts
        assertEquals(60, turns.size)
        assertEquals("t10", turns.first().text)
        assertEquals("t69", turns.last().text)
        assertTrue(turns.all { it.isFinal })
    }

    // ---- Overlay is not synced for every partial (#7) ----

    @Test
    fun `overlay is not updated for every partial transcript`() = runTest {
        val h = harness()
        advanceUntilIdle()

        repeat(25) { h.geminiEvents.emit(GeminiLiveEvent.InputTranscript("token$it", isFinal = false)) }
        advanceUntilIdle()
        // Rate-limited: far fewer overlay updates than partial events (unthrottled impl
        // would call updateState ~26 times).
        verify(atMost = 4) {
            h.overlayController.updateState(any(), any(), any(), any(), any(), any(), any())
        }

        // A final transcript is material and must sync (not throttled away), carrying
        // the final text to the floating overlay.
        h.geminiEvents.emit(GeminiLiveEvent.InputTranscript("final", isFinal = true))
        advanceUntilIdle()
        verify {
            h.overlayController.updateState(
                state = any(),
                task = any(),
                action = any(),
                transcript = "final",
                isMuted = any(),
                pendingApproval = any(),
                errorText = any()
            )
        }
    }

    // ---- Critical state changes are immediate (#8) ----

    @Test
    fun `critical error updates state immediately without throttling`() = runTest {
        val h = harness()
        advanceUntilIdle()
        assertEquals(null, h.orchestrator.sessionSnapshot.value.lastError)

        h.geminiEvents.emit(GeminiLiveEvent.Error("boom", fatal = false))
        advanceUntilIdle()
        assertEquals("boom", h.orchestrator.sessionSnapshot.value.lastError)
    }

    // ---- Mic telemetry decoupled from session state (#3) ----

    @Test
    fun `mic telemetry does not alter session snapshot`() = runTest {
        val h = harness()
        advanceUntilIdle()
        val before = h.orchestrator.sessionSnapshot.value

        repeat(50) {
            h.micSource.value = 0.5f + it * 0.001f
            advanceUntilIdle()
        }
        assertEquals(before, h.orchestrator.sessionSnapshot.value)
    }

    @Test
    fun `mic level telemetry is throttled well below capture rate`() = runTest {
        val h = harness()
        advanceUntilIdle()

        var emissions = 0
        val collector = launch { h.orchestrator.micLevel.collect { emissions++ } }
        advanceUntilIdle()
        val initial = emissions

        // Emit a burst faster than the 100 ms UI gate; throttling must coalesce it.
        repeat(50) {
            h.micSource.value = 0.5f + it * 0.001f
            advanceUntilIdle()
        }

        // A broken (unthrottled) impl would emit ~50 extra times; the 100 ms UI gate
        // allows only a handful even under scheduling jitter.
        assertTrue("mic telemetry should be throttled, got $emissions emissions", emissions - initial <= 6)
        collector.cancel()
    }

    // ---- Stopping capture resets the displayed level (#4) ----

    @Test
    fun `stopping capture resets microphone visualization to zero`() = runTest {
        val h = harness()
        advanceUntilIdle()

        h.micSource.value = 0.9f
        advanceUntilIdle()
        assertTrue(h.orchestrator.micLevel.value > 0f)

        h.isCapturing.value = false
        advanceUntilIdle()
        assertEquals(0f, h.orchestrator.micLevel.value, 0.0001f)
    }
}
