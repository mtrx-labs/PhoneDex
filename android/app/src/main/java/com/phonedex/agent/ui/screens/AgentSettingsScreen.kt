package com.phonedex.agent.ui.screens

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phonedex.agent.data.AgentSettings
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.SettingToggleRow
import com.phonedex.agent.ui.theme.MonoMetaStyle
import com.phonedex.agent.ui.theme.PhoneDexTheme
import kotlin.math.roundToInt

@Composable
fun AgentSettingsScreen(
    state: MainUiState,
    onUpdateSettings: (AgentSettings) -> Unit,
    onBack: () -> Unit
) {
    val colors = PhoneDexTheme.colors
    var autoScreenshot by remember { mutableStateOf(state.agentSettings.autoScreenshotOnSparseTree) }
    var annotations by remember { mutableStateOf(state.agentSettings.enableOverlayAnnotations) }
    var capsule by remember { mutableStateOf(state.agentSettings.enableFloatingCapsule) }
    var maxElements by remember { mutableStateOf(state.agentSettings.maxElementsInSummary) }
    var verifyDelay by remember { mutableStateOf(state.agentSettings.actionVerifyDelayMs) }

    fun push(
        newAutoScreenshot: Boolean = autoScreenshot,
        newAnnotations: Boolean = annotations,
        newCapsule: Boolean = capsule,
        newMaxElements: Int = maxElements,
        newVerifyDelay: Int = verifyDelay
    ) {
        onUpdateSettings(
            AgentSettings(
                autoScreenshotOnSparseTree = newAutoScreenshot,
                enableOverlayAnnotations = newAnnotations,
                enableFloatingCapsule = newCapsule,
                maxElementsInSummary = newMaxElements,
                actionVerifyDelayMs = newVerifyDelay
            )
        )
    }

    val sliderColors = SliderDefaults.colors(
        thumbColor = colors.accent,
        activeTrackColor = colors.accent,
        inactiveTrackColor = colors.elevated,
        activeTickColor = colors.onAccent,
        inactiveTickColor = colors.border
    )

    ScrollScreen {
        ScreenHeader(
            title = "Agent Settings",
            subtitle = "Perception, overlay, and verification behavior",
            onBack = onBack
        )

        SectionCard {
            SectionTitle("Perception & overlay")
            SettingToggleRow(
                title = "Auto Screenshot on Sparse Tree",
                subtitle = "Request a visual frame when the Accessibility tree lacks detail",
                checked = autoScreenshot,
                onCheckedChange = {
                    autoScreenshot = it
                    push(newAutoScreenshot = it)
                }
            )
            HairlineDivider()
            SettingToggleRow(
                title = "Overlay Annotations",
                subtitle = "Draw target frames, tap points, and scroll indicators over the screen",
                checked = annotations,
                onCheckedChange = {
                    annotations = it
                    push(newAnnotations = it)
                }
            )
            HairlineDivider()
            SettingToggleRow(
                title = "Floating Capsule",
                subtitle = "Show the persistent control capsule while a task or session is active",
                checked = capsule,
                onCheckedChange = {
                    capsule = it
                    push(newCapsule = it)
                }
            )
        }

        SectionCard {
            SectionTitle("Limits")
            Text(
                text = "MAX ELEMENTS IN SCREEN SUMMARY  $maxElements",
                style = MonoMetaStyle,
                color = colors.textSecondary
            )
            Slider(
                value = maxElements.toFloat(),
                onValueChange = {
                    maxElements = it.roundToInt()
                    push(newMaxElements = maxElements)
                },
                valueRange = 15f..100f,
                steps = 16,
                colors = sliderColors
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "POST-ACTION VERIFICATION DELAY  $verifyDelay ms",
                style = MonoMetaStyle,
                color = colors.textSecondary
            )
            Slider(
                value = verifyDelay.toFloat(),
                onValueChange = {
                    verifyDelay = it.roundToInt()
                    push(newVerifyDelay = verifyDelay)
                },
                valueRange = 100f..1000f,
                steps = 17,
                colors = sliderColors
            )
            Spacer(Modifier.height(4.dp))
            Text(
                text = "Lower delays make interactions faster; higher delays give the target app more time to render before verification.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted
            )
        }
    }
}
