package com.phonedex.agent.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.phonedex.agent.data.GeminiSettings
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.SettingToggleRow
import com.phonedex.agent.ui.theme.PhoneDexColors

@Composable
fun GeminiConfigScreen(
    state: MainUiState,
    onSaveApiKey: (String) -> Boolean,
    onUpdateSettings: (GeminiSettings) -> Unit,
    onBack: () -> Unit
) {
    var apiKeyDraft by remember { mutableStateOf(state.apiKey) }
    var apiKeySaved by remember { mutableStateOf(false) }
    var apiKeySaveFailed by remember { mutableStateOf(false) }
    var model by remember { mutableStateOf(state.geminiSettings.model) }
    var voice by remember { mutableStateOf(state.geminiSettings.voiceName) }
    var thinking by remember { mutableStateOf(state.geminiSettings.thinkingLevel) }
    var sendFrames by remember { mutableStateOf(state.geminiSettings.sendVisualFrames) }
    var systemPrompt by remember { mutableStateOf(state.geminiSettings.customSystemPrompt) }

    fun pushSettings(
        newModel: String = model,
        newVoice: String = voice,
        newThinking: String = thinking,
        newSendFrames: Boolean = sendFrames,
        newPrompt: String = systemPrompt
    ) {
        onUpdateSettings(
            GeminiSettings(
                model = newModel.trim(),
                voiceName = newVoice.trim(),
                thinkingLevel = newThinking,
                sendVisualFrames = newSendFrames,
                visualFrameIntervalMs = state.geminiSettings.visualFrameIntervalMs,
                customSystemPrompt = newPrompt
            )
        )
    }

    ScrollScreen {
        ScreenHeader(
            title = "Gemini Config",
            subtitle = "Gemini Live API session parameters",
            onBack = onBack
        )

        SectionCard {
            SectionTitle("API Key")
            Text(
                text = "Stored in encrypted SharedPreferences on this device and used directly for the Gemini Live WebSocket.",
                style = MaterialTheme.typography.bodySmall,
                color = PhoneDexColors.TextSecondary
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = apiKeyDraft,
                onValueChange = {
                    apiKeyDraft = it
                    apiKeySaved = false
                    apiKeySaveFailed = false
                },
                label = { Text("Gemini API Key") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                colors = phoneDexTextFieldColors(),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Button(
                    onClick = {
                        val ok = onSaveApiKey(apiKeyDraft)
                        apiKeySaved = ok
                        apiKeySaveFailed = !ok
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = PhoneDexColors.SkyAccent,
                        contentColor = PhoneDexColors.Obsidian
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Save API Key")
                }
                OutlinedButton(
                    onClick = {
                        apiKeyDraft = ""
                        val ok = onSaveApiKey("")
                        apiKeySaved = ok
                        apiKeySaveFailed = !ok
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Clear Key", color = PhoneDexColors.CoralError)
                }
            }
            if (apiKeySaved) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (apiKeyDraft.isBlank()) "API key cleared." else "API key saved.",
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.EmeraldSuccess
                )
            } else if (apiKeySaveFailed || state.credentialStorageError != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = state.credentialStorageError
                        ?: "Could not save the API key to encrypted storage.",
                    style = MaterialTheme.typography.bodySmall,
                    color = PhoneDexColors.CoralError
                )
            }
        }

        SectionCard {
            SectionTitle("Model & Voice")
            OutlinedTextField(
                value = model,
                onValueChange = {
                    model = it
                    pushSettings(newModel = it)
                },
                label = { Text("Model") },
                singleLine = true,
                colors = phoneDexTextFieldColors(),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            OutlinedTextField(
                value = voice,
                onValueChange = {
                    voice = it
                    pushSettings(newVoice = it)
                },
                label = { Text("Voice name") },
                singleLine = true,
                colors = phoneDexTextFieldColors(),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "Thinking level",
                style = MaterialTheme.typography.bodySmall,
                color = PhoneDexColors.TextSecondary
            )
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("LOW", "MEDIUM", "HIGH").forEach { level ->
                    FilterChip(
                        selected = thinking == level,
                        onClick = {
                            thinking = level
                            pushSettings(newThinking = level)
                        },
                        label = { Text(level) }
                    )
                }
            }
        }

        SectionCard {
            SectionTitle("Vision & Instructions")
            SettingToggleRow(
                title = "Send Visual Frames",
                subtitle = "Stream compressed screen frames to Gemini when enabled",
                checked = sendFrames,
                onCheckedChange = {
                    sendFrames = it
                    pushSettings(newSendFrames = it)
                }
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = systemPrompt,
                onValueChange = {
                    systemPrompt = it
                    pushSettings(newPrompt = it)
                },
                label = { Text("Custom system prompt (optional)") },
                minLines = 3,
                maxLines = 6,
                colors = phoneDexTextFieldColors(),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
internal fun phoneDexTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = PhoneDexColors.SkyAccent,
    unfocusedBorderColor = PhoneDexColors.BorderHairline,
    focusedTextColor = PhoneDexColors.TextPrimary,
    unfocusedTextColor = PhoneDexColors.TextPrimary,
    focusedLabelColor = PhoneDexColors.SkyAccent,
    unfocusedLabelColor = PhoneDexColors.TextSecondary,
    cursorColor = PhoneDexColors.SkyAccent,
    focusedContainerColor = PhoneDexColors.SurfaceDark,
    unfocusedContainerColor = PhoneDexColors.SurfaceDark
)
