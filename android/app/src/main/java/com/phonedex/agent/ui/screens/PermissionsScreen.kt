package com.phonedex.agent.ui.screens

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.CapabilityBadgeRow
import com.phonedex.agent.ui.theme.PhoneDexColors

@Composable
fun PermissionsScreen(
    state: MainUiState,
    onRefresh: () -> Unit,
    onRequestRuntimePermissions: () -> Unit,
    onOpenAccessibility: () -> Unit,
    onOpenOverlay: () -> Unit,
    onOpenDnd: () -> Unit,
    onRequestMediaProjection: () -> Unit,
    onBack: () -> Unit
) {
    val caps = state.capabilities

    ScrollScreen {
        ScreenHeader(
            title = "Permissions",
            subtitle = "Capabilities and system authorizations",
            onBack = onBack
        )

        SectionCard {
            SectionTitle("Runtime Permissions")
            Text(
                text = "Android prompts for microphone, contacts, and notification access. Contact access is only used when a task asks you to search or message a contact.",
                style = MaterialTheme.typography.bodySmall,
                color = PhoneDexColors.TextSecondary
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onRequestRuntimePermissions,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PhoneDexColors.SkyAccent,
                    contentColor = PhoneDexColors.Obsidian
                )
            ) {
                Text("Request Runtime Permissions")
            }
        }

        SectionCard {
            SectionTitle("Capabilities")
            CapabilityBadgeRow(
                title = "Accessibility Service",
                detail = "Required for screen structure perception and semantic actions",
                granted = caps.accessibilityEnabled,
                actionLabel = "Enable",
                onAction = onOpenAccessibility
            )
            Spacer(Modifier.height(8.dp))
            CapabilityBadgeRow(
                title = "System Overlay",
                detail = "Shows the floating capsule and visual annotations over other apps",
                granted = caps.overlayGranted,
                actionLabel = "Grant",
                onAction = onOpenOverlay
            )
            Spacer(Modifier.height(8.dp))
            CapabilityBadgeRow(
                title = "Microphone",
                detail = if (caps.micGranted) "Granted for voice session and wake word"
                else "Not granted — tap Request Runtime Permissions or open app settings",
                granted = caps.micGranted,
                actionLabel = "Request",
                onAction = onRequestRuntimePermissions
            )
            Spacer(Modifier.height(8.dp))
            CapabilityBadgeRow(
                title = "Contacts",
                detail = if (caps.contactsGranted) "Granted for contact search tasks" else "Optional — needed for contact-based messaging and calls",
                granted = caps.contactsGranted,
                actionLabel = "Request",
                onAction = onRequestRuntimePermissions
            )
            Spacer(Modifier.height(8.dp))
            CapabilityBadgeRow(
                title = "Do Not Disturb Access",
                detail = "Allows policy-permitted DND changes without a confirmation prompt",
                granted = caps.dndPolicyGranted,
                actionLabel = "Grant",
                onAction = onOpenDnd
            )
            Spacer(Modifier.height(8.dp))
            CapabilityBadgeRow(
                title = "Notifications",
                detail = "Displays the foreground session service notification",
                granted = caps.notificationsGranted,
                actionLabel = "Request",
                onAction = onRequestRuntimePermissions
            )
            Spacer(Modifier.height(8.dp))
            CapabilityBadgeRow(
                title = "Screen Visual Capture",
                detail = "MediaProjection screenshots for visual verification when Accessibility tree is sparse or requested",
                granted = caps.mediaProjectionActive,
                actionLabel = "Authorize",
                onAction = onRequestMediaProjection
            )
        }

        SectionCard {
            SectionTitle("Notes")
            Text(
                text = "Accessibility, overlay, and DND permissions are system settings: PhoneDex opens the relevant Android settings page. The MediaProjection authorization shows Android's screen-capture consent dialog.",
                style = MaterialTheme.typography.bodySmall,
                color = PhoneDexColors.TextSecondary
            )
            Text(
                text = "Screen visual capture is optional. Screen perception falls back to the Accessibility tree when MediaProjection is not authorized.",
                style = MaterialTheme.typography.bodySmall,
                color = PhoneDexColors.TextMuted
            )
        }

        Button(onClick = onRefresh) {
            Text("Refresh Capability Status")
        }
    }
}
