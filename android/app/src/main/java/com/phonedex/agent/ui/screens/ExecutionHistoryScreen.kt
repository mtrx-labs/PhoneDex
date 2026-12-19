package com.phonedex.agent.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.phonedex.agent.ui.ExecutionOutcome
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.QuietTextAction
import com.phonedex.agent.ui.components.StatusBadge
import com.phonedex.agent.ui.components.StatusDot
import com.phonedex.agent.ui.components.phaseColor
import com.phonedex.agent.ui.executionOutcome
import com.phonedex.agent.ui.executionOutcomeTone
import com.phonedex.agent.ui.executionSessionDurationMs
import com.phonedex.agent.ui.theme.CapsLabelStyle
import com.phonedex.agent.ui.theme.MonoMetaStyle
import com.phonedex.agent.ui.theme.PhoneDexTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ExecutionHistoryScreen(
    state: MainUiState,
    onClear: () -> Unit,
    onBack: () -> Unit
) {
    val colors = PhoneDexTheme.colors
    val formatter = remember { SimpleDateFormat("MMM d · HH:mm:ss", Locale.getDefault()) }
    val records = remember(state.savedExecutions) {
        state.savedExecutions.sortedByDescending { it.timestampMs }
    }
    var expandedId by rememberSaveable { mutableStateOf<String?>(null) }
    val audits = state.session.recentAudits

    ScrollScreen {
        ScreenHeader(
            title = "Executions",
            subtitle = if (records.isEmpty()) {
                "Recorded actions and policy decisions"
            } else {
                "${records.size} recorded actions · ${records.map { it.sessionId }.distinct().size} sessions"
            },
            onBack = onBack,
            trailing = {
                if (records.isNotEmpty()) {
                    QuietTextAction(
                        text = "Clear",
                        onClick = onClear,
                        tone = colors.error
                    )
                }
            }
        )

        if (records.isEmpty() && audits.isEmpty()) {
            EmptyState(
                title = "No executions recorded",
                detail = "Actions performed by the agent, their policy decisions, and verification outcomes will appear here for audit."
            )
        }

        if (records.isNotEmpty()) {
            SectionTitle("Recorded executions")
            records.forEachIndexed { index, record ->
                val outcome = executionOutcome(record)
                val tone = phaseColor(executionOutcomeTone(outcome))
                val expanded = expandedId == record.id
                val spanMs = executionSessionDurationMs(records, record.sessionId)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) {
                            expandedId = if (expanded) null else record.id
                        }
                        .padding(vertical = 10.dp)
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        StatusDot(
                            color = tone,
                            size = 7.dp,
                            modifier = Modifier.padding(top = 5.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = record.category.replace('_', ' ').uppercase(),
                                    style = CapsLabelStyle,
                                    color = colors.textMuted,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = formatter.format(Date(record.timestampMs)),
                                    style = MonoMetaStyle,
                                    color = colors.textMuted
                                )
                            }
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = record.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = colors.textPrimary
                            )
                            Spacer(Modifier.height(3.dp))
                            Text(
                                text = record.details,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                maxLines = if (expanded) Int.MAX_VALUE else 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                StatusBadge(
                                    label = outcome.label,
                                    tone = tone,
                                    live = false
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = buildList {
                                        record.policyDecision?.takeIf { it.isNotBlank() }?.let { add("policy $it") }
                                        record.foregroundApp?.takeIf { it.isNotBlank() }?.let { add("app $it") }
                                        record.screenVersion?.let { add("screen v$it") }
                                        spanMs?.let { add("session ${it / 1000}s") }
                                    }.joinToString(" · ").ifBlank { "no extra metadata" },
                                    style = MonoMetaStyle,
                                    color = colors.textMuted,
                                    maxLines = if (expanded) 3 else 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                            if (record.success == false) {
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    text = "FAILED · review error context in details above",
                                    style = CapsLabelStyle,
                                    color = colors.error
                                )
                            }
                        }
                    }
                }
                if (index != records.lastIndex) {
                    HairlineDivider()
                }
            }
        }

        if (audits.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            SectionTitle("Current session audit trail")
            audits.forEachIndexed { index, entry ->
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = entry.category.replace('_', ' ').uppercase(),
                            style = CapsLabelStyle,
                            color = colors.textMuted,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = entry.timestamp,
                            style = MonoMetaStyle,
                            color = colors.textMuted
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = entry.title,
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.textPrimary
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = entry.details,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textSecondary
                    )
                    val meta = listOfNotNull(
                        entry.foregroundApp?.takeIf { it.isNotBlank() }?.let { "app $it" },
                        entry.policyDecision?.takeIf { it.isNotBlank() }?.let { "policy $it" },
                        entry.success?.let { if (it) "success" else "failed" }
                    )
                    if (meta.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = meta.joinToString(" · "),
                            style = MonoMetaStyle,
                            color = if (entry.success == false) colors.error else colors.textMuted
                        )
                    }
                }
                if (index != audits.lastIndex) {
                    HairlineDivider()
                }
            }
        }
    }
}
