package com.phonedex.agent.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.phonedex.agent.data.WakeWordSettings
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.SettingToggleRow
import com.phonedex.agent.ui.theme.PhoneDexColors

@Composable
fun WakeWordConfigScreen(
    state: MainUiState,
    onUpdateSettings: (WakeWordSettings) -> Unit,
    onStartListener: () -> Unit,
    onStopListener: () -> Unit,
    onBack: () -> Unit
) {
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

    ScrollScreen {
        ScreenHeader(
            title = "Wake-Word Config",
            subtitle = "Local sherpa-onnx keyword spotting",
            onBack = onBack
        )

        SectionCard {
            SectionTitle("Listener Status")
            InfoRow(
                label = "Model ready",
                value = if (session.wakeModelReady) "Yes" else "No",
                valueColor = if (session.wakeModelReady) PhoneDexColors.EmeraldSuccess else PhoneDexColors.AmberCaution
            )
            InfoRow(
                label = "Listening",
                value = if (session.wakeWordActive) "Active" else "Stopped",
                valueColor = if (session.wakeWordActive) PhoneDexColors.MintAccent else PhoneDexColors.TextSecondary
            )
            InfoRow(
                label = "Microphone",
                value = if (state.capabilities.micGranted) "Granted" else "Permission required",
                valueColor = if (state.capabilities.micGranted) PhoneDexColors.EmeraldSuccess else PhoneDexColors.CoralError
            )
            session.lastError?.let {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.CoralError
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    onClick = onStartListener,
                    enabled = !session.wakeWordActive,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PhoneDexColors.MintAccent,
                        contentColor = PhoneDexColors.Obsidian
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Start Listening")
                }
                OutlinedButton(
                    onClick = onStopListener,
                    enabled = session.wakeWordActive,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Stop", color = PhoneDexColors.TextPrimary)
                }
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
            OutlinedTextField(
                value = phrase,
                onValueChange = {
                    phrase = it
                    push(newPhrase = it)
                },
                label = { Text("Wake phrase") },
                singleLine = true,
                colors = phoneDexTextFieldColors(),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Sensitivity score: %.2f".format(sensitivity),
                style = MaterialTheme.typography.bodySmall,
                color = PhoneDexColors.TextSecondary
            )
            Slider(
                value = sensitivity,
                onValueChange = {
                    sensitivity = it
                    push(newSensitivity = it)
                },
                valueRange = 0.5f..3.0f,
                steps = 9
            )
            Text(
                text = "Trigger threshold: %.2f".format(threshold),
                style = MaterialTheme.typography.bodySmall,
                color = PhoneDexColors.TextSecondary
            )
            Slider(
                value = threshold,
                onValueChange = {
                    threshold = it
                    push(newThreshold = it)
                },
                valueRange = 0.05f..0.6f,
                steps = 10
            )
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
            color = PhoneDexColors.TextMuted
        )
    }
}
