package com.phonedex.agent.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.phonedex.agent.data.local.ConversationTurnEntity
import com.phonedex.agent.ui.theme.PhoneDexColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun HistoryScreen(
    conversations: List<ConversationTurnEntity>,
    onClear: () -> Unit,
    onOpenLive: () -> Unit
) {
    val formatter = rememberFormatter()
    ScrollScreen {
        ScreenHeader(
            title = "Conversation History",
            subtitle = "${conversations.size} saved turns",
            trailing = {
                if (conversations.isNotEmpty()) {
                    TextButton(onClick = onClear) {
                        Text("Clear", color = PhoneDexColors.CoralError)
                    }
                }
            }
        )
        if (conversations.isEmpty()) {
            EmptyState(
                title = "No conversations yet",
                detail = "Start a live session and speak or type an instruction. Saved turns appear here."
            )
            Button(
                onClick = onOpenLive,
                colors = ButtonDefaults.buttonColors(
                    containerColor = PhoneDexColors.SkyAccent,
                    contentColor = PhoneDexColors.Obsidian
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Open Live Session")
            }
        } else {
            conversations.forEach { turn ->
                val isUser = turn.speaker == "user"
                Surface(
                    color = PhoneDexColors.SurfaceDark,
                    shape = RoundedCornerShape(16.dp),
                    border = BorderStroke(
                        1.dp,
                        if (isUser) PhoneDexColors.SkyAccent.copy(alpha = 0.35f)
                        else PhoneDexColors.BorderHairline
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = if (isUser) "You" else "PhoneDex",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isUser) PhoneDexColors.SkyAccent else PhoneDexColors.MintAccent,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = formatter.format(Date(turn.timestampMs)),
                                style = MaterialTheme.typography.labelSmall,
                                color = PhoneDexColors.TextMuted
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = turn.text,
                            style = MaterialTheme.typography.bodyMedium,
                            color = PhoneDexColors.TextPrimary
                        )
                        if (turn.sessionId.isNotBlank()) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = "session ${turn.sessionId.take(12)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = PhoneDexColors.TextMuted
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rememberFormatter(): SimpleDateFormat {
    return androidx.compose.runtime.remember {
        SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault())
    }
}
