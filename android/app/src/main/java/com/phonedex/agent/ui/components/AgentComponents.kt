package com.phonedex.agent.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.MicOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.phonedex.agent.core.ConfirmationRequestDto
import com.phonedex.agent.core.PlanStepDto
import com.phonedex.agent.ui.PhaseTone
import com.phonedex.agent.ui.phaseToneColor
import com.phonedex.agent.ui.theme.CapsLabelStyle
import com.phonedex.agent.ui.theme.LocalReducedMotion
import com.phonedex.agent.ui.theme.MonoMetaStyle
import com.phonedex.agent.ui.theme.PhoneDexTheme
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition

@Composable
fun phaseColor(tone: PhaseTone): Color = phaseToneColor(tone, PhoneDexTheme.colors)

fun stateColor(state: String): Color = when (state) {
    "listening", "wake_listening" -> Color(0xFFC4F36B)
    "thinking" -> Color(0xFFC4F36B)
    "executing" -> Color(0xFFC4F36B)
    "awaiting_approval" -> Color(0xFFD9AE63)
    "completed" -> Color(0xFFA9D47A)
    "error" -> Color(0xFFE08A76)
    else -> Color(0xFF70736A)
}

/** Small live signal indicator. Animation only runs when active and motion is enabled. */
@Composable
fun SignalIndicator(
    active: Boolean,
    tone: Color,
    modifier: Modifier = Modifier,
    size: Dp = 8.dp
) {
    val reducedMotion = LocalReducedMotion.current
    if (active && !reducedMotion) {
        val transition = rememberInfiniteTransition(label = "signal")
        val pulse by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(1500, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "signalPulse"
        )
        Canvas(modifier = modifier.size(size * 2.6f)) {
            val radius = size.toPx() / 2f
            drawCircle(
                color = tone.copy(alpha = (1f - pulse) * 0.35f),
                radius = radius * (1f + pulse * 1.5f)
            )
            drawCircle(color = tone, radius = radius)
        }
    } else {
        Canvas(modifier = modifier.size(size * 2.6f)) {
            drawCircle(color = tone, radius = size.toPx() / 2f)
        }
    }
}

@Composable
fun StatusDot(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 8.dp
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(color)
    )
}

/** Pill treatment reserved for genuine status/live activity labels. */
@Composable
fun StatusBadge(
    label: String,
    tone: Color,
    modifier: Modifier = Modifier,
    live: Boolean = false
) {
    val colors = PhoneDexTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tone.copy(alpha = 0.13f))
            .border(1.dp, tone.copy(alpha = 0.42f), RoundedCornerShape(999.dp))
            .padding(horizontal = 9.dp, vertical = 4.dp)
    ) {
        if (live) {
            SignalIndicator(active = true, tone = tone, size = 5.dp)
            Spacer(Modifier.width(5.dp))
        } else {
            StatusDot(color = tone, size = 5.dp)
            Spacer(Modifier.width(5.dp))
        }
        Text(
            text = label.uppercase(),
            style = CapsLabelStyle,
            color = if (colors.isDark) tone else colors.textPrimary,
            maxLines = 1
        )
    }
}

@Composable
private fun Modifier.pressFeedback(
    interactionSource: MutableInteractionSource,
    enabled: Boolean
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val reducedMotion = LocalReducedMotion.current
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reducedMotion) 0.972f else 1f,
        animationSpec = tween(durationMillis = 90),
        label = "pressScale"
    )
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/**
 * The unmistakable primary action. Matte signal-lime plate with physical press feedback,
 * 8dp geometry, and a 52dp minimum touch height.
 */
