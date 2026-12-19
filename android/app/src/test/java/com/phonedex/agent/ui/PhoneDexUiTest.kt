package com.phonedex.agent.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.phonedex.agent.core.AuditEntryDto
import com.phonedex.agent.core.CapabilitySnapshot
import com.phonedex.agent.core.ConfirmationRequestDto
import com.phonedex.agent.gemini.ConnectionState
import com.phonedex.agent.service.LiveSessionSnapshot
import com.phonedex.agent.ui.components.InAppFloatingCapsule
import com.phonedex.agent.ui.screens.HomeScreen
import com.phonedex.agent.ui.screens.LiveSessionScreen
import com.phonedex.agent.ui.theme.PhoneDexTheme
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class PhoneDexUiTest {

    @get:Rule
    val compose = createComposeRule()

    private fun activeState() = MainUiState(
        session = LiveSessionSnapshot(
            sessionState = "listening",
            connectionState = ConnectionState.CONNECTED,
            currentInstruction = "Open WhatsApp",
            currentAction = "Opening WhatsApp",
            voiceInputEnabled = true
        ),
        capabilities = CapabilitySnapshot(
            accessibilityEnabled = true,
            overlayGranted = false,
            micGranted = true,
            contactsGranted = true,
            dndPolicyGranted = false,
            notificationsGranted = true,
            mediaProjectionActive = false
        )
    )

    @Test
    fun `home shows agent status readiness rows and start action`() {
        var starts = 0
        compose.setContent {
            PhoneDexTheme(darkTheme = true) {
                HomeScreen(
                    state = activeState(),
                    onOpenLive = {},
                    onStartLiveSession = { starts++ },
                    onOpenPermissions = {},
                    onOpenGeminiConfig = {},
                    onOpenSettings = {},
                    onOpenHistory = {}
                )
            }
        }
        compose.onNodeWithText("PhoneDex").assertIsDisplayed()
        compose.onAllNodesWithText("Opening WhatsApp").fetchSemanticsNodes().isNotEmpty().let(::assertTrue)
        compose.onNodeWithText("SYSTEM READINESS").assertExists()
        compose.onNodeWithText("System overlay").assertExists()
        compose.onNodeWithText("Start Session").performClick()
        assertEquals(1, starts)
    }

    @Test
    fun `live session approval gate shows action target preview and reports decisions`() {
        val decided = mutableListOf<Pair<String, Boolean>>()
        var interrupts = 0
        val request = ConfirmationRequestDto(
            requestId = "req-1",
            actionName = "send_message",
            actionSummary = "Send message to Rahul",
            riskLevel = "high",
            targetApp = "com.whatsapp",
            recipient = "Rahul",
            messagePreview = "Running late, be there in 10",
            details = "Sending a message requires your confirmation."
        )
        val state = activeState().copy(
            session = activeState().session.copy(
                sessionState = "awaiting_approval",
                pendingApproval = request,
                recentAudits = listOf(
                    AuditEntryDto(
                        id = "a1",
                        timestamp = "12:00:01",
                        sessionId = "session-1",
                        category = "tap",
                        title = "Tapped Chats tab",
                        details = "Matched element",
                        success = true
                    )
                )
            )
        )
        compose.setContent {
            PhoneDexTheme(darkTheme = true) {
                LiveSessionScreen(
                    state = state,
                    micLevelFlow = MutableStateFlow(0f),
                    onStartLiveSession = {},
                    onStopSession = {},
                    onPauseSession = {},
                    onResumeSession = {},
                    onToggleMute = {},
                    onInterruptTask = { interrupts++ },
                    onToggleWakeWord = {},
                    onSendText = {},
                    onApprove = { id, approved -> decided.add(id to approved) },
                    onAnswerClarification = {},
                    onOpenPermissions = {},
                    onOpenGeminiConfig = {},
                    onExit = {}
                )
            }
        }
        compose.onNodeWithText("APPROVAL REQUIRED").assertExists()
        compose.onNodeWithText("Send message to Rahul").assertExists()
        compose.onNodeWithText("Recipient: Rahul  ·  App: com.whatsapp").assertExists()
        compose.onNodeWithText("Running late, be there in 10").assertExists()
        compose.onNodeWithText("WHY APPROVAL IS NEEDED").assertExists()
        compose.onNodeWithText("Tapped Chats tab").assertExists()
        compose.onNodeWithText("Approve").performClick()
        compose.onNodeWithText("Reject").performClick()
        compose.onNodeWithText("Interrupt").performClick()
        assertEquals(listOf("req-1" to true, "req-1" to false), decided)
        assertEquals(1, interrupts)
    }

    @Test
    fun `live capsule expands and exposes controls`() {
        var pauses = 0
        var stops = 0
        compose.setContent {
            PhoneDexTheme(darkTheme = true) {
                InAppFloatingCapsule(
                    sessionState = "executing",
                    currentTask = "Open WhatsApp",
                    currentAction = "Finding Rahul",
                    isMuted = false,
                    onPause = { pauses++ },
                    onResume = {},
                    onToggleMute = {},
                    onStop = { stops++ }
                )
            }
        }
        compose.onNodeWithText("Finding Rahul").assertExists()
        compose.onNodeWithText("Open WhatsApp").assertExists()
        compose.onNodeWithText("Finding Rahul").performClick()
        compose.onNodeWithText("Pause").assertExists()
        compose.onNodeWithText("Interrupt").assertExists()
        compose.onNodeWithText("Mute").assertExists()
        compose.onNodeWithText("Pause").performClick()
        compose.onNodeWithText("Stop").performClick()
        assertEquals(1, pauses)
        assertEquals(1, stops)
    }
}
