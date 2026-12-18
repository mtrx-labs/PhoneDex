package com.phonedex.agent.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.phonedex.agent.core.SecurityPolicyConfigDto
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

data class GeminiSettings(
    val model: String = "gemini-live-1",
    val voiceName: String = "Fola",
    val thinkingLevel: String = "LOW",
    val sendVisualFrames: Boolean = true,
    val visualFrameIntervalMs: Int = 800,
    val customSystemPrompt: String = ""
)

data class WakeWordSettings(
    val enabled: Boolean = true,
    val phrase: String = "Hey Phone",
    val sensitivityScore: Float = 1.5f,
    val triggerThreshold: Float = 0.25f,
    val pushToTalkFallback: Boolean = true
)

data class AgentSettings(
    val autoScreenshotOnSparseTree: Boolean = true,
    val enableOverlayAnnotations: Boolean = true,
    val enableFloatingCapsule: Boolean = true,
    val maxElementsInSummary: Int = 45,
    val actionVerifyDelayMs: Int = 250
)

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val dataStore: DataStore<Preferences>,
    private val apiKeyStore: ApiKeyStore
) {
    constructor(
        context: Context,
        dataStore: DataStore<Preferences>
    ) : this(context, dataStore, AndroidApiKeyStore(context))

    private val _apiKey = MutableStateFlow(apiKeyStore.load())
    val apiKey: StateFlow<String> = _apiKey.asStateFlow()

    private val _credentialStorageError = MutableStateFlow(apiKeyStore.errorMessage)
    val credentialStorageError: StateFlow<String?> = _credentialStorageError.asStateFlow()

    /**
     * Saves the API key to encrypted storage only. Never falls back to plaintext storage.
     * Returns false and exposes an error if secure storage is unavailable.
     */
    fun setApiKey(key: String): Boolean {
        val trimmed = key.trim()
        if (!apiKeyStore.isAvailable) {
            _credentialStorageError.value = apiKeyStore.errorMessage
                ?: "Encrypted credential storage is unavailable; the API key was not stored."
            return false
        }
        val saved = if (trimmed.isEmpty()) apiKeyStore.save("") else apiKeyStore.save(trimmed)
        if (!saved) {
            _credentialStorageError.value = "Failed to save the Gemini API key to encrypted storage."
            return false
        }
        _credentialStorageError.value = null
        _apiKey.value = trimmed
        return true
    }

    val geminiSettings: Flow<GeminiSettings> = dataStore.data.map { prefs ->
        GeminiSettings(
            model = prefs[PREF_GEMINI_MODEL] ?: "gemini-live-1",
            voiceName = prefs[PREF_GEMINI_VOICE] ?: "Fola",
            thinkingLevel = prefs[PREF_THINKING_LEVEL] ?: "LOW",
            sendVisualFrames = prefs[PREF_SEND_VISUAL_FRAMES] ?: true,
            visualFrameIntervalMs = prefs[PREF_VISUAL_FRAME_INTERVAL] ?: 800,
            customSystemPrompt = prefs[PREF_CUSTOM_SYSTEM_PROMPT] ?: ""
        )
    }

    val wakeWordSettings: Flow<WakeWordSettings> = dataStore.data.map { prefs ->
        WakeWordSettings(
            enabled = prefs[PREF_WAKE_ENABLED] ?: true,
            phrase = prefs[PREF_WAKE_PHRASE] ?: "Hey Phone",
            sensitivityScore = prefs[PREF_WAKE_SCORE] ?: 1.5f,
            triggerThreshold = prefs[PREF_WAKE_THRESHOLD] ?: 0.25f,
            pushToTalkFallback = prefs[PREF_PTT_FALLBACK] ?: true
        )
    }

    val agentSettings: Flow<AgentSettings> = dataStore.data.map { prefs ->
        AgentSettings(
            autoScreenshotOnSparseTree = prefs[PREF_AUTO_SCREENSHOT] ?: true,
            enableOverlayAnnotations = prefs[PREF_OVERLAY_ANNOTATIONS] ?: true,
            enableFloatingCapsule = prefs[PREF_FLOATING_CAPSULE] ?: true,
            maxElementsInSummary = prefs[PREF_MAX_ELEMENTS] ?: 45,
            actionVerifyDelayMs = prefs[PREF_VERIFY_DELAY] ?: 250
        )
    }

    val securityPolicy: Flow<SecurityPolicyConfigDto> = dataStore.data.map { prefs ->
        SecurityPolicyConfigDto(
            requireConfirmMessages = prefs[PREF_CONFIRM_MESSAGES] ?: true,
            requireConfirmDeletes = prefs[PREF_CONFIRM_DELETES] ?: true,
            requireConfirmSharing = prefs[PREF_CONFIRM_SHARING] ?: true,
            requireConfirmCalls = prefs[PREF_CONFIRM_CALLS] ?: true,
            allowDndWithoutConfirm = prefs[PREF_ALLOW_DND] ?: true,
            enforceImmutableSafetyBans = true
        )
    }

    suspend fun updateGeminiSettings(settings: GeminiSettings) {
        dataStore.edit { prefs ->
            prefs[PREF_GEMINI_MODEL] = settings.model
            prefs[PREF_GEMINI_VOICE] = settings.voiceName
            prefs[PREF_THINKING_LEVEL] = settings.thinkingLevel
            prefs[PREF_SEND_VISUAL_FRAMES] = settings.sendVisualFrames
            prefs[PREF_VISUAL_FRAME_INTERVAL] = settings.visualFrameIntervalMs
            prefs[PREF_CUSTOM_SYSTEM_PROMPT] = settings.customSystemPrompt
        }
    }

    suspend fun updateWakeWordSettings(settings: WakeWordSettings) {
        dataStore.edit { prefs ->
            prefs[PREF_WAKE_ENABLED] = settings.enabled
            prefs[PREF_WAKE_PHRASE] = settings.phrase
            prefs[PREF_WAKE_SCORE] = settings.sensitivityScore
            prefs[PREF_WAKE_THRESHOLD] = settings.triggerThreshold
            prefs[PREF_PTT_FALLBACK] = settings.pushToTalkFallback
        }
    }

    suspend fun updateAgentSettings(settings: AgentSettings) {
        dataStore.edit { prefs ->
            prefs[PREF_AUTO_SCREENSHOT] = settings.autoScreenshotOnSparseTree
            prefs[PREF_OVERLAY_ANNOTATIONS] = settings.enableOverlayAnnotations
            prefs[PREF_FLOATING_CAPSULE] = settings.enableFloatingCapsule
            prefs[PREF_MAX_ELEMENTS] = settings.maxElementsInSummary
            prefs[PREF_VERIFY_DELAY] = settings.actionVerifyDelayMs
        }
    }

    suspend fun updateSecurityPolicy(policy: SecurityPolicyConfigDto) {
        dataStore.edit { prefs ->
            prefs[PREF_CONFIRM_MESSAGES] = policy.requireConfirmMessages
            prefs[PREF_CONFIRM_DELETES] = policy.requireConfirmDeletes
            prefs[PREF_CONFIRM_SHARING] = policy.requireConfirmSharing
            prefs[PREF_CONFIRM_CALLS] = policy.requireConfirmCalls
            prefs[PREF_ALLOW_DND] = policy.allowDndWithoutConfirm
        }
    }

    companion object {
        private val PREF_GEMINI_MODEL = stringPreferencesKey("gemini_model")
        private val PREF_GEMINI_VOICE = stringPreferencesKey("gemini_voice")
        private val PREF_THINKING_LEVEL = stringPreferencesKey("thinking_level")
        private val PREF_SEND_VISUAL_FRAMES = booleanPreferencesKey("send_visual_frames")
        private val PREF_VISUAL_FRAME_INTERVAL = intPreferencesKey("visual_frame_interval_ms")
        private val PREF_CUSTOM_SYSTEM_PROMPT = stringPreferencesKey("custom_system_prompt")

        private val PREF_WAKE_ENABLED = booleanPreferencesKey("wake_enabled")
        private val PREF_WAKE_PHRASE = stringPreferencesKey("wake_phrase")
        private val PREF_WAKE_SCORE = floatPreferencesKey("wake_score")
        private val PREF_WAKE_THRESHOLD = floatPreferencesKey("wake_threshold")
        private val PREF_PTT_FALLBACK = booleanPreferencesKey("ptt_fallback")

        private val PREF_AUTO_SCREENSHOT = booleanPreferencesKey("auto_screenshot")
        private val PREF_OVERLAY_ANNOTATIONS = booleanPreferencesKey("overlay_annotations")
        private val PREF_FLOATING_CAPSULE = booleanPreferencesKey("floating_capsule")
        private val PREF_MAX_ELEMENTS = intPreferencesKey("max_elements")
        private val PREF_VERIFY_DELAY = intPreferencesKey("verify_delay")

        private val PREF_CONFIRM_MESSAGES = booleanPreferencesKey("confirm_messages")
        private val PREF_CONFIRM_DELETES = booleanPreferencesKey("confirm_deletes")
        private val PREF_CONFIRM_SHARING = booleanPreferencesKey("confirm_sharing")
        private val PREF_CONFIRM_CALLS = booleanPreferencesKey("confirm_calls")
        private val PREF_ALLOW_DND = booleanPreferencesKey("allow_dnd")
    }
}
