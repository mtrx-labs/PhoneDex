package com.phonedex.agent.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phonedex.agent.core.SecurityPolicyConfigDto
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.SecondaryActionButton
import com.phonedex.agent.ui.components.SettingToggleRow
import com.phonedex.agent.ui.theme.PhoneDexTheme

@Composable
fun SecuritySettingsScreen(
    state: MainUiState,
    onUpdatePolicy: (SecurityPolicyConfigDto) -> Unit,
    onOpenExecutions: () -> Unit,
    onBack: () -> Unit
) {
    val colors = PhoneDexTheme.colors
    val policy = state.securityPolicy

    fun update(transform: (SecurityPolicyConfigDto) -> SecurityPolicyConfigDto) {
        onUpdatePolicy(transform(policy).copy(enforceImmutableSafetyBans = true))
    }

    ScrollScreen {
        ScreenHeader(
            title = "Security Settings",
            subtitle = "Deterministic policy gates for agent actions",
            onBack = onBack
        )

        SectionCard {
            SectionTitle("Confirmation requirements")
            SettingToggleRow(
                title = "Confirm Messages",
                subtitle = "Require explicit approval showing recipient and exact message text before sending",
                checked = policy.requireConfirmMessages,
                onCheckedChange = { checked ->
                    update { it.copy(requireConfirmMessages = checked) }
                }
            )
            HairlineDivider()
            SettingToggleRow(
                title = "Confirm Deletes",
                subtitle = "Require explicit approval before deleting data in apps",
                checked = policy.requireConfirmDeletes,
                onCheckedChange = { checked ->
                    update { it.copy(requireConfirmDeletes = checked) }
                }
            )
            HairlineDivider()
            SettingToggleRow(
                title = "Confirm Sharing",
                subtitle = "Require explicit approval before sharing content outside the current app",
                checked = policy.requireConfirmSharing,
                onCheckedChange = { checked ->
                    update { it.copy(requireConfirmSharing = checked) }
                }
            )
            HairlineDivider()
            SettingToggleRow(
                title = "Confirm Calls",
                subtitle = "Require explicit approval before placing phone or messaging-app calls",
                checked = policy.requireConfirmCalls,
                onCheckedChange = { checked ->
                    update { it.copy(requireConfirmCalls = checked) }
                }
            )
            HairlineDivider()
            SettingToggleRow(
                title = "Allow DND Without Confirmation",
                subtitle = "Do Not Disturb changes may proceed automatically when policy allows",
                checked = policy.allowDndWithoutConfirm,
                onCheckedChange = { checked ->
                    update { it.copy(allowDndWithoutConfirm = checked) }
                }
            )
        }

        SectionCard(accent = colors.error) {
            SectionTitle("Immutable safety bans")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = colors.error,
                    modifier = Modifier.padding(end = 6.dp).width(16.dp)
                )
                Text(
                    text = "Enforced in the Rust policy engine and cannot be disabled from the UI.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textSecondary,
                    modifier = Modifier.weight(1f)
                )
            }
            Spacer(Modifier.height(8.dp))
            listOf(
                "Payments, purchases, transfers, and financial transactions",
                "OTP, verification codes, and password entry",
                "Credential harvesting and account security changes",
                "Lock-screen, device-security, and permission-bypass attempts",
                "Data exfiltration to unknown destinations"
            ).forEach { item ->
                Row(
                    verticalAlignment = Alignment.Top,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 3.dp)
                ) {
                    Text(
                        text = "—",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = item,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            HairlineDivider()
            SettingToggleRow(
                title = "Immutable Safety Bans Enabled",
                subtitle = "Always enforced by the deterministic policy layer",
                checked = policy.enforceImmutableSafetyBans,
                onCheckedChange = {},
                enabled = false
            )
        }

        SectionCard {
            SectionTitle("Audit")
            Text(
                text = "Every policy decision and executed action is recorded locally and shown in Execution History.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
            Spacer(Modifier.height(10.dp))
            SecondaryActionButton(
                text = "Open Execution History",
                onClick = onOpenExecutions,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
