package com.phonedex.agent.ui.screens

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonedex.agent.BuildConfig
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.theme.PhoneDexColors
import kotlinx.coroutines.flow.StateFlow

@Composable
fun DiagnosticsScreen(
    state: MainUiState,
    micLevelFlow: StateFlow<Float>,
    onRefresh: () -> Unit,
    onBack: () -> Unit
) {
    val caps = state.capabilities
    val session = state.session
    val summary = session.screenSummary

    ScrollScreen {
        ScreenHeader(
            title = "Diagnostics",
            subtitle = "Observed PhoneDex runtime state",
            onBack = onBack
        )

        SectionCard {
            SectionTitle("Build & Device")
            InfoRow("App version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            InfoRow("Package", BuildConfig.APPLICATION_ID)
            InfoRow("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
            InfoRow("Device", "${Build.MANUFACTURER} ${Build.MODEL}")
            InfoRow("ABIs", Build.SUPPORTED_ABIS.joinToString(", "))
        }

        SectionCard {
            SectionTitle("Session")
            InfoRow("Session ID", session.sessionId.ifBlank { "—" })
            InfoRow("State", session.sessionState)
            InfoRow("Connection", session.connectionState.name)
            InfoRow("Microphone", if (session.isMuted) "Muted" else "Active")
            InfoRow("Agent speaking", if (session.isAgentSpeaking) "Yes" else "No")
            MicLevelInfoRow(micLevelFlow = micLevelFlow)
            InfoRow(
                "Wake word",
                when {
                    session.wakeWordActive -> "Listening"
                    session.wakeModelReady -> "Model ready, stopped"
                    else -> "Not initialized"
                },
                valueColor = if (session.wakeWordActive) PhoneDexColors.MintAccent else PhoneDexColors.TextPrimary
            )
            InfoRow("Transcripts", "${session.transcripts.size}")
            InfoRow("Recent audits", "${session.recentAudits.size}")
            session.lastError?.let {
                InfoRow("Last error", it, valueColor = PhoneDexColors.CoralError)
            }
        }

        SectionCard {
            SectionTitle("Capabilities")
            InfoRow("Accessibility", yesNo(caps.accessibilityEnabled))
            InfoRow("Overlay", yesNo(caps.overlayGranted))
            InfoRow("Microphone", yesNo(caps.micGranted))
            InfoRow("Contacts", yesNo(caps.contactsGranted))
            InfoRow("DND policy access", yesNo(caps.dndPolicyGranted))
            InfoRow("Notifications", yesNo(caps.notificationsGranted))
            InfoRow("MediaProjection active", yesNo(caps.mediaProjectionActive))
            InfoRow("Overlay mode", if (state.overlay.visible) {
                if (state.overlay.usingSystemOverlay) "System overlay visible" else "In-app capsule visible"
            } else "Hidden")
        }

        SectionCard {
            SectionTitle("Screen Perception")
            if (summary == null) {
                Text(
                    text = "No screen snapshot received yet. Enable the Accessibility Service and visit the Home screen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.TextSecondary
                )
            } else {
                InfoRow("Foreground app", summary.foregroundApp)
                InfoRow("Activity", summary.foregroundActivity ?: "—")
                InfoRow("Window title", summary.windowTitle ?: "—")
                InfoRow("Screen observation revision", summary.screenVersion.toString())
                InfoRow("Elements", summary.elements.size.toString())
                InfoRow("Dimensions", summary.dimensions)
                InfoRow("Keyboard visible", yesNo(summary.keyboardVisible))
                InfoRow("Dialog present", yesNo(summary.dialogPresent))
                InfoRow("Loading", yesNo(summary.isLoading))
                InfoRow("Sparse tree", yesNo(summary.sparseAccessibilityTree))
                InfoRow("Recommend screenshot", yesNo(summary.recommendScreenshot))
                summary.recentDiffSummary?.let { InfoRow("Recent diff", it) }
            }
        }

        SectionCard {
            SectionTitle("Local Storage")
            InfoRow("Conversation turns", "${state.savedConversations.size}")
            InfoRow("Execution records", "${state.savedExecutions.size}")
            InfoRow("API key configured", yesNo(state.apiKey.isNotBlank()))
            InfoRow("Active task plan", session.currentPlan?.goal ?: "—")
            InfoRow("Current action", session.currentAction ?: "—")
        }

        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Button(onClick = onRefresh, modifier = Modifier.weight(1f)) {
                Text("Refresh")
            }
        }
    }
}

private fun yesNo(value: Boolean): String = if (value) "Yes" else "No"

@Composable
private fun MicLevelInfoRow(micLevelFlow: StateFlow<Float>) {
    val micLevel by micLevelFlow.collectAsStateWithLifecycle()
    InfoRow("Mic level", "%.2f".format(micLevel))
}
