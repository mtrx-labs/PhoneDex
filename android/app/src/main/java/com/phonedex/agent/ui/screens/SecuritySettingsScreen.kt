package com.phonedex.agent.ui.screens

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phonedex.agent.core.SecurityPolicyConfigDto
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.SettingToggleRow
import com.phonedex.agent.ui.theme.PhoneDexColors

@Composable
fun SecuritySettingsScreen(
    state: MainUiState,
    onUpdatePolicy: (SecurityPolicyConfigDto) -> Unit,
    onOpenExecutions: () -> Unit,
    onBack: () -> Unit
) {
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
            SectionTitle("Confirmation Requirements")
            SettingToggleRow(
                title = "Confirm Messages",
                subtitle = "Require explicit approval showing recipient and exact message text before sending",
                checked = policy.requireConfirmMessages,
                onCheckedChange = { checked ->
                    update { it.copy(requireConfirmMessages = checked) }
                }
            )
            SettingToggleRow(
                title = "Confirm Deletes",
                subtitle = "Require explicit approval before deleting data in apps",
                checked = policy.requireConfirmDeletes,
                onCheckedChange = { checked ->
                    update { it.copy(requireConfirmDeletes = checked) }
                }
            )
            SettingToggleRow(
                title = "Confirm Sharing",
                subtitle = "Require explicit approval before sharing content outside the current app",
                checked = policy.requireConfirmSharing,
                onCheckedChange = { checked ->
                    update { it.copy(requireConfirmSharing = checked) }
                }
            )
            SettingToggleRow(
                title = "Confirm Calls",
                subtitle = "Require explicit approval before placing phone or messaging-app calls",
                checked = policy.requireConfirmCalls,
                onCheckedChange = { checked ->
                    update { it.copy(requireConfirmCalls = checked) }
                }
            )
            SettingToggleRow(
                title = "Allow DND Without Confirmation",
                subtitle = "Do Not Disturb changes may proceed automatically when policy allows",
                checked = policy.allowDndWithoutConfirm,
                onCheckedChange = { checked ->
                    update { it.copy(allowDndWithoutConfirm = checked) }
                }
            )
        }

        SectionCard {
            SectionTitle("Immutable Safety Bans")
            Text(
                text = "Enforced in the Rust policy engine and cannot be disabled from the UI:",
                style = MaterialTheme.typography.bodySmall,
                color = PhoneDexColors.TextSecondary
            )
            listOf(
                "Payments, purchases, transfers, and financial transactions",
                "OTP, verification codes, and password entry",
                "Credential harvesting and account security changes",
                "Lock-screen, device-security, and permission-bypass attempts",
                "Data exfiltration to unknown destinations"
            ).forEach { item ->
                Text(
                    text = "• $item",
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.CoralError,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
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
                color = PhoneDexColors.TextSecondary
            )
            androidx.compose.foundation.layout.Spacer(Modifier.padding(top = 4.dp))
            androidx.compose.material3.TextButton(onClick = onOpenExecutions) {
                Text("Open Execution History", color = PhoneDexColors.SkyAccent)
            }
        }
    }
}
