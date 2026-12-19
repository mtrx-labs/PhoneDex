package com.phonedex.agent.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phonedex.agent.gemini.ConnectionState
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.PhaseTone
import com.phonedex.agent.ui.ReadinessItem
import com.phonedex.agent.ui.ReadinessState
import com.phonedex.agent.ui.ReadinessTarget
import com.phonedex.agent.ui.RecentActivityItem
import com.phonedex.agent.ui.components.ActivityTimelineRow
import com.phonedex.agent.ui.components.PrimaryActionButton
import com.phonedex.agent.ui.components.QuietIconButton
import com.phonedex.agent.ui.components.QuietTextAction
import com.phonedex.agent.ui.components.SecondaryActionButton
import com.phonedex.agent.ui.components.SignalIndicator
import com.phonedex.agent.ui.components.StatusBadge
import com.phonedex.agent.ui.components.StatusDot
import com.phonedex.agent.ui.components.phaseColor
import com.phonedex.agent.ui.deriveAgentActivity
import com.phonedex.agent.ui.deriveLivePhase
import com.phonedex.agent.ui.deriveReadiness
import com.phonedex.agent.ui.deriveRecentActivity
import com.phonedex.agent.ui.phaseTone
import com.phonedex.agent.ui.theme.CapsLabelStyle
import com.phonedex.agent.ui.theme.MonoMetaStyle
import com.phonedex.agent.ui.theme.PhoneDexTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HomeScreen(
    state: MainUiState,
    onOpenLive: () -> Unit,
    onStartLiveSession: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenGeminiConfig: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHistory: () -> Unit,
    onOpenWakeWordConfig: () -> Unit = { onOpenSettings() }
) {
    val colors = PhoneDexTheme.colors
    val session = state.session
    val caps = state.capabilities
    val phase = deriveLivePhase(session)
    val tone = phaseTone(phase)
    val toneColor = phaseColor(tone)
    val connected = session.connectionState == ConnectionState.CONNECTED
    val sessionActive = session.sessionState != "idle" && session.sessionState != "stopped"

    val activity = remember(session, caps.accessibilityEnabled, caps.micGranted) {
        deriveAgentActivity(session, caps.accessibilityEnabled, caps.micGranted)
    }
    val readiness = remember(
        state.apiKey,
        caps.accessibilityEnabled,
        caps.micGranted,
        caps.mediaProjectionActive,
        caps.overlayGranted,
        state.wakeWordSettings.enabled,
        session.wakeModelReady,
        session.wakeWordActive
    ) {
        deriveReadiness(
            apiKeyConfigured = state.apiKey.isNotBlank(),
            accessibilityEnabled = caps.accessibilityEnabled,
            micGranted = caps.micGranted,
            mediaProjectionActive = caps.mediaProjectionActive,
            overlayGranted = caps.overlayGranted,
            wakeWordEnabled = state.wakeWordSettings.enabled,
            wakeModelReady = session.wakeModelReady,
            wakeWordActive = session.wakeWordActive
        )
    }
    val recent = remember(state.savedExecutions, state.savedConversations) {
        deriveRecentActivity(state.savedExecutions, state.savedConversations, limit = 5)
    }
    val formatter = remember { SimpleDateFormat("MMM d · HH:mm", Locale.getDefault()) }

    ScrollScreen {
        // Brand header, compact connection indicator, settings access
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "PhoneDex",
                    style = MaterialTheme.typography.headlineLarge,
                    color = colors.textPrimary
                )
                Spacer(Modifier.height(1.dp))
                Text(
                    text = "Android computer-use agent",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            }
            val (connectionLabel, connectionTone) = when (session.connectionState) {
                ConnectionState.CONNECTED -> "Live" to colors.accent
                ConnectionState.CONNECTING -> "Connecting" to colors.warning
                ConnectionState.RECONNECTING -> "Reconnecting" to colors.warning
                ConnectionState.ERROR -> "Error" to colors.error
                ConnectionState.DISCONNECTED -> "Offline" to colors.textMuted
            }
            StatusBadge(
                label = connectionLabel,
                tone = connectionTone,
                live = connected
            )
            Spacer(Modifier.width(4.dp))
            QuietIconButton(
                icon = Icons.Rounded.Settings,
                contentDescription = "Open settings",
                onClick = onOpenSettings
            )
        }

        HairlineDivider()

        // Typographic agent status replacing the orb
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SignalIndicator(
                    active = sessionActive || session.wakeWordActive,
                    tone = toneColor,
                    size = 9.dp
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = phase.label,
                    style = MaterialTheme.typography.headlineMedium,
                    color = colors.textPrimary
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                text = phase.detail,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textSecondary
            )
            val focusLine = session.currentAction
                ?: session.currentInstruction
                ?: session.currentPlan?.goal
            if (!focusLine.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = "NOW",
                    style = CapsLabelStyle,
                    color = colors.textMuted
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = focusLine,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // One unmistakable primary control + quiet secondary access
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            PrimaryActionButton(
                text = "Start Session",
                onClick = onStartLiveSession,
                icon = Icons.Rounded.Mic,
                modifier = Modifier.weight(1f)
            )
            SecondaryActionButton(
                text = "Open Live",
                onClick = onOpenLive,
                modifier = Modifier.weight(1f)
            )
        }

        // Live activity timeline
        Column(modifier = Modifier.fillMaxWidth()) {
            SectionTitle("Live activity")
            activity.forEachIndexed { index, item ->
                ActivityTimelineRow(
                    label = item.label,
                    value = item.value,
                    detail = item.detail,
                    tone = phaseColor(item.tone)
                )
                if (index != activity.lastIndex) {
                    HairlineDivider(modifier = Modifier.padding(start = 24.dp))
                }
            }
        }

        HairlineDivider()

        // System readiness: every setup item visible with state, explanation, and action
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                SectionTitle("System readiness", modifier = Modifier.weight(1f))
                QuietTextAction(
                    text = "All permissions",
                    onClick = onOpenPermissions
                )
            }
            readiness.forEachIndexed { index, item ->
                ReadinessRow(
                    item = item,
                    onClick = {
                        when (item.target) {
                            ReadinessTarget.GeminiConfig -> onOpenGeminiConfig()
                            ReadinessTarget.Permissions,
                            ReadinessTarget.MediaProjection,
                            ReadinessTarget.Overlay -> onOpenPermissions()
                            ReadinessTarget.WakeWordConfig -> onOpenWakeWordConfig()
                        }
                    }
                )
                if (index != readiness.lastIndex) {
                    HairlineDivider(modifier = Modifier.padding(start = 18.dp))
                }
            }
        }

        HairlineDivider()

        // Recent activity
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                SectionTitle("Recent activity", modifier = Modifier.weight(1f))
                if (recent.isNotEmpty()) {
                    QuietTextAction(text = "History", onClick = onOpenHistory)
                }
            }
            if (recent.isEmpty()) {
                EmptyState(
                    title = "No recent activity",
                    detail = "Completed agent actions and conversation turns will be listed here."
                )
            } else {
                recent.forEachIndexed { index, item ->
                    RecentActivityRow(
                        item = item,
                        timestamp = formatter.format(Date(item.timestampMs)),
                        onClick = onOpenHistory
                    )
                    if (index != recent.lastIndex) {
                        HairlineDivider(modifier = Modifier.padding(start = 18.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun ReadinessRow(
    item: ReadinessItem,
    onClick: () -> Unit
) {
    val colors = PhoneDexTheme.colors
    val tone = when (item.state) {
        ReadinessState.Ready -> colors.success
        ReadinessState.NeedsAttention -> colors.warning
        ReadinessState.Optional -> colors.textMuted
    }
    val statusText = when (item.state) {
        ReadinessState.Ready -> "READY"
        ReadinessState.NeedsAttention -> "NEEDS SETUP"
        ReadinessState.Optional -> "OPTIONAL"
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp)
    ) {
        StatusDot(color = tone, size = 7.dp)
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = statusText,
                    style = MonoMetaStyle,
                    color = tone
                )
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = item.detail,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
        if (item.actionLabel != null) {
            Spacer(Modifier.width(8.dp))
            InlineAction(
                text = item.actionLabel,
                onClick = onClick
            )
        }
    }
}

@Composable
private fun RecentActivityRow(
    item: RecentActivityItem,
    timestamp: String,
    onClick: () -> Unit
) {
    val colors = PhoneDexTheme.colors
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp)
    ) {
        Spacer(Modifier.height(4.dp))
        StatusDot(color = phaseColor(item.tone), size = 7.dp)
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = item.detail,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = timestamp,
                style = MonoMetaStyle,
                color = colors.textMuted
            )
        }
    }
}
