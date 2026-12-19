package com.phonedex.agent.ui.screens

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.CapabilityBadgeRow
import com.phonedex.agent.ui.components.PrimaryActionButton
import com.phonedex.agent.ui.components.SecondaryActionButton
import com.phonedex.agent.ui.theme.PhoneDexTheme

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
    val colors = PhoneDexTheme.colors
    val caps = state.capabilities

    ScrollScreen {
        ScreenHeader(
            title = "Permissions",
            subtitle = "Capabilities and system authorizations",
            onBack = onBack
        )

        SectionCard {
            SectionTitle("Runtime permissions")
            Text(
                text = "Android prompts for microphone, contacts, and notification access. Contact access is only used when a task asks you to search or message a contact.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            Spacer(Modifier.height(10.dp))
            PrimaryActionButton(
                text = "Request Runtime Permissions",
                onClick = onRequestRuntimePermissions,
                modifier = Modifier.fillMaxWidth()
            )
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
            HairlineDivider()
            CapabilityBadgeRow(
                title = "System Overlay",
                detail = "Shows the floating capsule and visual annotations over other apps",
                granted = caps.overlayGranted,
                actionLabel = "Grant",
                onAction = onOpenOverlay
            )
            HairlineDivider()
            CapabilityBadgeRow(
                title = "Microphone",
                detail = if (caps.micGranted) "Granted for voice session and wake word"
                else "Not granted — tap Request Runtime Permissions or open app settings",
                granted = caps.micGranted,
                actionLabel = "Request",
                onAction = onRequestRuntimePermissions
            )
            HairlineDivider()
            CapabilityBadgeRow(
                title = "Contacts",
                detail = if (caps.contactsGranted) "Granted for contact search tasks" else "Optional — needed for contact-based messaging and calls",
                granted = caps.contactsGranted,
                actionLabel = "Request",
                onAction = onRequestRuntimePermissions
            )
            HairlineDivider()
            CapabilityBadgeRow(
                title = "Do Not Disturb Access",
                detail = "Allows policy-permitted DND changes without a confirmation prompt",
                granted = caps.dndPolicyGranted,
                actionLabel = "Grant",
                onAction = onOpenDnd
            )
            HairlineDivider()
            CapabilityBadgeRow(
                title = "Notifications",
                detail = "Displays the foreground session service notification",
                granted = caps.notificationsGranted,
                actionLabel = "Request",
                onAction = onRequestRuntimePermissions
            )
            HairlineDivider()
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
                color = colors.textSecondary
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Screen visual capture is optional. Screen perception falls back to the Accessibility tree when MediaProjection is not authorized.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted
            )
        }

        SecondaryActionButton(
            text = "Refresh Capability Status",
            onClick = onRefresh,
            modifier = Modifier.fillMaxWidth()
        )
    }
}
