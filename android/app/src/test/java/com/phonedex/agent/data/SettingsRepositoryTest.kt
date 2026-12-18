package com.phonedex.agent.data

import android.app.Application
import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.test.core.app.ApplicationProvider
import com.phonedex.agent.core.SecurityPolicyConfigDto
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class SettingsRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var scope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var repository: SettingsRepository
    private lateinit var keyStore: FakeApiKeyStore

    private class FakeApiKeyStore(
        override val isAvailable: Boolean = true,
        override val errorMessage: String? = null
    ) : ApiKeyStore {
        var stored: String = ""
        override fun load(): String = stored
        override fun save(key: String): Boolean {
            if (!isAvailable) return false
            stored = key
            return true
        }
    }

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val file = File(tempFolder.newFolder("datastore"), "settings.preferences_pb")
        dataStore = PreferenceDataStoreFactory.create(scope = scope) { file }
        keyStore = FakeApiKeyStore()
        repository = SettingsRepository(context, dataStore, keyStore)
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun `defaults match production configuration`() = runBlocking {
        val gemini = withTimeout(5_000) { repository.geminiSettings.first() }
        assertEquals("gemini-live-1", gemini.model)
        assertEquals("Fola", gemini.voiceName)
        assertEquals("LOW", gemini.thinkingLevel)
        assertTrue(gemini.sendVisualFrames)
        assertEquals(800, gemini.visualFrameIntervalMs)
        assertEquals("", gemini.customSystemPrompt)

        val wake = withTimeout(5_000) { repository.wakeWordSettings.first() }
        assertTrue(wake.enabled)
        assertEquals("Hey Phone", wake.phrase)
        assertEquals(1.5f, wake.sensitivityScore, 0.0001f)
        assertEquals(0.25f, wake.triggerThreshold, 0.0001f)
        assertTrue(wake.pushToTalkFallback)

        val agent = withTimeout(5_000) { repository.agentSettings.first() }
        assertTrue(agent.autoScreenshotOnSparseTree)
        assertTrue(agent.enableOverlayAnnotations)
        assertTrue(agent.enableFloatingCapsule)
        assertEquals(45, agent.maxElementsInSummary)
        assertEquals(250, agent.actionVerifyDelayMs)

        val policy = withTimeout(5_000) { repository.securityPolicy.first() }
        assertTrue(policy.requireConfirmMessages)
        assertTrue(policy.requireConfirmDeletes)
        assertTrue(policy.requireConfirmSharing)
        assertTrue(policy.requireConfirmCalls)
        assertTrue(policy.allowDndWithoutConfirm)
        assertTrue(policy.enforceImmutableSafetyBans)
    }

    @Test
    fun `gemini and wake word settings persist and stay independent`() = runBlocking {
        val gemini = GeminiSettings(
            model = "gemini-4-live",
            voiceName = "Puck",
            thinkingLevel = "HIGH",
            sendVisualFrames = false,
            visualFrameIntervalMs = 1500,
            customSystemPrompt = "Answer in one sentence"
        )
        val wake = WakeWordSettings(
            enabled = false,
            phrase = "Hey Dex",
            sensitivityScore = 2.25f,
            triggerThreshold = 0.4f,
            pushToTalkFallback = false
        )
        repository.updateGeminiSettings(gemini)
        repository.updateWakeWordSettings(wake)

        assertEquals(gemini, withTimeout(5_000) { repository.geminiSettings.first() })
        assertEquals(wake, withTimeout(5_000) { repository.wakeWordSettings.first() })
    }

    @Test
    fun `agent settings persist all fields`() = runBlocking {
        val agent = AgentSettings(
            autoScreenshotOnSparseTree = false,
            enableOverlayAnnotations = false,
            enableFloatingCapsule = false,
            maxElementsInSummary = 80,
            actionVerifyDelayMs = 600
        )
        repository.updateAgentSettings(agent)
        assertEquals(agent, withTimeout(5_000) { repository.agentSettings.first() })
    }

    @Test
    fun `security policy persists confirmations but always enforces immutable bans`() = runBlocking {
        repository.updateSecurityPolicy(
            SecurityPolicyConfigDto(
                requireConfirmMessages = false,
                requireConfirmDeletes = false,
                requireConfirmSharing = false,
                requireConfirmCalls = false,
                allowDndWithoutConfirm = false,
                enforceImmutableSafetyBans = false
            )
        )
        val loaded = withTimeout(5_000) { repository.securityPolicy.first() }
        assertFalse(loaded.requireConfirmMessages)
        assertFalse(loaded.requireConfirmDeletes)
        assertFalse(loaded.requireConfirmSharing)
        assertFalse(loaded.requireConfirmCalls)
        assertFalse(loaded.allowDndWithoutConfirm)
        assertTrue(loaded.enforceImmutableSafetyBans)
    }

    @Test
    fun `api key is trimmed and exposed through state flow`() {
        assertEquals("", repository.apiKey.value)
        assertTrue(repository.setApiKey("  test-key-123  "))
        assertEquals("test-key-123", repository.apiKey.value)
        assertEquals("test-key-123", keyStore.stored)
        assertTrue(repository.setApiKey("   "))
        assertEquals("", repository.apiKey.value)
        assertEquals("", keyStore.stored)
    }

    @Test
    fun `unavailable encrypted storage fails closed and never stores plaintext`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val failingStore = FakeApiKeyStore(
            isAvailable = false,
            errorMessage = "Encrypted credential storage could not be initialized."
        )
        val repo = SettingsRepository(context, dataStore, failingStore)

        assertFalse(repo.setApiKey("secret-key"))
        assertEquals("", repo.apiKey.value)
        assertEquals("", failingStore.stored)
        assertEquals(
            "Encrypted credential storage could not be initialized.",
            repo.credentialStorageError.value
        )
    }
}
