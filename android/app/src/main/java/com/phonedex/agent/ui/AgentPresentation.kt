package com.phonedex.agent.ui

import com.phonedex.agent.data.local.ConversationTurnEntity
import com.phonedex.agent.data.local.ExecutionRecordEntity
import com.phonedex.agent.gemini.ConnectionState
import com.phonedex.agent.service.LiveSessionSnapshot

/** Presentation phases derived strictly from the existing session/overlay state. */
enum class LivePhase(val label: String, val shortLabel: String, val detail: String) {
    Idle("Idle", "IDLE", "No active session. Start one when you need the agent."),
    Listening("Listening", "LISTENING", "Microphone is open. Speak naturally or type an instruction."),
    Understanding("Understanding", "UNDERSTANDING", "Interpreting the request and current context."),
    ObservingScreen("Observing screen", "OBSERVING", "Reading the visible screen structure."),
    Planning("Planning", "PLANNING", "Building or revising the step-by-step task plan."),
    Executing("Executing", "EXECUTING", "Performing the current action on screen."),
    Verifying("Verifying", "VERIFYING", "Checking the result of the last action."),
    AwaitingApproval("Waiting for approval", "APPROVAL", "An action needs your explicit confirmation."),
    Paused("Paused", "PAUSED", "Session is paused. Resume to continue the task."),
    Completed("Completed", "COMPLETED", "The task finished successfully."),
    Error("Error", "ERROR", "Something interrupted the task. Review the message."),
    Reconnecting("Reconnecting", "RECONNECTING", "Re-establishing the Gemini Live connection."),
    Stopped("Stopped", "STOPPED", "Session has been stopped.")
}

enum class PhaseTone { Accent, Warning, Error, Success, Muted }

fun phaseTone(phase: LivePhase): PhaseTone = when (phase) {
    LivePhase.Listening,
    LivePhase.Understanding,
    LivePhase.ObservingScreen,
    LivePhase.Planning,
    LivePhase.Executing,
    LivePhase.Verifying -> PhaseTone.Accent
    LivePhase.AwaitingApproval -> PhaseTone.Warning
    LivePhase.Error -> PhaseTone.Error
    LivePhase.Completed -> PhaseTone.Success
    LivePhase.Idle,
    LivePhase.Paused,
    LivePhase.Reconnecting,
    LivePhase.Stopped -> PhaseTone.Muted
}

fun deriveLivePhase(session: LiveSessionSnapshot): LivePhase {
    val state = session.sessionState.lowercase()
    val action = session.currentAction.orEmpty().lowercase()
    val connection = session.connectionState

    if (connection == ConnectionState.RECONNECTING) return LivePhase.Reconnecting
    if (state == "error" || connection == ConnectionState.ERROR) return LivePhase.Error
    if (session.pendingApproval != null || state == "awaiting_approval") return LivePhase.AwaitingApproval
    if (state == "paused") return LivePhase.Paused
    if (state == "completed") return LivePhase.Completed
    if (state == "stopped") return LivePhase.Stopped
    if (state == "listening" || state == "wake_listening") return LivePhase.Listening
    if (state == "thinking") {
        if (action.containsAny("verif", "validate", "inspect result")) return LivePhase.Verifying
        if (action.containsAny("observe", "read screen", "capture screen", "screen snapshot", "inspect screen", "scan screen")) {
            return LivePhase.ObservingScreen
        }
        return if (session.currentPlan != null) LivePhase.Planning else LivePhase.Understanding
    }
    if (state == "executing") {
        val verifyingStep = session.currentPlan?.steps?.any {
            it.status.equals("verifying", ignoreCase = true)
        } == true
        if (action.containsAny("verif", "validate", "inspect result") || verifyingStep) {
            return LivePhase.Verifying
        }
        if (action.containsAny("observe", "read screen", "capture screen", "screen snapshot", "inspect screen", "scan screen")) {
            return LivePhase.ObservingScreen
        }
        return LivePhase.Executing
    }
    if (state == "idle" && session.wakeWordActive) return LivePhase.Listening
    return LivePhase.Idle
}

