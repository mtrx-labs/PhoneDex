package com.phonedex.agent.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phonedex.agent.data.WakeWordSettings
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.PrimaryActionButton
import com.phonedex.agent.ui.components.SecondaryActionButton
import com.phonedex.agent.ui.components.SettingToggleRow
import com.phonedex.agent.ui.components.StatusBadge
import com.phonedex.agent.ui.theme.MonoMetaStyle
import com.phonedex.agent.ui.theme.PhoneDexTheme

@Composable
fun WakeWordConfigScreen(
    state: MainUiState,
    onUpdateSettings: (WakeWordSettings) -> Unit,
    onStartListener: () -> Unit,
    onStopListener: () -> Unit,
    onBack: () -> Unit
) {
    val colors = PhoneDexTheme.colors
    var enabled by remember { mutableStateOf(state.wakeWordSettings.enabled) }
    var phrase by remember { mutableStateOf(state.wakeWordSettings.phrase) }
    var sensitivity by remember { mutableStateOf(state.wakeWordSettings.sensitivityScore) }
    var threshold by remember { mutableStateOf(state.wakeWordSettings.triggerThreshold) }
    var pttFallback by remember { mutableStateOf(state.wakeWordSettings.pushToTalkFallback) }

    fun push(
        newEnabled: Boolean = enabled,
        newPhrase: String = phrase,
        newSensitivity: Float = sensitivity,
        newThreshold: Float = threshold,
        newPtt: Boolean = pttFallback
    ) {
        onUpdateSettings(
            WakeWordSettings(
                enabled = newEnabled,
                phrase = newPhrase.trim(),
                sensitivityScore = newSensitivity,
                triggerThreshold = newThreshold,
                pushToTalkFallback = newPtt
            )
        )
    }

    val session = state.session
    val sliderColors = SliderDefaults.colors(
        thumbColor = colors.accent,
        activeTrackColor = colors.accent,
        inactiveTrackColor = colors.elevated,
        activeTickColor = colors.onAccent,
        inactiveTickColor = colors.border
    )

    ScrollScreen {
        ScreenHeader(
            title = "Wake-Word Config",
            subtitle = "Local sherpa-onnx keyword spotting",
            onBack = onBack
        )

        SectionCard {
            SectionTitle("Listener status")
            InfoRow(
                label = "Model ready",
                value = if (session.wakeModelReady) "Yes" else "No",
                valueColor = if (session.wakeModelReady) colors.success else colors.warning
            )
            InfoRow(
                label = "Listening",
                value = if (session.wakeWordActive) "Active" else "Stopped",
                valueColor = if (session.wakeWordActive) colors.accent else colors.textSecondary
            )
            InfoRow(
                label = "Microphone",
                value = if (state.capabilities.micGranted) "Granted" else "Permission required",
                valueColor = if (state.capabilities.micGranted) colors.success else colors.error
            )
            session.lastError?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                StatusBadge(
                    label = if (session.wakeWordActive) "Listening now" else "Idle",
                    tone = if (session.wakeWordActive) colors.accent else colors.textMuted,
                    live = session.wakeWordActive
                )
                Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                PrimaryActionButton(
                    text = "Start Listening",
                    onClick = onStartListener,
                    enabled = !session.wakeWordActive,
                    modifier = Modifier.weight(1f)
                )
                SecondaryActionButton(
                    text = "Stop",
                    onClick = onStopListener,
                    enabled = session.wakeWordActive,
                    tone = colors.error,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        SectionCard {
            SectionTitle("Detection")
            SettingToggleRow(
                title = "Enable Wake Word",
                subtitle = "Listen locally for the trigger phrase when no live session is active",
                checked = enabled,
                onCheckedChange = {
                    enabled = it
                    push(newEnabled = it)
                }
            )
            HairlineDivider()
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = phrase,
                onValueChange = {
                    phrase = it
                    push(newPhrase = it)
                },
                label = { Text("Wake phrase") },
                singleLine = true,
                colors = phoneDexTextFieldColors(),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "SENSITIVITY SCORE  %.2f".format(sensitivity),
                style = MonoMetaStyle,
                color = colors.textSecondary
            )
            Slider(
                value = sensitivity,
                onValueChange = {
                    sensitivity = it
                    push(newSensitivity = it)
                },
                valueRange = 0.5f..3.0f,
                steps = 9,
                colors = sliderColors
            )
            Text(
                text = "TRIGGER THRESHOLD  %.2f".format(threshold),
                style = MonoMetaStyle,
                color = colors.textSecondary
            )
            Slider(
                value = threshold,
                onValueChange = {
                    threshold = it
                    push(newThreshold = it)
                },
                valueRange = 0.05f..0.6f,
                steps = 10,
                colors = sliderColors
            )
            HairlineDivider()
            SettingToggleRow(
                title = "Push-to-Talk Fallback",
                subtitle = "Allow tap-to-start and text instructions when wake word is unavailable",
                checked = pttFallback,
                onCheckedChange = {
                    pttFallback = it
                    push(newPtt = it)
                }
            )
        }

        Text(
            text = "Wake-word detection runs fully on-device with sherpa-onnx. The microphone is handed off to the Gemini Live session while a session is active.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.textMuted,
            modifier = Modifier.padding(horizontal = 2.dp)
        )
    }
}
