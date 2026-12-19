package com.phonedex.agent.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phonedex.agent.BuildConfig
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.SettingsEntryRow
import com.phonedex.agent.ui.theme.PhoneDexTheme

@Composable
fun SettingsHubScreen(
    state: MainUiState,
    onOpenGemini: () -> Unit,
    onOpenWakeWord: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenAgent: () -> Unit,
    onOpenSecurity: () -> Unit,
    onOpenExecutions: () -> Unit,
    onOpenDiagnostics: () -> Unit
) {
    val colors = PhoneDexTheme.colors
    val caps = state.capabilities
    val grantable = listOf(
        caps.accessibilityEnabled,
        caps.overlayGranted,
        caps.micGranted,
        caps.contactsGranted,
        caps.dndPolicyGranted,
        caps.notificationsGranted,
        caps.mediaProjectionActive
    )
    val grantedCount = grantable.count { it }
    val policy = state.securityPolicy
    val confirmCount = listOf(
        policy.requireConfirmMessages,
        policy.requireConfirmDeletes,
        policy.requireConfirmSharing,
        policy.requireConfirmCalls
    ).count { it }

    ScrollScreen {
        ScreenHeader(
            title = "Settings",
            subtitle = "PhoneDex ${BuildConfig.VERSION_NAME} · local configuration"
        )

        SectionTitle("Connection & voice")
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsEntryRow(
                title = "Gemini Config",
                subtitle = if (state.apiKey.isBlank()) {
                    "API key missing · ${state.geminiSettings.model}"
                } else {
                    "Model ${state.geminiSettings.model} · voice ${state.geminiSettings.voiceName}"
                },
                icon = Icons.Rounded.AutoAwesome,
                onClick = onOpenGemini,
                status = if (state.apiKey.isBlank()) "NEEDS KEY" else "READY",
                statusTone = if (state.apiKey.isBlank()) colors.warning else colors.success
            )
            HairlineDivider()
            SettingsEntryRow(
                title = "Wake-Word Config",
                subtitle = "\"${state.wakeWordSettings.phrase}\" · local sherpa-onnx detection",
                icon = Icons.Rounded.Hearing,
                onClick = onOpenWakeWord,
                status = if (state.wakeWordSettings.enabled) "ENABLED" else "DISABLED",
                statusTone = when {
                    !state.wakeWordSettings.enabled -> colors.textMuted
                    state.session.wakeWordActive -> colors.accent
                    else -> colors.textSecondary
                }
            )
        }

        Spacer(Modifier.height(4.dp))
        SectionTitle("System access")
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsEntryRow(
                title = "Permissions & Capabilities",
                subtitle = "Accessibility, overlay, microphone, contacts, DND, screen capture",
                icon = Icons.Rounded.Security,
                onClick = onOpenPermissions,
                status = "$grantedCount/7",
                statusTone = if (grantedCount == 7) colors.success else colors.warning
            )
        }

        Spacer(Modifier.height(4.dp))
        SectionTitle("Agent behavior")
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsEntryRow(
                title = "Agent Settings",
                subtitle = "Screenshots, annotations, capsule, perception limits",
                icon = Icons.Rounded.Tune,
                onClick = onOpenAgent,
                status = if (state.agentSettings.enableOverlayAnnotations) "ANNOTATE" else "PLAIN",
                statusTone = colors.textSecondary
            )
            HairlineDivider()
            SettingsEntryRow(
                title = "Security Settings",
                subtitle = "Deterministic confirmation policy and immutable safety bans",
                icon = Icons.Rounded.Shield,
                onClick = onOpenSecurity,
                status = "$confirmCount/4",
                statusTone = if (confirmCount == 4) colors.success else colors.warning
            )
        }

        Spacer(Modifier.height(4.dp))
        SectionTitle("Records & diagnostics")
        Column(modifier = Modifier.fillMaxWidth()) {
            SettingsEntryRow(
                title = "Execution History",
                subtitle = "Recorded actions, policy decisions, and audit trail",
                icon = Icons.Rounded.History,
                onClick = onOpenExecutions,
                status = state.savedExecutions.size.toString(),
                statusTone = colors.textSecondary
            )
            HairlineDivider()
            SettingsEntryRow(
                title = "Diagnostics",
                subtitle = "Live runtime state, capability snapshot, screen perception telemetry",
                icon = Icons.Rounded.BugReport,
                onClick = onOpenDiagnostics,
                status = if (caps.accessibilityEnabled) "LIVE" else "IDLE",
                statusTone = if (caps.accessibilityEnabled) colors.accent else colors.textMuted
            )
        }

        Text(
            text = "All agent actions pass through the deterministic Rust policy engine and are recorded in the local audit log. API keys are stored in encrypted device storage.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
            modifier = Modifier.padding(top = 10.dp, bottom = 8.dp)
        )
    }
}