private fun String.containsAny(vararg needles: String): Boolean = needles.any { contains(it) }

fun phaseToneColor(tone: PhaseTone, theme: com.phonedex.agent.ui.theme.PhoneDexColorTokens) =
    when (tone) {
        PhaseTone.Accent -> theme.accent
        PhaseTone.Warning -> theme.warning
        PhaseTone.Error -> theme.error
        PhaseTone.Success -> theme.success
        PhaseTone.Muted -> theme.textMuted
    }

/** Readiness checklist shown on Home; never hides missing setup behind a collapsed summary. */
enum class ReadinessState { Ready, NeedsAttention, Optional }

enum class ReadinessTarget { GeminiConfig, Permissions, MediaProjection, Overlay, WakeWordConfig }

data class ReadinessItem(
    val id: String,
    val title: String,
    val detail: String,
    val state: ReadinessState,
    val actionLabel: String?,
    val target: ReadinessTarget
)

fun deriveReadiness(
    apiKeyConfigured: Boolean,
    accessibilityEnabled: Boolean,
    micGranted: Boolean,
    mediaProjectionActive: Boolean,
    overlayGranted: Boolean,
    wakeWordEnabled: Boolean,
    wakeModelReady: Boolean,
    wakeWordActive: Boolean
): List<ReadinessItem> = listOf(
    ReadinessItem(
        id = "gemini",
        title = "Gemini config",
        detail = if (apiKeyConfigured) "API key stored securely; model configured." else "API key required before live sessions can start.",
        state = if (apiKeyConfigured) ReadinessState.Ready else ReadinessState.NeedsAttention,
        actionLabel = if (apiKeyConfigured) "Configure" else "Set key",
        target = ReadinessTarget.GeminiConfig
    ),
    ReadinessItem(
        id = "accessibility",
        title = "Accessibility perception",
        detail = if (accessibilityEnabled) "Screen structure is readable and actions can be dispatched." else "Enable the PhoneDex accessibility service in system settings.",
        state = if (accessibilityEnabled) ReadinessState.Ready else ReadinessState.NeedsAttention,
        actionLabel = if (accessibilityEnabled) "Manage" else "Enable",
        target = ReadinessTarget.Permissions
    ),
    ReadinessItem(
        id = "mic",
        title = "Microphone",
        detail = if (micGranted) "Available for voice sessions and wake-word capture." else "Grant microphone permission for voice and wake-word input.",
        state = if (micGranted) ReadinessState.Ready else ReadinessState.NeedsAttention,
        actionLabel = if (micGranted) "Manage" else "Grant",
        target = ReadinessTarget.Permissions
    ),
    ReadinessItem(
        id = "screen_capture",
        title = "Screen capture",
        detail = if (mediaProjectionActive) "Visual frames are authorized for sparse screens." else "Optional visual frames are not authorized; accessibility tree only.",
        state = if (mediaProjectionActive) ReadinessState.Ready else ReadinessState.Optional,
        actionLabel = if (mediaProjectionActive) "Active" else "Authorize",
        target = ReadinessTarget.MediaProjection
    ),
    ReadinessItem(
        id = "overlay",
        title = "System overlay",
        detail = if (overlayGranted) "Floating activity capsule and annotations can appear over other apps." else "Grant overlay access for the floating capsule and action outlines.",
        state = if (overlayGranted) ReadinessState.Ready else ReadinessState.NeedsAttention,
        actionLabel = if (overlayGranted) "Manage" else "Grant",
        target = ReadinessTarget.Overlay
    ),
    ReadinessItem(
        id = "wake_word",
        title = "Wake word",
        detail = when {
            !wakeWordEnabled -> "Wake word is disabled; push-to-talk and text remain available."
            wakeWordActive -> "Listening locally for the configured trigger phrase."
            wakeModelReady -> "Model ready and waiting to listen."
            else -> "Wake word is enabled but the local model is not ready yet."
        },
        state = when {
            !wakeWordEnabled -> ReadinessState.Optional
            wakeModelReady || wakeWordActive -> ReadinessState.Ready
            else -> ReadinessState.NeedsAttention
        },
        actionLabel = if (wakeWordEnabled) "Configure" else "Enable",
        target = ReadinessTarget.WakeWordConfig
    )
)

