package com.phonedex.agent.ui.screens

import android.os.Build
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonedex.agent.BuildConfig
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.SecondaryActionButton
import com.phonedex.agent.ui.theme.PhoneDexTheme
import kotlinx.coroutines.flow.StateFlow

@Composable
fun DiagnosticsScreen(
    state: MainUiState,
    micLevelFlow: StateFlow<Float>,
    onRefresh: () -> Unit,
    onBack: () -> Unit
) {
    val colors = PhoneDexTheme.colors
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
            SectionTitle("Build & device")
            InfoRow("App version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", mono = true)
            InfoRow("Package", BuildConfig.APPLICATION_ID, mono = true)
            InfoRow("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})", mono = true)
            InfoRow("Device", "${Build.MANUFACTURER} ${Build.MODEL}")
            InfoRow("ABIs", Build.SUPPORTED_ABIS.joinToString(", "), mono = true)
        }

        SectionCard {
            SectionTitle("Session")
            InfoRow("Session ID", session.sessionId.ifBlank { "—" }, mono = true)
            InfoRow("State", session.sessionState, mono = true)
            InfoRow("Connection", session.connectionState.name, mono = true)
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
                valueColor = if (session.wakeWordActive) colors.accent else colors.textPrimary
            )
            InfoRow("Transcripts", "${session.transcripts.size}", mono = true)
            InfoRow("Recent audits", "${session.recentAudits.size}", mono = true)
            session.lastError?.let {
                InfoRow("Last error", it, valueColor = colors.error)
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
            InfoRow(
                "Overlay mode",
                if (state.overlay.visible) {
                    if (state.overlay.usingSystemOverlay) "System overlay visible" else "In-app capsule visible"
                } else "Hidden"
            )
        }

        SectionCard {
            SectionTitle("Screen perception")
            if (summary == null) {
                Text(
                    text = "No screen snapshot received yet. Enable the Accessibility Service and visit the Home screen.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary
                )
            } else {
                InfoRow("Foreground app", summary.foregroundApp)
                InfoRow("Activity", summary.foregroundActivity ?: "—")
                InfoRow("Window title", summary.windowTitle ?: "—")
                InfoRow("Screen observation revision", summary.screenVersion.toString(), mono = true)
                InfoRow("Elements", summary.elements.size.toString(), mono = true)
                InfoRow("Dimensions", summary.dimensions, mono = true)
                InfoRow("Keyboard visible", yesNo(summary.keyboardVisible))
                InfoRow("Dialog present", yesNo(summary.dialogPresent))
                InfoRow("Loading", yesNo(summary.isLoading))
                InfoRow("Sparse tree", yesNo(summary.sparseAccessibilityTree))
                InfoRow("Recommend screenshot", yesNo(summary.recommendScreenshot))
                summary.recentDiffSummary?.let { InfoRow("Recent diff", it) }
            }
        }

        SectionCard {
            SectionTitle("Local storage")
            InfoRow("Conversation turns", "${state.savedConversations.size}", mono = true)
            InfoRow("Execution records", "${state.savedExecutions.size}", mono = true)
            InfoRow("API key configured", yesNo(state.apiKey.isNotBlank()))
            InfoRow("Active task plan", session.currentPlan?.goal ?: "—")
            InfoRow("Current action", session.currentAction ?: "—")
        }

        SecondaryActionButton(
            text = "Refresh",
            onClick = onRefresh,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun yesNo(value: Boolean): String = if (value) "Yes" else "No"

@Composable
private fun MicLevelInfoRow(micLevelFlow: StateFlow<Float>) {
    val micLevel by micLevelFlow.collectAsStateWithLifecycle()
    InfoRow("Mic level", "%.2f".format(micLevel), mono = true)
}
