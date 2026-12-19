package com.phonedex.agent.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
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
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class MainUiState(
    val session: LiveSessionSnapshot = LiveSessionSnapshot(),
    val overlay: OverlayUiModel = OverlayUiModel(),
    val capabilities: CapabilitySnapshot = CapabilitySnapshot(
        accessibilityEnabled = false,
        overlayGranted = false,
        micGranted = false,
        contactsGranted = false,
        dndPolicyGranted = false,
        notificationsGranted = true,
        mediaProjectionActive = false
    ),
    val apiKey: String = "",
    val geminiSettings: GeminiSettings = GeminiSettings(),
    val wakeWordSettings: WakeWordSettings = WakeWordSettings(),
    val agentSettings: AgentSettings = AgentSettings(),
    val securityPolicy: SecurityPolicyConfigDto = SecurityPolicyConfigDto(),
    val savedConversations: List<ConversationTurnEntity> = emptyList(),
    val savedExecutions: List<ExecutionRecordEntity> = emptyList(),
    val credentialStorageError: String? = null
)

@HiltViewModel
class MainViewModel @Inject constructor(
    private val orchestrator: AgentOrchestrator,
    private val overlayController: FloatingOverlayController,
    private val permissionManager: PermissionManager,
    private val settingsRepository: SettingsRepository,
    private val historyRepository: HistoryRepository
) : ViewModel() {

    private val _capabilities = MutableStateFlow(permissionManager.snapshot())

    /**
     * Dedicated microphone level telemetry stream, intentionally NOT combined into [uiState]
     * so high-frequency audio updates only recompose the microphone telemetry composable.
     */
    val micLevel: StateFlow<Float> = orchestrator.micLevel

    private val settingsFlow = combine(
        combine(
            settingsRepository.apiKey,
            settingsRepository.geminiSettings,
            settingsRepository.wakeWordSettings
        ) { key, gem, wake -> Triple(key, gem, wake) },
        combine(
            settingsRepository.agentSettings,
            settingsRepository.securityPolicy,
            settingsRepository.credentialStorageError
        ) { agent, sec, credErr -> Triple(agent, sec, credErr) }
    ) { (key, gem, wake), (agent, sec, credErr) ->
        SettingsBundle(key, gem, wake, agent, sec, credErr)
    }

    val uiState: StateFlow<MainUiState> = combine(
        orchestrator.sessionSnapshot,
        overlayController.uiModel,
        _capabilities,
        settingsFlow,
        combine(historyRepository.conversations, historyRepository.executions) { c, e -> c to e }
    ) { session, overlay, caps, settings, history ->
        MainUiState(
            session = session,
            overlay = overlay,
            capabilities = caps,
            apiKey = settings.apiKey,
            geminiSettings = settings.gemini,
            wakeWordSettings = settings.wake,
            agentSettings = settings.agent,
            securityPolicy = settings.security,
            savedConversations = history.first,
            savedExecutions = history.second,
            credentialStorageError = settings.credentialError
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = MainUiState(capabilities = permissionManager.snapshot())
    )

    fun refreshCapabilities() {
        _capabilities.value = permissionManager.snapshot()
        orchestrator.onCapabilitiesChanged()
    }

    fun setAppInForeground(inForeground: Boolean) {
        overlayController.setAppInForeground(inForeground)
    }

    fun startLiveSession(withVoice: Boolean = true) = orchestrator.startLiveSession(withVoice)
    fun submitTextInstruction(text: String) = orchestrator.submitTextInstruction(text)
    fun startWakeWordListener() = orchestrator.startWakeWordListener()
    fun stopWakeWordListener() = orchestrator.stopWakeWordListener()
    fun pauseSession() = orchestrator.pauseSession()
    fun resumeSession() = orchestrator.resumeSession()
    fun toggleMute() = orchestrator.toggleMute()
    fun interruptTask() = orchestrator.interruptCurrentTask()
    fun stopSession() = orchestrator.stopSession()
    fun respondApproval(requestId: String, approved: Boolean) =
        orchestrator.respondToApproval(requestId, approved)
    fun answerClarification(option: String) = orchestrator.answerClarification(option)

    fun openAccessibilitySettings() = permissionManager.openAccessibilitySettings()
    fun openOverlaySettings() = permissionManager.openOverlaySettings()
    fun openDndPolicySettings() = permissionManager.openDndPolicySettings()
    fun requestMediaProjection() = permissionManager.launchMediaProjectionPrompt()

    fun saveApiKey(key: String): Boolean = settingsRepository.setApiKey(key)
    fun updateGeminiSettings(s: GeminiSettings) = viewModelScope.launch { settingsRepository.updateGeminiSettings(s) }
    fun updateWakeWordSettings(s: WakeWordSettings) = viewModelScope.launch { settingsRepository.updateWakeWordSettings(s) }
    fun updateAgentSettings(s: AgentSettings) = viewModelScope.launch { settingsRepository.updateAgentSettings(s) }
    fun updateSecurityPolicy(p: SecurityPolicyConfigDto) = viewModelScope.launch { settingsRepository.updateSecurityPolicy(p) }
    fun clearConversations() = viewModelScope.launch { historyRepository.clearConversations() }
    fun clearExecutions() = viewModelScope.launch { historyRepository.clearExecutions() }

    private data class SettingsBundle(
        val apiKey: String,
        val gemini: GeminiSettings,
        val wake: WakeWordSettings,
        val agent: AgentSettings,
        val security: SecurityPolicyConfigDto,
        val credentialError: String?
    )
}
