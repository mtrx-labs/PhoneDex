package com.phonedex.agent.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Hearing
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonedex.agent.gemini.ConnectionState
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.ApprovalPromptCard
import com.phonedex.agent.ui.components.InAppFloatingCapsule
import com.phonedex.agent.ui.components.LiveAgentOrb
import com.phonedex.agent.ui.theme.PhoneDexColors
import kotlinx.coroutines.flow.StateFlow

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiveSessionScreen(
    state: MainUiState,
    micLevel: StateFlow<Float>,
    onStartLiveSession: () -> Unit,
    onStopSession: () -> Unit,
    onPauseSession: () -> Unit,
    onResumeSession: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleWakeWord: () -> Unit,
    onSendText: (String) -> Unit,
    onApprove: (String, Boolean) -> Unit,
    onAnswerClarification: (String) -> Unit,
    onOpenPermissions: () -> Unit,
    onOpenGeminiConfig: () -> Unit,
    modifier: Modifier = Modifier
) {
    var instructionDraft by rememberSaveable { mutableStateOf("") }
    val session = state.session
    val isLive = session.connectionState == ConnectionState.CONNECTED ||
        session.connectionState == ConnectionState.CONNECTING ||
        session.connectionState == ConnectionState.RECONNECTING

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(PhoneDexColors.Obsidian)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        // Header strip: Brand + Screen Perception badge
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "PhoneDex",
                    style = MaterialTheme.typography.headlineSmall,
                    color = PhoneDexColors.TextPrimary
                )
                Text(
                    text = session.screenSummary?.let {
                        "${it.foregroundApp} • ${it.elements.size} nodes"
                    } ?: if (state.capabilities.accessibilityEnabled) {
                        "Accessibility active — waiting for screen snapshot"
                    } else {
                        "Waiting for Accessibility perception"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = PhoneDexColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = onToggleWakeWord,
                border = BorderStroke(
                    1.dp,
                    if (session.wakeWordActive) PhoneDexColors.MintAccent else PhoneDexColors.BorderHairline
                )
            ) {
                Icon(
                    imageVector = Icons.Rounded.Hearing,
                    contentDescription = null,
                    tint = if (session.wakeWordActive) PhoneDexColors.MintAccent else PhoneDexColors.TextSecondary,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = if (session.wakeWordActive) "Hey Phone: ON" else "Wake Word",
                    color = if (session.wakeWordActive) PhoneDexColors.MintAccent else PhoneDexColors.TextSecondary,
                    style = MaterialTheme.typography.labelMedium
                )
            }
        }

        // Readiness warnings only when critical setup is incomplete
        if (state.apiKey.isBlank() || !state.capabilities.accessibilityEnabled || !state.capabilities.micGranted) {
            Spacer(Modifier.height(10.dp))
            Surface(
                color = PhoneDexColors.SurfaceElevated,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, PhoneDexColors.AmberCaution.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = PhoneDexColors.AmberCaution
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        val missing = buildList {
                            if (state.apiKey.isBlank()) add("Gemini API Key")
                            if (!state.capabilities.accessibilityEnabled) add("Accessibility Service")
                            if (!state.capabilities.micGranted) add("Microphone")
                        }.joinToString(", ")
                        Text(
                            text = "Setup needed: $missing",
                            style = MaterialTheme.typography.labelMedium,
                            color = PhoneDexColors.TextPrimary
                        )
                        Text(
                            text = "Tap to configure before running live tasks.",
                            style = MaterialTheme.typography.bodySmall,
                            color = PhoneDexColors.TextSecondary
                        )
                    }
                    Button(
                        onClick = {
                            if (state.apiKey.isBlank()) onOpenGeminiConfig() else onOpenPermissions()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = PhoneDexColors.AmberCaution,
                            contentColor = PhoneDexColors.Obsidian
                        )
                    ) {
                        Text("Fix")
                    }
                }
            }
        }

        session.lastError?.let { err ->
            Spacer(Modifier.height(8.dp))
            Surface(
                color = PhoneDexColors.CoralError.copy(alpha = 0.14f),
                shape = RoundedCornerShape(12.dp),
                border = BorderStroke(1.dp, PhoneDexColors.CoralError.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.CoralError,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        // Primary Skydive-inspired Live Orb
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
        ) {
            LiveAgentOrb(
                sessionState = session.sessionState,
                micLevel = micLevel,
                isSpeaking = session.isAgentSpeaking,
                onPrimaryTap = {
                    if (isLive) onStopSession() else onStartLiveSession()
                }
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = if (isLive) {
                    "Live session active • Tap orb to stop, or speak anytime to interrupt"
                } else {
                    "Tap orb for Push-to-Talk or say \"Hey Phone\""
                },
                style = MaterialTheme.typography.bodySmall,
                color = PhoneDexColors.TextSecondary
            )
        }

        // Pending Approval or Clarification
        session.pendingApproval?.let { req ->
            ApprovalPromptCard(
                request = req,
                onApprove = { onApprove(req.requestId, true) },
                onReject = { onApprove(req.requestId, false) },
                modifier = Modifier.padding(bottom = 10.dp)
            )
        }

        session.clarificationQuestion?.let { question ->
            Surface(
                color = PhoneDexColors.SurfaceElevated,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, PhoneDexColors.SkyAccent.copy(alpha = 0.6f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 10.dp)
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text(question, style = MaterialTheme.typography.titleMedium, color = PhoneDexColors.TextPrimary)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        session.clarificationOptions.forEach { opt ->
                            AssistChip(
                                onClick = { onAnswerClarification(opt) },
                                label = { Text(opt) },
                                colors = AssistChipDefaults.assistChipColors(
                                    labelColor = PhoneDexColors.SkyAccent
                                )
                            )
                        }
                    }
                }
            }
        }

        // In-app floating capsule (always available as fallback + live control strip)
        if (isLive || session.sessionState != "idle") {
            InAppFloatingCapsule(
                sessionState = session.sessionState,
                currentTask = session.currentInstruction,
                currentAction = session.currentAction,
                isMuted = session.isMuted,
                onPause = onPauseSession,
                onResume = onResumeSession,
                onToggleMute = onToggleMute,
                onStop = onStopSession,
                modifier = Modifier.padding(bottom = 10.dp)
            )
        }

        // Quick real-world prompts when transcript is empty
        if (session.transcripts.isEmpty()) {
            Text(
                text = "Try an instruction",
                style = MaterialTheme.typography.labelMedium,
                color = PhoneDexColors.TextSecondary,
                modifier = Modifier.padding(bottom = 6.dp)
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                val samples = listOf(
                    "Open Settings and go to Bluetooth",
                    "Open WhatsApp and check unread chats",
                    "Turn on Do Not Disturb",
                    "Open Chrome and search for weather"
                )
                samples.forEach { prompt ->
                    Surface(
                        color = PhoneDexColors.SurfaceDark,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, PhoneDexColors.BorderHairline),
                        modifier = Modifier.clickable { onSendText(prompt) }
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.AutoAwesome,
                                contentDescription = null,
                                tint = PhoneDexColors.SkyAccent,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = prompt,
                                style = MaterialTheme.typography.bodySmall,
                                color = PhoneDexColors.TextPrimary
                            )
                        }
                    }
                }
            }
        }

        // Auto-scroll to the newest transcript only when the user is still at the
        // bottom. A manual scroll away from the bottom suppresses the jump until the
        // user returns to the bottom.
        val listState = rememberLazyListState()
        val transcriptCount = session.transcripts.size
        val totalItems = transcriptCount + (if (session.currentPlan != null) 1 else 0)
        val lastIndex = (totalItems - 1).coerceAtLeast(0)
        val atBottom by snapshotFlow {
            val info = listState.layoutInfo
            info.visibleItemsInfo.isNotEmpty() && info.visibleItemsInfo.last().index == info.totalItemsCount - 1
        }.collectAsStateWithLifecycle()

        LaunchedEffect(transcriptCount) {
            if (transcriptCount == 0 || !atBottom) return@LaunchedEffect
            listState.animateScrollToItem(lastIndex)
        }

        // Rolling live transcript & plan steps
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            session.currentPlan?.let { plan ->
                item(key = "plan-header") {
                    Surface(
                        color = PhoneDexColors.SurfaceDark,
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, PhoneDexColors.BorderHairline),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = "Active Task • Replans: ${plan.replanCount}",
                                style = MaterialTheme.typography.labelSmall,
                                color = PhoneDexColors.SkyAccent
                            )
                            Spacer(Modifier.height(4.dp))
                            plan.steps.forEach { step ->
                                Text(
                                    text = "[${step.status}] ${step.description}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = PhoneDexColors.TextPrimary
                                )
                            }
                        }
                    }
                }
            }

            items(session.transcripts, key = { it.id }) { turn ->
                val isUser = turn.speaker == "user"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                ) {
                    Surface(
                        color = if (isUser) PhoneDexColors.SurfaceElevated else PhoneDexColors.SurfaceDark,
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(
                            1.dp,
                            if (isUser) PhoneDexColors.SkyAccent.copy(alpha = 0.4f) else PhoneDexColors.BorderHairline
                        ),
                        modifier = Modifier.fillMaxWidth(0.88f)
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = if (isUser) "You" else "PhoneDex",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isUser) PhoneDexColors.SkyAccent else PhoneDexColors.MintAccent
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = turn.text,
                                style = MaterialTheme.typography.bodyMedium,
                                color = PhoneDexColors.TextPrimary
                            )
                        }
                    }
                }
            }
        }

        // Bottom text instruction bar
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = instructionDraft,
                onValueChange = { instructionDraft = it },
                placeholder = {
                    Text(
                        "Type an instruction or interrupt...",
                        color = PhoneDexColors.TextMuted
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        if (instructionDraft.isNotBlank()) {
                            onSendText(instructionDraft)
                            instructionDraft = ""
                        }
                    }
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = PhoneDexColors.SkyAccent,
                    unfocusedBorderColor = PhoneDexColors.BorderHairline,
                    focusedTextColor = PhoneDexColors.TextPrimary,
                    unfocusedTextColor = PhoneDexColors.TextPrimary,
                    focusedContainerColor = PhoneDexColors.SurfaceDark,
                    unfocusedContainerColor = PhoneDexColors.SurfaceDark
                ),
                shape = RoundedCornerShape(16.dp),
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            IconButton(
                onClick = {
                    if (instructionDraft.isNotBlank()) {
                        onSendText(instructionDraft)
                        instructionDraft = ""
                    }
                },
                modifier = Modifier
                    .size(48.dp)
                    .background(PhoneDexColors.SkyAccent, RoundedCornerShape(14.dp))
            ) {
                Icon(
                    imageVector = Icons.Rounded.Send,
                    contentDescription = "Send instruction",
                    tint = PhoneDexColors.Obsidian
                )
            }
        }
    }
}
