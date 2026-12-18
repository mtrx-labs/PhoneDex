package com.phonedex.agent.ui.screens

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.junit4.createComposeRule
import com.phonedex.agent.core.CapabilitySnapshot
import com.phonedex.agent.core.CompactElementDto
import com.phonedex.agent.core.ScreenContextSummaryDto
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.LiveAgentOrb
import com.phonedex.agent.service.LiveSessionSnapshot
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * UI regression tests: the home/live headers must not present the Rust perception
 * engine's screen observation revision as an application version, and the live orb
 * must keep reacting to microphone telemetry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UiRegressionTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun summary(version: Long, app: String, count: Int): ScreenContextSummaryDto =
        ScreenContextSummaryDto(
            screenVersion = version,
            foregroundApp = app,
            dimensions = "1080x2400",
            keyboardVisible = false,
            dialogPresent = false,
            isLoading = false,
            sparseAccessibilityTree = false,
            recommendScreenshot = false,
            elements = List(count) { i ->
                CompactElementDto(
                    id = "e$i",
                    role = "button",
                    label = "b$i",
                    bounds = listOf(0, 0, 10, 10),
                    flags = ""
                )
            }
        )

    private fun stateWith(summary: ScreenContextSummaryDto) = MainUiState(
        session = LiveSessionSnapshot(screenSummary = summary),
        capabilities = CapabilitySnapshot(
            accessibilityEnabled = true,
            overlayGranted = true,
            micGranted = true,
            contactsGranted = false,
            dndPolicyGranted = false,
            notificationsGranted = true,
            mediaProjectionActive = false
        ),
        apiKey = "test-key"
    )

    @Test
    fun live_header_shows_foreground_app_and_element_count_not_revision() {
        val summary = summary(version = 42L, app = "com.android.settings", count = 5)
        composeRule.setContent {
            LiveSessionScreen(
                state = stateWith(summary),
                micLevel = MutableStateFlow(0f),
                onStartLiveSession = {},
                onStopSession = {},
                onPauseSession = {},
                onResumeSession = {},
                onToggleMute = {},
                onToggleWakeWord = {},
                onSendText = {},
                onApprove = { _, _ -> },
                onAnswerClarification = {},
                onOpenPermissions = {},
                onOpenGeminiConfig = {}
            )
        }
        composeRule.onNodeWithText("com.android.settings • 5 nodes", substring = true).assertExists()
        // The perception revision must never be presented as an application version.
        composeRule.onAllNodesWithText("v42").assertCountEquals(0)
    }

    @Test
    fun home_header_shows_foreground_app_and_element_count_not_revision() {
        val summary = summary(version = 7L, app = "com.whatsapp", count = 12)
        composeRule.setContent {
            HomeScreen(
                state = stateWith(summary),
                micLevel = MutableStateFlow(0f),
                onOpenLive = {},
                onStartLiveSession = {},
                onOpenPermissions = {},
                onOpenGeminiConfig = {},
                onOpenSettings = {},
                onOpenHistory = {}
            )
        }
        composeRule.onNodeWithText("com.whatsapp • 12 elements", substring = true).assertExists()
        composeRule.onAllNodesWithText("v7").assertCountEquals(0)
    }

    @Test
    fun orb_reacts_to_mic_and_session_state_without_crashing() {
        val micFlow = MutableStateFlow(0f)
        val orbState = mutableStateOf("listening")
        composeRule.setContent {
            LiveAgentOrb(
                sessionState = orbState.value,
                micLevel = micFlow,
                isSpeaking = false,
                onPrimaryTap = {}
            )
        }
        composeRule.onNodeWithText("LISTENING").assertExists()

        // Session state change recomposes the orb label.
        composeRule.runOnIdle { orbState.value = "executing" }
        composeRule.onNodeWithText("EXECUTING").assertExists()

        // Microphone telemetry feeds the orb without recomposing it into an error.
        composeRule.runOnIdle {
            micFlow.value = 0.9f
            micFlow.value = 0.2f
        }
        composeRule.onNodeWithText("EXECUTING").assertExists()
    }
}
