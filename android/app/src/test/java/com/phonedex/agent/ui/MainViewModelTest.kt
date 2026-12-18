package com.phonedex.agent.ui

import com.phonedex.agent.core.CapabilitySnapshot
import com.phonedex.agent.core.PermissionManager
import com.phonedex.agent.core.SecurityPolicyConfigDto
import com.phonedex.agent.data.AgentSettings
import com.phonedex.agent.data.GeminiSettings
import com.phonedex.agent.data.SettingsRepository
import com.phonedex.agent.data.WakeWordSettings
import com.phonedex.agent.data.local.ConversationTurnEntity
import com.phonedex.agent.data.local.ExecutionRecordEntity
import com.phonedex.agent.data.local.HistoryRepository
import com.phonedex.agent.overlay.FloatingOverlayController
import com.phonedex.agent.overlay.OverlayUiModel
import com.phonedex.agent.service.AgentOrchestrator
import com.phonedex.agent.service.LiveSessionSnapshot
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {

    private val dispatcher = UnconfinedTestDispatcher()

    private lateinit var orchestrator: AgentOrchestrator
    private lateinit var overlayController: FloatingOverlayController
    private lateinit var permissionManager: PermissionManager
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var historyRepository: HistoryRepository
    private lateinit var viewModel: MainViewModel

    private val sessionFlow = MutableStateFlow(
        LiveSessionSnapshot(sessionState = "listening", currentInstruction = "Open WhatsApp")
    )
    private val overlayFlow = MutableStateFlow(OverlayUiModel(visible = true, state = "listening"))
    private val apiKeyFlow = MutableStateFlow("test-key")
    private val geminiFlow = MutableStateFlow(GeminiSettings(model = "gemini-live-1"))
    private val wakeFlow = MutableStateFlow(WakeWordSettings(phrase = "Hey Phone"))
    private val agentFlow = MutableStateFlow(AgentSettings(maxElementsInSummary = 30))
    private val securityFlow = MutableStateFlow(SecurityPolicyConfigDto())
    private val credentialErrorFlow = MutableStateFlow<String?>(null)
    private val conversationsFlow = MutableStateFlow(listOf(ConversationTurnEntity(1, "s1", "user", "hello", 1L)))
    private val executionsFlow = MutableStateFlow(listOf(ExecutionRecordEntity("e1", "s1", "action", "Tap", "details", null, 1L, "allow", true, 1L)))
    private val capabilitiesFlow = CapabilitySnapshot(
        accessibilityEnabled = true,
        overlayGranted = true,
        micGranted = true,
        contactsGranted = false,
        dndPolicyGranted = false,
        notificationsGranted = true,
        mediaProjectionActive = true
    )
    // Dedicated microphone telemetry flow (kept out of MainUiState).
    private val micLevelFlow = MutableStateFlow(0f)

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        orchestrator = mockk(relaxed = true)
        overlayController = mockk(relaxed = true)
        permissionManager = mockk(relaxed = true)
        settingsRepository = mockk(relaxed = true)
        historyRepository = mockk(relaxed = true)

        every { orchestrator.sessionSnapshot } returns sessionFlow
        every { orchestrator.micLevel } returns micLevelFlow
        every { overlayController.uiModel } returns overlayFlow
        every { permissionManager.snapshot() } returns capabilitiesFlow
        every { settingsRepository.apiKey } returns apiKeyFlow
        every { settingsRepository.geminiSettings } returns geminiFlow
        every { settingsRepository.wakeWordSettings } returns wakeFlow
        every { settingsRepository.agentSettings } returns agentFlow
        every { settingsRepository.securityPolicy } returns securityFlow
        every { settingsRepository.credentialStorageError } returns credentialErrorFlow
        every { settingsRepository.setApiKey(any()) } returns true
        every { historyRepository.conversations } returns conversationsFlow
        every { historyRepository.executions } returns executionsFlow
        coEvery { settingsRepository.updateGeminiSettings(any()) } just Runs
        coEvery { settingsRepository.updateWakeWordSettings(any()) } just Runs
        coEvery { settingsRepository.updateAgentSettings(any()) } just Runs
        coEvery { settingsRepository.updateSecurityPolicy(any()) } just Runs
        coEvery { historyRepository.clearConversations() } just Runs
        coEvery { historyRepository.clearExecutions() } just Runs

        viewModel = MainViewModel(
            orchestrator = orchestrator,
            overlayController = overlayController,
            permissionManager = permissionManager,
            settingsRepository = settingsRepository,
            historyRepository = historyRepository
        )
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `ui state combines session overlay capabilities settings and history`() = runTest(dispatcher) {
        val collector = backgroundScope.launch { viewModel.uiState.collect { } }
        advanceUntilIdle()

        val state = viewModel.uiState.value
        assertEquals("listening", state.session.sessionState)
        assertEquals("Open WhatsApp", state.session.currentInstruction)
        assertTrue(state.overlay.visible)
        assertTrue(state.capabilities.accessibilityEnabled)
        assertEquals("test-key", state.apiKey)
        assertEquals("gemini-live-1", state.geminiSettings.model)
        assertEquals("Hey Phone", state.wakeWordSettings.phrase)
        assertEquals(30, state.agentSettings.maxElementsInSummary)
        assertTrue(state.securityPolicy.enforceImmutableSafetyBans)
        assertEquals(1, state.savedConversations.size)
        assertEquals(1, state.savedExecutions.size)

        sessionFlow.value = LiveSessionSnapshot(sessionState = "paused", pendingApproval = null)
        geminiFlow.value = GeminiSettings(model = "gemini-4-live")
        advanceUntilIdle()
        assertEquals("paused", viewModel.uiState.value.session.sessionState)
        assertEquals("gemini-4-live", viewModel.uiState.value.geminiSettings.model)
        assertNull(viewModel.uiState.value.session.currentInstruction)

        collector.cancel()
    }

    @Test
    fun `refresh capabilities reads a fresh permission snapshot`() = runTest(dispatcher) {
        val collector = backgroundScope.launch { viewModel.uiState.collect { } }
        advanceUntilIdle()
        val refreshed = capabilitiesFlow.copy(contactsGranted = true, micGranted = false)
        every { permissionManager.snapshot() } returns refreshed

        viewModel.refreshCapabilities()
        advanceUntilIdle()

        assertTrue(viewModel.uiState.value.capabilities.contactsGranted)
        assertTrue(!viewModel.uiState.value.capabilities.micGranted)
        collector.cancel()
    }

    @Test
    fun `session controls delegate to orchestrator`() {
        viewModel.startLiveSession()
        verify { orchestrator.startLiveSession(true) }
        viewModel.startLiveSession(false)
        verify { orchestrator.startLiveSession(false) }
        viewModel.submitTextInstruction("Open Settings")
        verify { orchestrator.submitTextInstruction("Open Settings") }
        viewModel.startWakeWordListener()
        verify { orchestrator.startWakeWordListener() }
        viewModel.stopWakeWordListener()
        verify { orchestrator.stopWakeWordListener() }
        viewModel.pauseSession()
        verify { orchestrator.pauseSession() }
        viewModel.resumeSession()
        verify { orchestrator.resumeSession() }
        viewModel.toggleMute()
        verify { orchestrator.toggleMute() }
        viewModel.interruptTask()
        verify { orchestrator.interruptCurrentTask() }
        viewModel.stopSession()
        verify { orchestrator.stopSession() }
        viewModel.respondApproval("req-1", true)
        verify { orchestrator.respondToApproval("req-1", true) }
        viewModel.answerClarification("Rahul")
        verify { orchestrator.answerClarification("Rahul") }
    }

    @Test
    fun `permission helpers delegate to permission manager`() {
        viewModel.openAccessibilitySettings()
        verify { permissionManager.openAccessibilitySettings() }
        viewModel.openOverlaySettings()
        verify { permissionManager.openOverlaySettings() }
        viewModel.openDndPolicySettings()
        verify { permissionManager.openDndPolicySettings() }
        viewModel.requestMediaProjection()
        verify { permissionManager.launchMediaProjectionPrompt() }
    }

    @Test
    fun `settings mutations persist through repository`() = runTest(dispatcher) {
        val gemini = GeminiSettings(model = "gemini-4-live", voiceName = "Puck")
        val wake = WakeWordSettings(enabled = false, phrase = "Hey Dex")
        val agent = AgentSettings(maxElementsInSummary = 60)
        val policy = SecurityPolicyConfigDto(requireConfirmMessages = false)

        viewModel.saveApiKey(" new-key ")
        verify { settingsRepository.setApiKey(" new-key ") }
        viewModel.updateGeminiSettings(gemini)
        viewModel.updateWakeWordSettings(wake)
        viewModel.updateAgentSettings(agent)
        viewModel.updateSecurityPolicy(policy)
        advanceUntilIdle()

        coVerify { settingsRepository.updateGeminiSettings(gemini) }
        coVerify { settingsRepository.updateWakeWordSettings(wake) }
        coVerify { settingsRepository.updateAgentSettings(agent) }
        coVerify { settingsRepository.updateSecurityPolicy(policy) }
    }

    @Test
    fun `history clear actions delegate to repository`() = runTest(dispatcher) {
        viewModel.clearConversations()
        viewModel.clearExecutions()
        advanceUntilIdle()
        coVerify { historyRepository.clearConversations() }
        coVerify { historyRepository.clearExecutions() }
    }

    // ---- Microphone telemetry decoupled from MainUiState (#1) ----

    @Test
    fun `mic level changes do not emit new MainUiState`() = runTest(dispatcher) {
        backgroundScope.launch { viewModel.uiState.collect { } }
        advanceUntilIdle()
        val before = viewModel.uiState.value

        // Push many mic levels; none may produce a new MainUiState.
        repeat(50) { micLevelFlow.value = it.toFloat() / 100f }
        advanceUntilIdle()

        assertEquals(before, viewModel.uiState.value)
        // The dedicated flow itself reflects the value.
        assertEquals(0.49f, viewModel.micLevel.value, 0.001f)
    }

    @Test
    fun `mic level is exposed separately and is not part of ui state`() = runTest(dispatcher) {
        backgroundScope.launch { viewModel.uiState.collect { } }
        advanceUntilIdle()
        micLevelFlow.value = 0.75f
        advanceUntilIdle()
        assertEquals(0.75f, viewModel.micLevel.value, 0.001f)
        // micLevel is not a member of LiveSessionSnapshot (asserted at compile time via
        // the data class definition); the UI state must not carry it either.
        assertFalse(viewModel.uiState.value.session.toString().contains("micLevel"))
    }

    // ---- Critical session state changes remain immediate (#8) ----

    @Test
    fun `critical session error updates ui state immediately`() = runTest(dispatcher) {
        backgroundScope.launch { viewModel.uiState.collect { } }
        advanceUntilIdle()

        sessionFlow.value = LiveSessionSnapshot(sessionState = "error", lastError = "boom")
        advanceUntilIdle()

        assertEquals("error", viewModel.uiState.value.session.sessionState)
        assertEquals("boom", viewModel.uiState.value.session.lastError)
    }
}
