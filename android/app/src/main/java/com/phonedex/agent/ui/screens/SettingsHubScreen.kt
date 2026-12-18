package com.phonedex.agent.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.phonedex.agent.BuildConfig
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.theme.PhoneDexColors

private data class SettingsEntry(
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val tint: Color,
    val onClick: () -> Unit
)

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
    val entries = listOf(
        SettingsEntry(
            title = "Gemini Config",
            subtitle = if (state.apiKey.isBlank()) "API key not set • ${state.geminiSettings.model}"
            else "Model ${state.geminiSettings.model} • Voice ${state.geminiSettings.voiceName}",
            icon = Icons.Rounded.AutoAwesome,
            tint = PhoneDexColors.SkyAccent,
            onClick = onOpenGemini
        ),
        SettingsEntry(
            title = "Wake-Word Config",
            subtitle = "Phrase \"${state.wakeWordSettings.phrase}\" • ${if (state.wakeWordSettings.enabled) "enabled" else "disabled"}",
            icon = Icons.Rounded.Hearing,
            tint = PhoneDexColors.MintAccent,
            onClick = onOpenWakeWord
        ),
        SettingsEntry(
            title = "Permissions & Capabilities",
            subtitle = "Accessibility, overlay, microphone, contacts, DND, screen capture",
            icon = Icons.Rounded.Security,
            tint = PhoneDexColors.AmberCaution,
            onClick = onOpenPermissions
        ),
        SettingsEntry(
            title = "Agent Settings",
            subtitle = "Screenshots, annotations, floating capsule, perception limits",
            icon = Icons.Rounded.Tune,
            tint = PhoneDexColors.SkyAccent,
            onClick = onOpenAgent
        ),
        SettingsEntry(
            title = "Security Settings",
            subtitle = "Confirmation policy and immutable safety bans",
            icon = Icons.Rounded.VerifiedUser,
            tint = PhoneDexColors.EmeraldSuccess,
            onClick = onOpenSecurity
        ),
        SettingsEntry(
            title = "Execution History",
            subtitle = "${state.savedExecutions.size} recorded actions and audit entries",
            icon = Icons.Rounded.History,
            tint = PhoneDexColors.MintAccent,
            onClick = onOpenExecutions
        ),
        SettingsEntry(
            title = "Diagnostics",
            subtitle = "Live runtime state, capabilities, screen perception telemetry",
            icon = Icons.Rounded.BugReport,
            tint = PhoneDexColors.CoralError,
            onClick = onOpenDiagnostics
        )
    )

    ScrollScreen {
        ScreenHeader(
            title = "Settings",
            subtitle = "PhoneDex ${BuildConfig.VERSION_NAME}"
        )
        entries.forEach { entry ->
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = entry.onClick),
                shape = RoundedCornerShape(16.dp),
                color = PhoneDexColors.SurfaceDark,
                border = BorderStroke(1.dp, PhoneDexColors.BorderHairline)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Box(
                        modifier = Modifier.size(28.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = entry.icon,
                            contentDescription = null,
                            tint = entry.tint,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = entry.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = PhoneDexColors.TextPrimary
                        )
                        Text(
                            text = entry.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = PhoneDexColors.TextSecondary
                        )
                    }
                    Icon(
                        imageVector = Icons.Rounded.ChevronRight,
                        contentDescription = null,
                        tint = PhoneDexColors.TextMuted
                    )
                }
            }
        }
        Spacer(Modifier.size(4.dp))
        Text(
            text = "All agent actions pass through the deterministic Rust policy engine and are recorded in the local audit log.",
            style = MaterialTheme.typography.bodySmall,
            color = PhoneDexColors.TextMuted,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 8.dp)
        )
    }
}
