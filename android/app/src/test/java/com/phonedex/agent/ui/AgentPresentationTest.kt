package com.phonedex.agent.ui

import com.phonedex.agent.core.CompactElementDto
import com.phonedex.agent.core.ConfirmationRequestDto
import com.phonedex.agent.core.PlanStepDto
import com.phonedex.agent.core.ScreenContextSummaryDto
import com.phonedex.agent.core.TaskPlanDto
import com.phonedex.agent.data.local.ConversationTurnEntity
import com.phonedex.agent.data.local.ExecutionRecordEntity
import com.phonedex.agent.gemini.ConnectionState
import com.phonedex.agent.service.LiveSessionSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPresentationTest {

    @Test
    fun `phase derivation covers approval pause error reconnect and active states`() {
        val approval = ConfirmationRequestDto(
            requestId = "r1",
            actionName = "send_message",
            actionSummary = "Send message",
            riskLevel = "high",
            details = "policy"
        )
        assertEquals(
            LivePhase.Reconnecting,
            deriveLivePhase(LiveSessionSnapshot(connectionState = ConnectionState.RECONNECTING))
        )
        assertEquals(
            LivePhase.Error,
            deriveLivePhase(LiveSessionSnapshot(connectionState = ConnectionState.ERROR))
        )
        assertEquals(
            LivePhase.AwaitingApproval,
            deriveLivePhase(LiveSessionSnapshot(sessionState = "awaiting_approval", pendingApproval = approval))
        )
        assertEquals(LivePhase.Paused, deriveLivePhase(LiveSessionSnapshot(sessionState = "paused")))
        assertEquals(LivePhase.Completed, deriveLivePhase(LiveSessionSnapshot(sessionState = "completed")))
        assertEquals(LivePhase.Listening, deriveLivePhase(LiveSessionSnapshot(sessionState = "listening")))
        assertEquals(LivePhase.Listening, deriveLivePhase(LiveSessionSnapshot(wakeWordActive = true)))
        assertEquals(
            LivePhase.ObservingScreen,
            deriveLivePhase(LiveSessionSnapshot(sessionState = "thinking", currentAction = "Observe screen"))
        )
        assertEquals(
            LivePhase.Verifying,
            deriveLivePhase(LiveSessionSnapshot(sessionState = "executing", currentAction = "Verify result"))
        )
        assertEquals(
            LivePhase.Executing,
            deriveLivePhase(LiveSessionSnapshot(sessionState = "executing", currentAction = "Tap Send"))
        )
    }

    @Test
    fun `readiness keeps missing setup visible and marks optional items`() {
        val items = deriveReadiness(
            apiKeyConfigured = false,
            accessibilityEnabled = false,
            micGranted = false,
            mediaProjectionActive = false,
            overlayGranted = false,
            wakeWordEnabled = false,
            wakeModelReady = false,
            wakeWordActive = false
        )
        assertEquals(6, items.size)
        assertEquals(ReadinessState.NeedsAttention, items.first { it.id == "gemini" }.state)
        assertEquals(ReadinessState.NeedsAttention, items.first { it.id == "accessibility" }.state)
        assertEquals(ReadinessState.NeedsAttention, items.first { it.id == "overlay" }.state)
        assertEquals(ReadinessState.Optional, items.first { it.id == "screen_capture" }.state)
        assertEquals(ReadinessState.Optional, items.first { it.id == "wake_word" }.state)
        assertTrue(items.all { it.actionLabel != null })
    }

    @Test
    fun `agent activity reports connection mic perception and current task`() {
        val session = LiveSessionSnapshot(
            sessionState = "executing",
            connectionState = ConnectionState.CONNECTED,
            currentInstruction = "Send a message to Rahul",
            currentAction = "Composing message",
            voiceInputEnabled = true,
            screenSummary = ScreenContextSummaryDto(
                screenVersion = 4,
                foregroundApp = "WhatsApp",
                dimensions = "1080x2400",
                keyboardVisible = true,
                dialogPresent = false,
                isLoading = false,
                sparseAccessibilityTree = false,
                recommendScreenshot = false,
                elements = listOf(
                    CompactElementDto("e1", "button", "Send", listOf(0, 0, 10, 10), "")
                )
            )
        )
        val items = deriveAgentActivity(session, accessibilityEnabled = true, micGranted = true)
        assertEquals("Executing", items.first { it.id == "agent" }.value)
        assertEquals("Connected", items.first { it.id == "gemini" }.value)
        assertEquals("Open · receiving voice", items.first { it.id == "mic" }.value)
        assertEquals("WhatsApp · 1 elements", items.first { it.id == "screen" }.value)
        assertEquals("WhatsApp", items.first { it.id == "foreground_app" }.value)
        assertEquals("Send a message to Rahul", items.first { it.id == "task" }.value)
    }

    @Test
    fun `conversation grouping and recent activity use stable session context`() {
        val turns = listOf(
            ConversationTurnEntity(1, "s1", "user", "Open WhatsApp", 100L),
            ConversationTurnEntity(2, "s1", "agent", "Opened WhatsApp", 200L),
            ConversationTurnEntity(3, "s2", "user", "Turn on DND", 300L)
        )
        val executions = listOf(
            ExecutionRecordEntity(
                id = "e1",
                sessionId = "s1",
                category = "app_launch",
                title = "Launch WhatsApp",
                details = "ok",
                foregroundApp = "WhatsApp",
                policyDecision = "allow",
                success = true,
                timestampMs = 150L,
                screenVersion = 2L
            )
        )
        val sessions = groupConversations(turns, executions)
        assertEquals(2, sessions.size)
        assertEquals("s2", sessions.first().sessionId)
        val s1 = sessions.first { it.sessionId == "s1" }
        assertEquals("Open WhatsApp", s1.title)
        assertEquals("Opened WhatsApp", s1.lastPreview)
        assertEquals("WhatsApp", s1.foregroundApp)

        val recent = deriveRecentActivity(executions, turns, limit = 10)
        assertNotNull(recent.firstOrNull { it.id == "exec-${executions.first().id}" })
        assertTrue(recent.any { it.isExecution && it.detail.contains("WhatsApp") && it.detail.contains("Success") })
    }

    @Test
    fun `execution duration is derived only when a session has multiple records`() {
        val record = ExecutionRecordEntity(
            id = "e1",
            sessionId = "s1",
            category = "tap",
            title = "Tap",
            details = "d",
            foregroundApp = null,
            screenVersion = 1L,
            policyDecision = null,
            success = true,
            timestampMs = 1000L
        )
        val later = record.copy(id = "e2", timestampMs = 4500L)
        assertNull(executionSessionDurationMs(listOf(record), "s1"))
        assertEquals(3500L, executionSessionDurationMs(listOf(record, later), "s1"))
        assertNull(executionSessionDurationMs(emptyList(), "s1"))
    }

    @Test
    fun `plan step active description resolves active step index`() {
        val plan = TaskPlanDto(
            taskId = "t1",
            goal = "Open WhatsApp",
            steps = listOf(
                PlanStepDto("s1", "Open app", "completed"),
                PlanStepDto("s2", "Find Rahul", "in_progress")
            ),
            activeStepIndex = 1
        )
        assertEquals(2, plan.steps.size)
        assertEquals("Find Rahul", plan.steps[1].description)
    }
}