@Composable
fun PrimaryActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    contentDescription: String? = null
) {
    val colors = PhoneDexTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val container = if (enabled) colors.accentFill else colors.elevated
    val content = if (enabled) colors.onAccent else colors.textMuted
    val shape = RoundedCornerShape(8.dp)
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(52.dp)
            .pressFeedback(interactionSource, enabled)
            .clip(shape)
            .background(container, shape)
            .border(1.dp, if (enabled) colors.accentFill else colors.border, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { if (contentDescription != null) this.contentDescription = contentDescription }
            .padding(horizontal = 18.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(18.dp)
            )
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun SecondaryActionButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    tone: Color? = null
) {
    val colors = PhoneDexTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    val content = tone ?: if (enabled) colors.textPrimary else colors.textMuted
    val shape = RoundedCornerShape(8.dp)
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(48.dp)
            .pressFeedback(interactionSource, enabled)
            .clip(shape)
            .background(colors.surface, shape)
            .border(1.dp, if (tone != null) tone.copy(alpha = 0.5f) else colors.border, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .padding(horizontal = 14.dp)
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(17.dp)
            )
            Spacer(Modifier.width(7.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Quiet 48dp icon control with a real touch target. */
@Composable
fun QuietIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color? = null,
    enabled: Boolean = true
) {
    val colors = PhoneDexTheme.colors
    val interactionSource = remember { MutableInteractionSource() }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(48.dp)
            .pressFeedback(interactionSource, enabled)
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { this.contentDescription = contentDescription }
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint ?: if (enabled) colors.textPrimary else colors.textMuted,
            modifier = Modifier.size(21.dp)
        )
    }
}

/** Compact text action used for trailing header controls such as Clear or All permissions. */
@Composable
fun QuietTextAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: Color? = null,
    enabled: Boolean = true
) {
    val colors = PhoneDexTheme.colors
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .height(44.dp)
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp)
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = tone ?: if (enabled) colors.accent else colors.textMuted
        )
    }
}

/**
 * Approval gate: shows what will happen, the target/recipient, exact content preview,
 * why approval is required, and explicit Reject/Approve controls.
 */