data class AgentActivityItem(
    val id: String,
    val label: String,
    val value: String,
    val detail: String?,
    val tone: PhaseTone
)

/**
 * Compact activity timeline for Home: agent state, Gemini connection, mic, screen perception,
 * foreground app, and current task — all derived from the single session snapshot.
 */
fun deriveAgentActivity(
    session: LiveSessionSnapshot,
    accessibilityEnabled: Boolean,
    micGranted: Boolean
): List<AgentActivityItem> {
    val phase = deriveLivePhase(session)
    val connectionText = when (session.connectionState) {
        ConnectionState.CONNECTED -> "Connected"
        ConnectionState.CONNECTING -> "Connecting"
        ConnectionState.RECONNECTING -> "Reconnecting"
        ConnectionState.ERROR -> "Connection error"
        ConnectionState.DISCONNECTED -> "Not connected"
    }
    val connectionTone = when (session.connectionState) {
        ConnectionState.CONNECTED -> PhaseTone.Accent
        ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> PhaseTone.Warning
        ConnectionState.ERROR -> PhaseTone.Error
        ConnectionState.DISCONNECTED -> PhaseTone.Muted
    }
    val micText = when {
        !micGranted -> "Permission required"
        session.isMuted -> "Muted"
        session.isAgentSpeaking -> "Open · agent speaking"
        session.voiceInputEnabled -> "Open · receiving voice"
        session.wakeWordActive -> "Wake-word listening"
        else -> "Ready"
    }
    val micTone = when {
        !micGranted -> PhaseTone.Error
        session.isMuted -> PhaseTone.Muted
        session.isAgentSpeaking || session.voiceInputEnabled || session.wakeWordActive -> PhaseTone.Accent
        else -> PhaseTone.Muted
    }
    val summary = session.screenSummary
    val screenText = when {
        summary != null -> "${summary.foregroundApp} · ${summary.elements.size} elements"
        accessibilityEnabled -> "Accessibility active, awaiting snapshot"
        else -> "Service disabled"
    }
    val screenTone = when {
        summary != null -> PhaseTone.Accent
        accessibilityEnabled -> PhaseTone.Warning
        else -> PhaseTone.Error
    }
    val task = session.currentInstruction
        ?: session.currentPlan?.goal
        ?: session.currentAction
        ?: "No current task"

    return listOf(
        AgentActivityItem(
            id = "agent",
            label = "Agent",
            value = phase.label,
            detail = session.currentAction ?: session.currentPlan?.activeStepDescription(),
            tone = phaseTone(phase)
        ),
        AgentActivityItem(
            id = "gemini",
            label = "Gemini",
            value = connectionText,
            detail = if (session.connectionState == ConnectionState.CONNECTED) "Live session transport ready" else "Live transport state",
            tone = connectionTone
        ),
        AgentActivityItem(
            id = "mic",
            label = "Microphone",
            value = micText,
            detail = session.micOwner.takeIf { it.isNotBlank() && it != "NONE" }?.let { "Owner: $it" },
            tone = micTone
        ),
        AgentActivityItem(
            id = "screen",
            label = "Screen perception",
            value = screenText,
            detail = summary?.windowTitle ?: summary?.foregroundActivity,
            tone = screenTone
        ),
        AgentActivityItem(
            id = "foreground_app",
            label = "Foreground app",
            value = summary?.foregroundApp ?: "None observed yet",
            detail = summary?.recentDiffSummary,
            tone = if (summary != null) PhaseTone.Accent else PhaseTone.Muted
        ),
        AgentActivityItem(
            id = "task",
            label = "Current task",
            value = task,
            detail = session.currentPlan?.let { "Replans: ${it.replanCount}" },
            tone = if (session.currentInstruction != null || session.currentPlan != null) PhaseTone.Accent else PhaseTone.Muted
        )
    )
}

private fun com.phonedex.agent.core.TaskPlanDto.activeStepDescription(): String? {
    val idx = activeStepIndex
    if (idx != null && idx in steps.indices) return steps[idx].description
    return steps.firstOrNull { it.status == "in_progress" }?.description
}

