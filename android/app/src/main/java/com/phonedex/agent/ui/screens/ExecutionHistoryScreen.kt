package com.phonedex.agent.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.theme.PhoneDexColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ExecutionHistoryScreen(
    state: MainUiState,
    onClear: () -> Unit,
    onBack: () -> Unit
) {
    val formatter = remember { SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()) }
    val records = state.savedExecutions

    ScrollScreen {
        ScreenHeader(
            title = "Execution History",
            subtitle = "${records.size} recorded actions and policy decisions",
            onBack = onBack,
            trailing = {
                if (records.isNotEmpty()) {
                    TextButton(onClick = onClear) {
                        Text("Clear", color = PhoneDexColors.CoralError)
                    }
                }
            }
        )

        if (records.isEmpty() && state.session.recentAudits.isEmpty()) {
            EmptyState(
                title = "No executions recorded",
                detail = "Actions performed by the agent and their policy decisions will appear here for audit."
            )
        } else {
            records.forEach { record ->
                val successColor = when (record.success) {
                    true -> PhoneDexColors.EmeraldSuccess
                    false -> PhoneDexColors.CoralError
                    null -> PhoneDexColors.TextSecondary
                }
                Surface(
                    color = PhoneDexColors.SurfaceDark,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(
                        1.dp,
                        if (record.success == false) PhoneDexColors.CoralError.copy(alpha = 0.4f)
                        else PhoneDexColors.BorderHairline
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    androidx.compose.foundation.layout.Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = record.category.uppercase(),
                                style = MaterialTheme.typography.labelSmall,
                                color = PhoneDexColors.SkyAccent,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = formatter.format(Date(record.timestampMs)),
                                style = MaterialTheme.typography.labelSmall,
                                color = PhoneDexColors.TextMuted
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = record.title,
                            style = MaterialTheme.typography.titleMedium,
                            color = PhoneDexColors.TextPrimary
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = record.details,
                            style = MaterialTheme.typography.bodySmall,
                            color = PhoneDexColors.TextSecondary
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            record.policyDecision?.let {
                                Text(
                                    text = "policy: $it",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = PhoneDexColors.AmberCaution
                                )
                            }
                            record.success?.let {
                                Text(
                                    text = if (it) "success" else "failed",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = successColor
                                )
                            }
                            record.foregroundApp?.let {
                                Text(
                                    text = "app: $it",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = PhoneDexColors.TextMuted
                                )
                            }
                        }
                    }
                }
            }
        }

        if (state.session.recentAudits.isNotEmpty()) {
            SectionTitle("Current Session Audit Trail", modifier = Modifier.padding(top = 4.dp))
            state.session.recentAudits.forEach { entry ->
                SectionCard {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "${entry.category} • ${entry.title}",
                            style = MaterialTheme.typography.labelMedium,
                            color = PhoneDexColors.SkyAccent
                        )
                        Text(
                            text = entry.timestamp,
                            style = MaterialTheme.typography.labelSmall,
                            color = PhoneDexColors.TextMuted
                        )
                    }
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = entry.details,
                        style = MaterialTheme.typography.bodySmall,
                        color = PhoneDexColors.TextSecondary
                    )
                    if (entry.policyDecision != null || entry.success != null) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = listOfNotNull(
                                entry.policyDecision?.let { "policy: $it" },
                                entry.success?.let { if (it) "success" else "failed" }
                            ).joinToString(" • "),
                            style = MaterialTheme.typography.labelSmall,
                            color = PhoneDexColors.TextMuted
                        )
                    }
                }
            }
        }
    }
}
