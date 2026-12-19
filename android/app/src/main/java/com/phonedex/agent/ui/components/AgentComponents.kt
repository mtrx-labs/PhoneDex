package com.phonedex.agent.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.phonedex.agent.core.ConfirmationRequestDto
import com.phonedex.agent.ui.theme.PhoneDexColors
import kotlinx.coroutines.flow.StateFlow

fun stateColor(state: String): Color = when (state) {
    "listening", "wake_listening" -> PhoneDexColors.MintAccent
    "thinking" -> PhoneDexColors.SkyAccent
    "executing" -> Color(0xFF60A5FA)
    "awaiting_approval" -> PhoneDexColors.AmberCaution
    "completed" -> PhoneDexColors.EmeraldSuccess
    "error" -> PhoneDexColors.CoralError
    else -> PhoneDexColors.TextMuted
}

@Composable
fun LiveAgentOrb(
    sessionState: String,
    micLevelFlow: StateFlow<Float>,
    isSpeaking: Boolean,
    onPrimaryTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val activeColor = stateColor(sessionState)
    val transition = rememberInfiniteTransition(label = "orb")
    val pulse = transition.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(
            animation = tween(1100, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(136.dp)
            .clip(CircleShape)
            .clickable(onClick = onPrimaryTap)
    ) {
        // Isolated telemetry halo: only this composable collects micLevelFlow so
        // microphone updates never recompose the outer orb label or parent screens.
        LiveMicTelemetryHalo(
            micLevelFlow = micLevelFlow,
            activeColor = activeColor,
            isSpeaking = isSpeaking,
            pulse = pulse
        )
        Canvas(modifier = Modifier.size(136.dp)) {
            val baseR = size.minDimension / 2f
            drawCircle(
                color = activeColor.copy(alpha = 0.55f),
                radius = baseR * 0.72f * pulse.value,
                style = Stroke(width = 3.dp.toPx())
            )
            drawCircle(
                color = PhoneDexColors.SurfaceElevated,
                radius = baseR * 0.54f
            )
            drawCircle(
                color = activeColor,
                radius = baseR * 0.54f,
                style = Stroke(width = 2.dp.toPx())
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                imageVector = Icons.Rounded.Mic,
                contentDescription = "Toggle live agent session",
                tint = activeColor,
                modifier = Modifier.size(28.dp)
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = sessionState.replace('_', ' ').uppercase(),
                style = MaterialTheme.typography.labelSmall,
                color = activeColor
            )
        }
    }
}

@Composable
private fun LiveMicTelemetryHalo(
    micLevelFlow: StateFlow<Float>,
    activeColor: Color,
    isSpeaking: Boolean,
    pulse: State<Float>
) {
    val micLevel by micLevelFlow.collectAsStateWithLifecycle()
    val dynamicBoost = 1f + (micLevel.coerceIn(0f, 1f) * 0.25f) + if (isSpeaking) 0.08f else 0f
    Canvas(modifier = Modifier.size(136.dp)) {
        val baseR = size.minDimension / 2f
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    activeColor.copy(alpha = 0.30f),
                    activeColor.copy(alpha = 0.05f),
                    Color.Transparent
                )
            ),
            radius = baseR * pulse.value * dynamicBoost
        )
    }
}

@Composable
fun ApprovalPromptCard(
    request: ConfirmationRequestDto,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = Color(0xFF1B1912),
        border = BorderStroke(1.dp, PhoneDexColors.AmberCaution.copy(alpha = 0.7f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = "Approval Required • ${request.riskLevel.uppercase()}",
                style = MaterialTheme.typography.labelMedium,
                color = PhoneDexColors.AmberCaution
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = request.actionSummary,
                style = MaterialTheme.typography.titleMedium,
                color = PhoneDexColors.TextPrimary
            )
            request.recipient?.let {
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Recipient: $it",
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.TextPrimary,
                    fontWeight = FontWeight.Medium
                )
            }
            request.messagePreview?.let {
                Spacer(modifier = Modifier.height(4.dp))
                Surface(
                    color = PhoneDexColors.Obsidian,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, PhoneDexColors.BorderHairline)
                ) {
                    Text(
                        text = "\"$it\"",
                        style = MaterialTheme.typography.bodyMedium,
                        color = PhoneDexColors.SkyAccent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(10.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = request.details,
                style = MaterialTheme.typography.bodySmall,
                color = PhoneDexColors.TextSecondary
            )
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                OutlinedButton(
                    onClick = onReject,
                    modifier = Modifier.weight(1f),
                    border = BorderStroke(1.dp, PhoneDexColors.CoralError.copy(alpha = 0.6f))
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = null, tint = PhoneDexColors.CoralError)
                    Spacer(Modifier.width(6.dp))
                    Text("Reject", color = PhoneDexColors.CoralError)
                }
                Button(
                    onClick = onApprove,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PhoneDexColors.EmeraldSuccess,
                        contentColor = PhoneDexColors.Obsidian
                    )
                ) {
                    Icon(Icons.Rounded.Check, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("Approve")
                }
            }
        }
    }
}

@Composable
fun InAppFloatingCapsule(
    sessionState: String,
    currentTask: String?,
    currentAction: String?,
    isMuted: Boolean,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onToggleMute: () -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val accent = stateColor(sessionState)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = PhoneDexColors.SurfaceElevated,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f))
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(accent)
            )
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = currentTask ?: "Session Active",
                    style = MaterialTheme.typography.labelMedium,
                    color = PhoneDexColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = currentAction ?: sessionState.replace('_', ' '),
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onToggleMute) {
                Icon(
                    imageVector = if (isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                    contentDescription = if (isMuted) "Unmute microphone" else "Mute microphone",
                    tint = if (isMuted) PhoneDexColors.CoralError else PhoneDexColors.TextPrimary
                )
            }
            IconButton(
                onClick = if (sessionState == "paused") onResume else onPause
            ) {
                Icon(
                    imageVector = if (sessionState == "paused") Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    contentDescription = if (sessionState == "paused") "Resume" else "Pause",
                    tint = PhoneDexColors.TextPrimary
                )
            }
            IconButton(onClick = onStop) {
                Icon(
                    imageVector = Icons.Rounded.Stop,
                    contentDescription = "Stop session",
                    tint = PhoneDexColors.CoralError
                )
            }
        }
    }
}

@Composable
fun SettingToggleRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(vertical = 10.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = PhoneDexColors.TextPrimary
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = PhoneDexColors.TextSecondary
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

@Composable
fun CapabilityBadgeRow(
    title: String,
    detail: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .border(
                width = 1.dp,
                color = if (granted) PhoneDexColors.BorderHairline else PhoneDexColors.AmberCaution.copy(alpha = 0.5f),
                shape = RoundedCornerShape(14.dp)
            )
            .background(PhoneDexColors.SurfaceDark, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(10.dp)
                .clip(CircleShape)
                .background(if (granted) PhoneDexColors.EmeraldSuccess else PhoneDexColors.AmberCaution)
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = PhoneDexColors.TextPrimary)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = PhoneDexColors.TextSecondary)
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(onClick = onAction) {
            Text(if (granted) "Active" else actionLabel)
        }
    }
}