enum class ExecutionOutcome(val label: String) {
    Success("Success"),
    Failed("Failed"),
    Unknown("Recorded")
}

fun executionOutcome(record: ExecutionRecordEntity): ExecutionOutcome = when (record.success) {
    true -> ExecutionOutcome.Success
    false -> ExecutionOutcome.Failed
    null -> ExecutionOutcome.Unknown
}

fun executionOutcomeTone(outcome: ExecutionOutcome): PhaseTone = when (outcome) {
    ExecutionOutcome.Success -> PhaseTone.Success
    ExecutionOutcome.Failed -> PhaseTone.Error
    ExecutionOutcome.Unknown -> PhaseTone.Muted
}

/** Span between first and last record in the same session, or null when not derivable. */
fun executionSessionDurationMs(records: List<ExecutionRecordEntity>, sessionId: String): Long? {
    if (sessionId.isBlank()) return null
    val stamps = records.filter { it.sessionId == sessionId }.map { it.timestampMs }
    if (stamps.size < 2) return null
    val span = (stamps.maxOrNull() ?: return null) - (stamps.minOrNull() ?: return null)
    return span.takeIf { it > 0L }
}

data class ConversationSessionItem(
    val sessionId: String,
    val title: String,
    val lastPreview: String,
    val lastTimestampMs: Long,
    val turnCount: Int,
    val foregroundApp: String?
)

fun groupConversations(
    turns: List<ConversationTurnEntity>,
    executions: List<ExecutionRecordEntity>
): List<ConversationSessionItem> {
    if (turns.isEmpty()) return emptyList()
    val appBySession = executions
        .filter { it.foregroundApp != null }
        .groupBy { it.sessionId }
        .mapValues { (_, records) -> records.maxByOrNull { it.timestampMs }?.foregroundApp }

    return turns
        .groupBy { it.sessionId.ifBlank { "local-session" } }
        .map { (sessionId, sessionTurns) ->
            val ordered = sessionTurns.sortedBy { it.timestampMs }
            val firstUser = ordered.firstOrNull { it.speaker == "user" } ?: ordered.first()
            val last = ordered.last()
            ConversationSessionItem(
                sessionId = sessionId,
                title = firstUser.text.trim().take(80).ifBlank { "Conversation" },
                lastPreview = last.text.trim(),
                lastTimestampMs = last.timestampMs,
                turnCount = ordered.size,
                foregroundApp = appBySession[sessionId]
            )
        }
        .sortedByDescending { it.lastTimestampMs }
}

data class RecentActivityItem(
    val id: String,
    val title: String,
    val detail: String,
    val timestampMs: Long,
    val tone: PhaseTone,
    val isExecution: Boolean
)

fun deriveRecentActivity(
    executions: List<ExecutionRecordEntity>,
    conversations: List<ConversationTurnEntity>,
    limit: Int = 6
): List<RecentActivityItem> {
    val executionItems = executions.map { record ->
        val outcome = executionOutcome(record)
        RecentActivityItem(
            id = "exec-${record.id}",
            title = record.title.ifBlank { record.category.replaceFirstChar { it.uppercase() } },
            detail = listOfNotNull(
                record.foregroundApp?.takeIf { it.isNotBlank() },
                outcome.label,
                record.policyDecision?.takeIf { it.isNotBlank() }?.let { "policy $it" }
            ).joinToString(" · "),
            timestampMs = record.timestampMs,
            tone = executionOutcomeTone(outcome),
            isExecution = true
        )
    }
    val conversationItems = conversations.map { turn ->
        RecentActivityItem(
            id = "turn-${turn.id}",
            title = turn.text.trim().take(64).ifBlank { "Conversation turn" },
            detail = if (turn.speaker == "user") "You · conversation" else "PhoneDex · conversation",
            timestampMs = turn.timestampMs,
            tone = PhaseTone.Muted,
            isExecution = false
        )
    }
    return (executionItems + conversationItems)
        .sortedByDescending { it.timestampMs }
        .take(limit)
}
