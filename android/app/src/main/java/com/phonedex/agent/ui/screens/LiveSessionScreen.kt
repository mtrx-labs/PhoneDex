package com.phonedex.agent.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phonedex.agent.core.AuditEntryDto
import com.phonedex.agent.core.PlanStepDto
import com.phonedex.agent.core.TaskPlanDto
import com.phonedex.agent.gemini.ConnectionState
import com.phonedex.agent.service.TranscriptMessage
import com.phonedex.agent.ui.LivePhase
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.PhaseTone
import com.phonedex.agent.ui.components.ApprovalPromptCard
import com.phonedex.agent.ui.components.PrimaryActionButton
import com.phonedex.agent.ui.components.QuietTextAction
import com.phonedex.agent.ui.components.SignalIndicator
import com.phonedex.agent.ui.components.StatusBadge
import com.phonedex.agent.ui.components.StatusDot
import com.phonedex.agent.ui.components.phaseColor
import com.phonedex.agent.ui.deriveLivePhase
import com.phonedex.agent.ui.phaseTone
import com.phonedex.agent.ui.theme.CapsLabelStyle
import com.phonedex.agent.ui.theme.LocalReducedMotion
import com.phonedex.agent.ui.theme.MonoMetaStyle
import com.phonedex.agent.ui.theme.PhoneDexTheme
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveSessionScreen(
    state: MainUiState,
    micLevelFlow: StateFlow<Float>,
    onStartLiveSession: () -> Unit,
    onStopSession: () -> Unit,
    onPauseSession: () -> Unit,
    onResumeSession: () -> Unit,
    onToggleMute: () -> Unit,
    onInterruptTask: () -> Unit,
    onToggleWakeWord: () -> Unit,
    onSendText: (String) -> Unit,
    onApprove: (String, Boolean) -> Unit,
    onAnswerClarification: (String) -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenGeminiConfig: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = PhoneDexTheme.colors
    val reducedMotion = LocalReducedMotion.current
    var instructionDraft by rememberSaveable { mutableStateOf("") }
    val session = state.session
    val caps = state.capabilities
    val phase = deriveLivePhase(session)
    val tone = phaseTone(phase)
    val toneColor = phaseColor(tone)

    val connectionLive = session.connectionState == ConnectionState.CONNECTED ||
        session.connectionState == ConnectionState.CONNECTING ||
        session.connectionState == ConnectionState.RECONNECTING
    val sessionRunning = connectionLive || session.sessionState in setOf(
        "listening", "wake_listening", "thinking", "executing", "awaiting_approval", "paused"
    )
    val paused = session.sessionState == "paused"
    val activeSignal = sessionRunning && !paused
    val an = toneColor

    val animatedTone by animateColorAsState(
        targetValue = an,
        animationSpec = tween(durationMillis = if (reducedMotion) 0 else 220),
        label = "livePhaseTone"
    )

    val connectionLabel = when (session.connectionState) {
        ConnectionState.CONNECTED -> "Live"
        ConnectionState.CONNECTING -> "Connecting"
        ConnectionState.RECONNECTING -> "Reconnecting"
        ConnectionState.ERROR -> "Error"
        ConnectionState.DISCONNECTED -> "Offline"
    }
    val connectionTone = when (session.connectionState) {
        ConnectionState.CONNECTED -> colors.accent
        ConnectionState.CONNECTING, ConnectionState.RECONNECTING -> colors.warning
        ConnectionState.ERROR -> colors.error
        ConnectionState.DISCONNECTED -> colors.textMuted
    }

    val perceptionLine = session.screenSummary?.let { summary ->
        buildString {
            append(formatScreenSummaryHeader(summary.foregroundApp, summary.elements.size))
            if (summary.sparseAccessibilityTree) append(" · sparse tree")
        }
    } ?: if (caps.accessibilityEnabled) {
        "Accessibility active · awaiting screen snapshot"
    } else {
        "Screen perception unavailable · Accessibility disabled"
    }

    val missingSetup = buildList {
        if (state.apiKey.isBlank()) add("Gemini API key")
        if (!caps.accessibilityEnabled) add("Accessibility service")
        if (!caps.micGranted) add("Microphone")
    }

    val sendDraft: () -> Unit = {
        val text = instructionDraft.trim()
        if (text.isNotEmpty()) {
            onSendText(text)
            instructionDraft = ""
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .imePadding()
    ) {
        // Header: identity, connection, foreground app / perception, compact exit + wake toggle
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "PhoneDex",
                        style = MaterialTheme.typography.titleLarge,
                        color = colors.textPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusBadge(
                        label = connectionLabel,
                        tone = connectionTone,
                        live = session.connectionState == ConnectionState.CONNECTED
                    )
                }
                Spacer(Modifier.height(2.dp))
                Text(
                    text = perceptionLine,
                    style = MonoMetaStyle,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            QuietTextAction(
                text = if (session.wakeWordActive) "Wake: ON" else "Wake word",
                onClick = onToggleWakeWord,
                tone = if (session.wakeWordActive) colors.accent else colors.textSecondary
            )
            QuietTextAction(
                text = "Exit",
                onClick = onExit,
                tone = colors.textSecondary
            )
        }
        HairlineDivider()

        // Stage treatment: state dot + phase label + explanation
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            shape = RoundedCornerShape(8.dp),
            color = colors.surface,
            border = BorderStroke(1.dp, animatedTone.copy(alpha = 0.34f))
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 11.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SignalIndicator(
                        active = activeSignal,
                        tone = animatedTone,
                        size = 6.dp
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        text = phase.label,
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = phase.shortLabel,
                        style = MonoMetaStyle,
                        color = colors.textMuted,
                        maxLines = 1
                    )
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = when {
                        paused -> phase.detail
                        session.pendingApproval != null -> "Review the action below before it runs."
                        session.lastError != null -> phase.detail
                        else -> phase.detail
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
                if (session.currentInstruction != null || session.currentPlan?.goal != null) {
                    Spacer(Modifier.height(7.dp))
                    Text(
                        text = "CURRENT TASK",
                        style = CapsLabelStyle,
                        color = colors.textMuted
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = session.currentInstruction ?: session.currentPlan?.goal.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (!sessionRunning) {
                    Spacer(Modifier.height(10.dp))
                    PrimaryActionButton(
                        text = "Start Session",
                        onClick = onStartLiveSession,
                        icon = Icons.Rounded.Send,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        // Setup warning: visible whenever critical configuration is incomplete
        if (missingSetup.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.warningSoft)
                    .border(1.dp, colors.warning.copy(alpha = 0.42f), RoundedCornerShape(8.dp))
                    .padding(start = 11.dp, end = 6.dp, top = 7.dp, bottom = 7.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = colors.warning,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Setup needed: ${missingSetup.joinToString(", ")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                QuietTextAction(
                    text = "Fix",
                    onClick = {
                        if (state.apiKey.isBlank()) onOpenGeminiConfig() else onOpenPermissions()
                    },
                    tone = colors.warning
                )
            }
        }

        session.lastError?.let { errorText ->
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(colors.errorSoft)
                    .border(1.dp, colors.error.copy(alpha = 0.5f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 11.dp, vertical = 9.dp)
            ) {
                StatusDot(color = colors.error, size = 7.dp, modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "SESSION ERROR",
                        style = CapsLabelStyle,
                        color = colors.error
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = errorText,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary
                    )
                }
            }
        }

        // Controls: always reachable during a live session
        if (sessionRunning) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                LiveControlButton(
                    icon = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    label = if (paused) "Resume" else "Pause",
                    onClick = if (paused) onResumeSession else onPauseSession,
                    modifier = Modifier.weight(1f)
                )
                LiveControlButton(
                    icon = if (session.isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    label = if (session.isMuted) "Unmute" else "Mute",
                    onClick = onToggleMute,
                    tone = if (session.isMuted) colors.warning else null,
                    modifier = Modifier.weight(1f)
                )
                LiveControlButton(
                    icon = Icons.Rounded.WarningAmber,
                    label = "Interrupt",
                    onClick = onInterruptTask,
                    tone = colors.warning,
                    modifier = Modifier.weight(1f)
                )
                LiveControlButton(
                    icon = Icons.Rounded.Stop,
                    label = "Stop",
                    onClick = onStopSession,
                    tone = colors.error,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        // Pending approval is surfaced above the activity log where it cannot be missed
        session.pendingApproval?.let { request ->
            ApprovalPromptCard(
                request = request,
                onApprove = { onApprove(request.requestId, true) },
                onReject = { onApprove(request.requestId, false) },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }

        session.clarificationQuestion?.let { question ->
            Surface(
                color = colors.surface,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, colors.accent.copy(alpha = 0.45f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(
                        text = "CLARIFICATION NEEDED",
                        style = CapsLabelStyle,
                        color = colors.accent
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = question,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    if (session.clarificationOptions.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            session.clarificationOptions.forEach { option ->
                                Box(
                                    contentAlignment = Alignment.Center,
                                    modifier = Modifier
                                        .height(40.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(colors.elevated)
                                        .border(1.dp, colors.border, RoundedCornerShape(6.dp))
                                        .clickable(role = Role.Button) { onAnswerClarification(option) }
                                        .padding(horizontal = 12.dp)
                                ) {
                                    Text(
                                        text = option,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = colors.textPrimary
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Activity log: plan + transcript with stable keys and in-place partial updates
        val listState = rememberLazyListState()
        val isNearBottom by remember {
            derivedStateOf {
                val info = listState.layoutInfo
                val lastVisible = info.visibleItemsInfo.lastOrNull() ?: return@derivedStateOf true
                lastVisible.index >= info.totalItemsCount - 2
            }
        }
        val planHeaderCount = if (session.currentPlan != null) 1 else 0
        val auditHeaderCount = if (session.recentAudits.isNotEmpty()) 1 else 0
        val lastTranscript = session.transcripts.lastOrNull()
        val autoScrollKey = lastTranscript?.let { "${it.id}:${it.text.length}:${it.isFinal}" }
        LaunchedEffect(autoScrollKey) {
            if (session.transcripts.isEmpty() || !isNearBottom) return@LaunchedEffect
            val targetIndex = planHeaderCount + auditHeaderCount + session.transcripts.lastIndex
            if (targetIndex >= 0) {
                if (reducedMotion) listState.scrollToItem(targetIndex)
                else listState.animateScrollToItem(targetIndex)
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(0.dp)
        ) {
            session.currentPlan?.let { plan ->
                item(key = "plan-header") {
                    PlanSummaryBlock(plan = plan)
                }
            }

            if (session.recentAudits.isNotEmpty()) {
                item(key = "tool-activity") {
                    ToolActivityBlock(audits = session.recentAudits)
                }
            }

            if (session.transcripts.isEmpty()) {
                item(key = "empty-transcript") {
                    Column(modifier = Modifier.padding(vertical = 14.dp)) {
                        Text(
                            text = if (sessionRunning) "ACTIVITY LOG" else "ACTIVITY LOG",
                            style = CapsLabelStyle,
                            color = colors.textMuted
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (sessionRunning) {
                                "Listening for speech or a typed instruction. Every step will appear here."
                            } else {
                                "Start a session or type an instruction to see agent activity."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary
                        )
                        if (!sessionRunning) {
                            Spacer(Modifier.height(10.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                listOf(
                                    "Open Settings and go to Bluetooth",
                                    "Open WhatsApp and check unread chats",
                                    "Turn on Do Not Disturb",
                                    "Open Chrome and search for weather"
                                ).forEach { prompt ->
                                    Box(
                                        contentAlignment = Alignment.Center,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .border(1.dp, colors.border, RoundedCornerShape(6.dp))
                                            .clickable(role = Role.Button) { onSendText(prompt) }
                                            .padding(horizontal = 10.dp, vertical = 8.dp)
                                    ) {
                                        Text(
                                            text = prompt,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            items(session.transcripts, key = { it.id }) { turn ->
                TranscriptEntry(turn = turn)
            }
        }

        HairlineDivider()

        // Multiline text composer with draft preserved across recompositions/navigation
        Row(
            verticalAlignment = Alignment.Bottom,
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 10.dp)
        ) {
            OutlinedTextField(
                value = instructionDraft,
                onValueChange = { instructionDraft = it },
                placeholder = {
                    Text(
                        text = "Type an instruction or interrupt...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textMuted
                    )
                },
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Send
                ),
                keyboardActions = KeyboardActions(onSend = { sendDraft() }),
                colors = phoneDexTextFieldColors(),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp, max = 132.dp)
            )
            Spacer(Modifier.width(8.dp))
            val canSend = instructionDraft.isNotBlank()
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(if (canSend) colors.accentFill else colors.elevated)
                    .border(1.dp, if (canSend) colors.accentFill else colors.border, RoundedCornerShape(8.dp))
                    .clickable(enabled = canSend, role = Role.Button, onClick = sendDraft)
                    .semantics { contentDescription = "Send instruction" }
            ) {
                Icon(
                    imageVector = Icons.Rounded.Send,
                    contentDescription = null,
                    tint = if (canSend) colors.onAccent else colors.textMuted,
                    modifier = Modifier.size(19.dp)
                )
            }
        }
    }
}

@Composable
private fun LiveControlButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: Color? = null,
    enabled: Boolean = true
) {
    val colors = PhoneDexTheme.colors
    val content = when {
        !enabled -> colors.textMuted
        tone != null -> tone
        else -> colors.textPrimary
    }
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(46.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.surface)
            .border(1.dp, tone?.copy(alpha = 0.45f) ?: colors.border, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "$label control" }
            .padding(horizontal = 4.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PlanSummaryBlock(plan: TaskPlanDto) {
    val colors = PhoneDexTheme.colors
    val completed = plan.steps.count { it.status == "completed" }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 8.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "ACTIVE TASK",
                style = CapsLabelStyle,
                color = colors.textMuted,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "$completed/${plan.steps.size} · replans ${plan.replanCount}",
                style = MonoMetaStyle,
                color = colors.textMuted
            )
        }
        Spacer(Modifier.height(3.dp))
        Text(
            text = plan.goal,
            style = MaterialTheme.typography.titleSmall,
            color = colors.textPrimary
        )
        if (plan.steps.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            plan.steps.forEachIndexed { index, step ->
                PlanStepRow(
                    step = step,
                    active = plan.activeStepIndex == index || step.status == "in_progress"
                )
            }
        }
    }
}

@Composable
private fun PlanStepRow(step: PlanStepDto, active: Boolean) {
    val colors = PhoneDexTheme.colors
    val tone = when (step.status) {
        "completed" -> colors.success
        "in_progress", "verifying" -> colors.accent
        "failed" -> colors.error
        "skipped" -> colors.textMuted
        else -> if (active) colors.accent else colors.textMuted
    }
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier.padding(vertical = 3.dp)
    ) {
        StatusDot(
            color = tone,
            size = 6.dp,
            modifier = Modifier.padding(top = 5.dp)
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = step.description,
                style = MaterialTheme.typography.bodySmall,
                color = if (active) colors.textPrimary else colors.textSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = step.status.replace('_', ' ').uppercase(),
                style = MonoMetaStyle,
                color = tone
            )
        }
    }
}

@Composable
private fun ToolActivityBlock(audits: List<AuditEntryDto>) {
    val colors = PhoneDexTheme.colors
    val shown = audits.take(6).reversed()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 4.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(colors.surface)
            .border(1.dp, colors.border, RoundedCornerShape(8.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp)
    ) {
        Text(
            text = "TOOL ACTIVITY",
            style = CapsLabelStyle,
            color = colors.textMuted
        )
        Spacer(Modifier.height(4.dp))
        shown.forEachIndexed { index, entry ->
            val tone = when (entry.success) {
                true -> colors.success
                false -> colors.error
                null -> colors.textMuted
            }
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
            ) {
                StatusDot(
                    color = tone,
                    size = 5.dp,
                    modifier = Modifier.padding(top = 5.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = entry.category.replace('_', ' ').uppercase(),
                            style = MonoMetaStyle,
                            color = tone,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = entry.timestamp,
                            style = MonoMetaStyle,
                            color = colors.textMuted,
                            maxLines = 1
                        )
                    }
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (index != shown.lastIndex) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 13.dp)
                        .height(1.dp)
                        .background(colors.border.copy(alpha = 0.6f))
                )
            }
        }
    }
}

@Composable
private fun TranscriptEntry(turn: TranscriptMessage) {
    val colors = PhoneDexTheme.colors
    val isUser = turn.speaker == "user"
    val railColor = if (isUser) colors.accent else colors.borderStrong
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .padding(vertical = 7.dp)
    ) {
        Box(
            modifier = Modifier
                .width(2.dp)
                .fillMaxHeight()
                .clip(RoundedCornerShape(1.dp))
                .background(railColor)
        )
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (isUser) "YOU" else "PHONEDEX",
                    style = CapsLabelStyle,
                    color = if (isUser) colors.textPrimary else colors.textSecondary
                )
                if (!turn.isFinal) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "STREAMING",
                        style = MonoMetaStyle,
                        color = colors.accent
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = turn.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (turn.isFinal || isUser) colors.textPrimary else colors.textSecondary
            )
        }
    }
}
