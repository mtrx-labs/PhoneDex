package com.phonedex.agent.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Mic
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
import com.phonedex.agent.data.local.ConversationTurnEntity
import com.phonedex.agent.data.local.ExecutionRecordEntity
import com.phonedex.agent.ui.components.PrimaryActionButton
import com.phonedex.agent.ui.components.QuietTextAction
import com.phonedex.agent.ui.components.StatusDot
import com.phonedex.agent.ui.groupConversations
import com.phonedex.agent.ui.theme.CapsLabelStyle
import com.phonedex.agent.ui.theme.MonoMetaStyle
import com.phonedex.agent.ui.theme.PhoneDexTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(
    conversations: List<ConversationTurnEntity>,
    executions: List<ExecutionRecordEntity>,
    onClear: () -> Unit,
    onOpenLive: () -> Unit
) {
    val colors = PhoneDexTheme.colors
    val formatter = remember { SimpleDateFormat("MMM d · HH:mm", Locale.getDefault()) }
    val sessions = remember(conversations, executions) {
        groupConversations(conversations, executions)
    }
    var expandedSession by rememberSaveable { mutableStateOf<String?>(null) }

    ScrollScreen {
        ScreenHeader(
            title = "History",
            subtitle = if (conversations.isEmpty()) {
                "Saved conversation turns"
            } else {
                "${sessions.size} sessions · ${conversations.size} turns"
            },
            trailing = {
                if (conversations.isNotEmpty()) {
                    QuietTextAction(
                        text = "Clear",
                        onClick = onClear,
                        tone = colors.error
                    )
                }
            }
        )

        if (conversations.isEmpty()) {
            EmptyState(
                title = "No conversation history yet",
                detail = "Start a live session and speak or type an instruction. Saved turns and their session context appear here."
            )
            PrimaryActionButton(
                text = "Open Live Session",
                onClick = onOpenLive,
                icon = Icons.Rounded.Mic,
                modifier = Modifier.fillMaxWidth()
            )
        } else {
            SectionTitle("Conversation timeline")
            sessions.forEachIndexed { index, session ->
                val expanded = expandedSession == session.sessionId
                val sessionTurns = remember(conversations, session.sessionId) {
                    conversations
                        .filter { it.sessionId.ifBlank { "local-session" } == session.sessionId }
                        .sortedBy { it.timestampMs }
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) {
                            expandedSession = if (expanded) null else session.sessionId
                        }
                        .padding(vertical = 10.dp)
                ) {
                    Row(verticalAlignment = Alignment.Top) {
                        StatusDot(
                            color = if (expanded) colors.accent else colors.borderStrong,
                            size = 7.dp,
                            modifier = Modifier.padding(top = 5.dp)
                        )
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.Top) {
                                Text(
                                    text = session.title,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = colors.textPrimary,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = formatter.format(Date(session.lastTimestampMs)),
                                    style = MonoMetaStyle,
                                    color = colors.textMuted
                                )
                            }
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = session.lastPreview,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.textSecondary,
                                maxLines = if (expanded) 6 else 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    text = "${session.turnCount} ${if (session.turnCount == 1) "turn" else "turns"}" +
                                        (session.foregroundApp?.let { " · $it" } ?: ""),
                                    style = MonoMetaStyle,
                                    color = colors.textMuted,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (expanded) "Collapse" else "Details",
                                    style = CapsLabelStyle,
                                    color = if (expanded) colors.accent else colors.textMuted
                                )
                            }
                        }
                    }

                    if (expanded && sessionTurns.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 17.dp)
                        ) {
                            sessionTurns.forEachIndexed { turnIndex, turn ->
                                val isUser = turn.speaker == "user"
                                Row(
                                    verticalAlignment = Alignment.Top,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 5.dp)
                                ) {
                                    Text(
                                        text = if (isUser) "YOU" else "PHONEDEX",
                                        style = CapsLabelStyle,
                                        color = if (isUser) colors.textPrimary else colors.textSecondary,
                                        modifier = Modifier.width(74.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = turn.text,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.textPrimary
                                        )
                                        Spacer(Modifier.height(1.dp))
                                        Text(
                                            text = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                                                .format(Date(turn.timestampMs)),
                                            style = MonoMetaStyle,
                                            color = colors.textMuted
                                        )
                                    }
                                }
                                if (turnIndex != sessionTurns.lastIndex) {
                                    HairlineDivider()
                                }
                            }
                        }
                    }
                }
                if (index != sessions.lastIndex) {
                    HairlineDivider()
                }
            }
        }
    }
}