@Composable
fun ApprovalPromptCard(
    request: ConfirmationRequestDto,
    onApprove: () -> Unit,
    onReject: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = PhoneDexTheme.colors
    val shape = RoundedCornerShape(10.dp)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = shape,
        color = colors.elevated,
        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.62f))
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.Rounded.WarningAmber,
                    contentDescription = null,
                    tint = colors.warning,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "APPROVAL REQUIRED",
                    style = CapsLabelStyle,
                    color = colors.warning,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = request.riskLevel.uppercase(),
                    style = MonoMetaStyle,
                    color = colors.warning
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                text = request.actionName.replace('_', ' '),
                style = MaterialTheme.typography.labelMedium,
                color = colors.textSecondary
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = request.actionSummary,
                style = MaterialTheme.typography.titleMedium,
                color = colors.textPrimary
            )

            val targetParts = listOfNotNull(
                request.recipient?.takeIf { it.isNotBlank() }?.let { "Recipient: $it" },
                request.targetApp?.takeIf { it.isNotBlank() }?.let { "App: $it" }
            )
            if (targetParts.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = targetParts.joinToString("  ·  "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textPrimary
                )
            }

            request.messagePreview?.takeIf { it.isNotBlank() }?.let { preview ->
                Spacer(Modifier.height(10.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(colors.inset)
                        .border(1.dp, colors.border, RoundedCornerShape(6.dp))
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    Text(
                        text = "CONTENT PREVIEW",
                        style = CapsLabelStyle,
                        color = colors.textMuted
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.textPrimary
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            Text(
                text = "WHY APPROVAL IS NEEDED",
                style = CapsLabelStyle,
                color = colors.textMuted
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = request.details.ifBlank {
                    "This action matches a policy rule that requires explicit confirmation before it runs."
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )

            Spacer(Modifier.height(12.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                SecondaryActionButton(
                    text = "Reject",
                    onClick = onReject,
                    icon = Icons.Rounded.Close,
                    tone = colors.error,
                    modifier = Modifier.weight(1f)
                )
                PrimaryActionButton(
                    text = "Approve",
                    onClick = onApprove,
                    icon = Icons.Rounded.Check,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/**
 * In-app fallback of the Dynamic Island-style activity capsule. Collapsed it is a quiet pill
 * showing live signal + current action; expanded it exposes the live controls.
 */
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
    modifier: Modifier = Modifier,
    onInterrupt: () -> Unit = {},
    pendingApproval: ConfirmationRequestDto? = null,
    planSteps: List<PlanStepDto> = emptyList()
) {
    val colors = PhoneDexTheme.colors
    val reducedMotion = LocalReducedMotion.current
    var expanded by rememberSaveable { mutableStateOf(false) }
    val paused = sessionState == "paused"
    val phaseTone = when (sessionState) {
        "listening", "wake_listening", "thinking", "executing" -> PhaseTone.Accent
        "awaiting_approval" -> PhaseTone.Warning
        "error" -> PhaseTone.Error
        "completed" -> PhaseTone.Success
        else -> PhaseTone.Muted
    }
    val accent = phaseColor(phaseTone)
    val completedSteps = planSteps.filter { it.status == "completed" }.takeLast(3)

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (expanded) 12.dp else 26.dp))
            .background(colors.elevated)
            .border(
                1.dp,
                if (pendingApproval != null) colors.warning.copy(alpha = 0.65f) else colors.border,
                RoundedCornerShape(if (expanded) 12.dp else 26.dp)
            )
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(role = Role.Button) { expanded = !expanded }
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            SignalIndicator(
                active = !paused && sessionState != "idle" && sessionState != "completed",
                tone = accent,
                size = 6.dp
            )
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = currentAction ?: sessionState.replace('_', ' ').replaceFirstChar { it.uppercase() },
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = currentTask ?: if (pendingApproval != null) "Approval needed" else "Live activity",
                    style = MaterialTheme.typography.bodySmall,
                    color = if (pendingApproval != null) colors.warning else colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = if (expanded) Icons.Rounded.ExpandMore else Icons.Rounded.ExpandLess,
                contentDescription = if (expanded) "Collapse live controls" else "Expand live controls",
                tint = colors.textSecondary,
                modifier = Modifier.size(19.dp)
            )
        }

        AnimatedVisibility(
            visible = expanded,
            enter = if (reducedMotion) {
                androidx.compose.animation.EnterTransition.None
            } else {
                expandVertically(tween(170)) + fadeIn(tween(150))
            },
            exit = if (reducedMotion) {
                androidx.compose.animation.ExitTransition.None
            } else {
                shrinkVertically(tween(150)) + fadeOut(tween(100))
            }
        ) {
            Column(
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(colors.border)
                )
                Spacer(Modifier.height(10.dp))
                if (completedSteps.isNotEmpty()) {
                    Text("RECENT STEPS", style = CapsLabelStyle, color = colors.textMuted)
                    Spacer(Modifier.height(4.dp))
                    completedSteps.forEach { step ->
                        Text(
                            text = "✓ ${step.description}",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(vertical = 1.dp)
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    CapsuleControl(
                        icon = if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                        label = if (paused) "Resume" else "Pause",
                        onClick = if (paused) onResume else onPause,
                        modifier = Modifier.weight(1f)
                    )
                    CapsuleControl(
                        icon = Icons.Rounded.WarningAmber,
                        label = "Interrupt",
                        onClick = onInterrupt,
                        tone = colors.warning,
                        modifier = Modifier.weight(1f)
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    CapsuleControl(
                        icon = if (isMuted) Icons.Rounded.MicOff else Icons.Rounded.Mic,
                        label = if (isMuted) "Unmute" else "Mute",
                        onClick = onToggleMute,
                        tone = if (isMuted) colors.error else null,
                        modifier = Modifier.weight(1f)
                    )
                    CapsuleControl(
                        icon = Icons.Rounded.Stop,
                        label = "Stop",
                        onClick = onStop,
                        tone = colors.error,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

@Composable
private fun CapsuleControl(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tone: Color? = null
) {
    val colors = PhoneDexTheme.colors
    val content = tone ?: colors.textPrimary
    val interactionSource = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(6.dp)
    Row(
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .height(44.dp)
            .pressFeedback(interactionSource, true)
            .clip(shape)
            .background(colors.surface, shape)
            .border(1.dp, tone?.copy(alpha = 0.45f) ?: colors.border, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = LocalIndication.current,
                role = Role.Button,
                onClick = onClick
            )
            .semantics { contentDescription = "$label control" }
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = content,
            modifier = Modifier.size(15.dp)
        )
        Spacer(Modifier.width(5.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = content,
            maxLines = 1
        )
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
    val colors = PhoneDexTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(vertical = 11.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = if (enabled) colors.textPrimary else colors.textMuted
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) colors.textSecondary else colors.textMuted
            )
        }
        Spacer(Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = colors.onAccent,
                checkedTrackColor = colors.accent,
                checkedBorderColor = colors.accent,
                uncheckedThumbColor = colors.textSecondary,
                uncheckedTrackColor = colors.inset,
                uncheckedBorderColor = colors.borderStrong,
                disabledCheckedThumbColor = colors.textMuted,
                disabledCheckedTrackColor = colors.elevated,
                disabledUncheckedThumbColor = colors.textMuted,
                disabledUncheckedTrackColor = colors.inset,
                disabledUncheckedBorderColor = colors.border
            )
        )
    }
}

/**
 * Grouped capability row used on the Permissions screen and any capability checklist.
 */
@Composable
fun CapabilityBadgeRow(
    title: String,
    detail: String,
    granted: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = PhoneDexTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 9.dp)
    ) {
        StatusDot(
            color = if (granted) colors.success else colors.warning,
            size = 7.dp
        )
        Spacer(Modifier.width(11.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                color = colors.textPrimary
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
        Spacer(Modifier.width(8.dp))
        OutlinedButton(
            onClick = onAction,
            shape = RoundedCornerShape(6.dp),
            border = BorderStroke(
                1.dp,
                if (granted) colors.border else colors.warning.copy(alpha = 0.55f)
            ),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 10.dp),
            modifier = Modifier.height(36.dp)
        ) {
            Text(
                text = if (granted) "Active" else actionLabel,
                style = MaterialTheme.typography.labelMedium,
                color = if (granted) colors.textSecondary else colors.textPrimary
            )
        }
    }
}

/** Grouped settings destination row for the Settings hub. */
@Composable
fun SettingsEntryRow(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    status: String? = null,
    statusTone: Color? = null
) {
    val colors = PhoneDexTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 12.dp)
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(32.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(colors.inset)
                .border(1.dp, colors.border, RoundedCornerShape(6.dp))
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(17.dp)
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.textPrimary,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (status != null) {
                    Spacer(Modifier.width(8.dp))
                    StatusDot(color = statusTone ?: colors.textMuted, size = 6.dp)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = status.uppercase(),
                        style = MonoMetaStyle,
                        color = statusTone ?: colors.textMuted,
                        maxLines = 1
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
            )
        }
        Spacer(Modifier.width(6.dp))
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = colors.textMuted,
            modifier = Modifier.size(18.dp)
        )
    }
}

@Composable
fun ActivityTimelineRow(
    label: String,
    value: String,
    detail: String?,
    tone: Color,
    modifier: Modifier = Modifier
) {
    val colors = PhoneDexTheme.colors
    Row(
        verticalAlignment = Alignment.Top,
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.width(16.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            StatusDot(color = tone, size = 7.dp)
            Spacer(Modifier.height(3.dp))
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(20.dp)
                    .background(colors.border)
            )
        }
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = label.uppercase(),
                style = CapsLabelStyle,
                color = colors.textMuted
            )
            Spacer(Modifier.height(1.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            if (!detail.isNullOrBlank()) {
                Spacer(Modifier.height(1.dp))
                Text(
                    text = detail,
                    style = MonoMetaStyle,
                    color = colors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
