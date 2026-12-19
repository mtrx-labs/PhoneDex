package com.phonedex.agent.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.phonedex.agent.gemini.ConnectionState
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.CapabilityBadgeRow
import com.phonedex.agent.ui.components.LiveAgentOrb
import com.phonedex.agent.ui.theme.PhoneDexColors
import kotlinx.coroutines.flow.StateFlow

@Composable
fun HomeScreen(
    state: MainUiState,
    micLevelFlow: StateFlow<Float>,
    onOpenLive: () -> Unit,
    onStartLiveSession: () -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenGeminiConfig: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenHistory: () -> Unit
) {
    val session = state.session
    val caps = state.capabilities
    val connected = session.connectionState == ConnectionState.CONNECTED

    ScrollScreen {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "PhoneDex",
                    style = MaterialTheme.typography.headlineLarge,
                    color = PhoneDexColors.TextPrimary
                )
                Text(
                    text = "Voice-first Android computer-use agent",
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.TextSecondary
                )
            }
            Surface(
                color = if (connected) PhoneDexColors.EmeraldSuccess.copy(alpha = 0.16f)
                else PhoneDexColors.SurfaceElevated,
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(
                    1.dp,
                    if (connected) PhoneDexColors.EmeraldSuccess.copy(alpha = 0.6f)
                    else PhoneDexColors.BorderHairline
                )
            ) {
                Text(
                    text = if (connected) "LIVE" else "IDLE",
                    style = MaterialTheme.typography.labelSmall,
                    color = if (connected) PhoneDexColors.EmeraldSuccess else PhoneDexColors.TextSecondary,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }

        SectionCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    SectionTitle("Agent")
                    Text(
                        text = session.sessionState.replace('_', ' ')
                            .replaceFirstChar { it.uppercase() },
                        style = MaterialTheme.typography.titleMedium,
                        color = PhoneDexColors.TextPrimary
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = session.screenSummary?.let {
                            formatScreenSummaryHeader(it.foregroundApp, it.elements.size)
                        } ?: if (caps.accessibilityEnabled) {
                            "Accessibility active — waiting for screen snapshot"
                        } else {
                            "Accessibility perception not yet connected"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = PhoneDexColors.TextSecondary
                    )
                    if (session.wakeWordActive) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "Listening for \"${state.wakeWordSettings.phrase}\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = PhoneDexColors.MintAccent
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                LiveAgentOrb(
                    sessionState = session.sessionState,
                    micLevelFlow = micLevelFlow,
                    isSpeaking = session.isAgentSpeaking,
                    onPrimaryTap = onStartLiveSession
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    onClick = onStartLiveSession,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PhoneDexColors.SkyAccent,
                        contentColor = PhoneDexColors.Obsidian
                    )
                ) {
                    Text("Start Live Session", fontWeight = FontWeight.SemiBold)
                }
                OutlinedButton(
                    onClick = onOpenLive,
                    modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, PhoneDexColors.BorderHairline)
                ) {
                    Text("Open Live", color = PhoneDexColors.TextPrimary)
                }
            }
        }

        SectionCard {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                SectionTitle("Readiness", modifier = Modifier.weight(1f))
                TextButton(onClick = onOpenPermissions) {
                    Text("All permissions", color = PhoneDexColors.SkyAccent)
                }
            }
            CapabilityBadgeRow(
                title = "Gemini API Key",
                detail = if (state.apiKey.isBlank()) "Required for live voice sessions" else "Saved in encrypted preferences",
                granted = state.apiKey.isNotBlank(),
                actionLabel = "Configure",
                onAction = onOpenGeminiConfig
            )
            Spacer(Modifier.height(8.dp))
            CapabilityBadgeRow(
                title = "Accessibility Perception",
                detail = "Reads screen structure and executes semantic actions",
                granted = caps.accessibilityEnabled,
                actionLabel = "Enable",
                onAction = onOpenPermissions
            )
            Spacer(Modifier.height(8.dp))
            CapabilityBadgeRow(
                title = "Microphone",
                detail = "Powers voice session and wake-word detection",
                granted = caps.micGranted,
                actionLabel = "Grant",
                onAction = onOpenPermissions
            )
            Spacer(Modifier.height(8.dp))
            CapabilityBadgeRow(
                title = "System Overlay",
                detail = "Floating capsule and visual action annotations",
                granted = caps.overlayGranted,
                actionLabel = "Grant",
                onAction = onOpenPermissions
            )
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            SectionCard(modifier = Modifier.weight(1f)) {
                SectionTitle("History")
                Text(
                    text = "${state.savedConversations.size} conversation turns",
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.TextSecondary
                )
                Text(
                    text = "${state.savedExecutions.size} execution records",
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.TextSecondary
                )
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = onOpenHistory) {
                    Text("Open history", color = PhoneDexColors.SkyAccent)
                }
            }
            SectionCard(modifier = Modifier.weight(1f)) {
                SectionTitle("Configuration")
                Text(
                    text = "Wake word: ${if (state.wakeWordSettings.enabled) "enabled" else "disabled"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.TextSecondary
                )
                Text(
                    text = "Model: ${state.geminiSettings.model}",
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.TextSecondary
                )
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = onOpenSettings) {
                    Text("Open settings", color = PhoneDexColors.SkyAccent)
                }
            }
        }
    }
}
