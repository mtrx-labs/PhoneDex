package com.phonedex.agent.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.phonedex.agent.data.GeminiSettings
import com.phonedex.agent.ui.MainUiState
import com.phonedex.agent.ui.components.PrimaryActionButton
import com.phonedex.agent.ui.components.QuietTextAction
import com.phonedex.agent.ui.components.SecondaryActionButton
import com.phonedex.agent.ui.components.SettingToggleRow
import com.phonedex.agent.ui.theme.MonoMetaStyle
import com.phonedex.agent.ui.theme.PhoneDexTheme

@Composable
fun GeminiConfigScreen(
    state: MainUiState,
    onSaveApiKey: (String) -> Boolean,
    onUpdateSettings: (GeminiSettings) -> Unit,
    onBack: () -> Unit
) {
    val colors = PhoneDexTheme.colors
    var apiKeyDraft by remember { mutableStateOf(state.apiKey) }
    var apiKeyRevealed by remember { mutableStateOf(false) }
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
            SectionTitle("API key")
            Text(
                text = "Stored in encrypted storage on this device and used directly for the Gemini Live WebSocket. The key stays masked unless you reveal it.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.textSecondary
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
                visualTransformation = if (apiKeyRevealed) {
                    VisualTransformation.None
                } else {
                    PasswordVisualTransformation()
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                colors = phoneDexTextFieldColors(),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (state.apiKey.isBlank()) "NO KEY STORED" else "KEY STORED SECURELY",
                    style = MonoMetaStyle,
                    color = if (state.apiKey.isBlank()) colors.warning else colors.success,
                    modifier = Modifier.weight(1f)
                )
                QuietTextAction(
                    text = if (apiKeyRevealed) "Hide key" else "Reveal key",
                    onClick = { apiKeyRevealed = !apiKeyRevealed },
                    tone = colors.textSecondary
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                PrimaryActionButton(
                    text = "Save API Key",
                    onClick = {
                        val ok = onSaveApiKey(apiKeyDraft)
                        apiKeySaved = ok
                        apiKeySaveFailed = !ok
                    },
                    modifier = Modifier.weight(1f)
                )
                SecondaryActionButton(
                    text = "Clear Key",
                    onClick = {
                        apiKeyDraft = ""
                        apiKeyRevealed = false
                        val ok = onSaveApiKey("")
                        apiKeySaved = ok
                        apiKeySaveFailed = !ok
                    },
                    tone = colors.error,
                    modifier = Modifier.weight(1f)
                )
            }
            if (apiKeySaved) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = if (apiKeyDraft.isBlank()) "API key cleared." else "API key saved.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.success
                )
            } else if (apiKeySaveFailed || state.credentialStorageError != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = state.credentialStorageError
                        ?: "Could not save the API key to encrypted storage.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.error
                )
            }
        }

        SectionCard {
            SectionTitle("Model & voice")
            OutlinedTextField(
                value = model,
                onValueChange = {
                    model = it
                    pushSettings(newModel = it)
                },
                label = { Text("Model") },
                singleLine = true,
                colors = phoneDexTextFieldColors(),
                shape = RoundedCornerShape(8.dp),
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
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "THINKING LEVEL",
                style = MonoMetaStyle,
                color = colors.textSecondary
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("LOW", "MEDIUM", "HIGH").forEach { level ->
                    val selected = thinking == level
                    val shape = RoundedCornerShape(6.dp)
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .weight(1f)
                            .height(40.dp)
                            .clip(shape)
                            .background(if (selected) colors.accentSoft else colors.inset, shape)
                            .border(
                                1.dp,
                                if (selected) colors.accent else colors.border,
                                shape
                            )
                            .clickable(role = Role.RadioButton) {
                                thinking = level
                                pushSettings(newThinking = level)
                            }
                            .semantics { this.selected = selected }
                            .padding(horizontal = 8.dp)
                    ) {
                        Text(
                            text = level,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) colors.textPrimary else colors.textSecondary
                        )
                    }
                }
            }
        }

        SectionCard {
            SectionTitle("Vision & instructions")
            SettingToggleRow(
                title = "Send Visual Frames",
                subtitle = "Stream compressed screen frames to Gemini when enabled",
                checked = sendFrames,
                onCheckedChange = {
                    sendFrames = it
                    pushSettings(newSendFrames = it)
                }
            )
            HairlineDivider()
            Spacer(Modifier.height(8.dp))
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
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

@Composable
internal fun phoneDexTextFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = PhoneDexTheme.colors.accent,
    unfocusedBorderColor = PhoneDexTheme.colors.border,
    disabledBorderColor = PhoneDexTheme.colors.border,
    focusedTextColor = PhoneDexTheme.colors.textPrimary,
    unfocusedTextColor = PhoneDexTheme.colors.textPrimary,
    disabledTextColor = PhoneDexTheme.colors.textMuted,
    focusedLabelColor = PhoneDexTheme.colors.accent,
    unfocusedLabelColor = PhoneDexTheme.colors.textSecondary,
    cursorColor = PhoneDexTheme.colors.accent,
    focusedContainerColor = PhoneDexTheme.colors.inset,
    unfocusedContainerColor = PhoneDexTheme.colors.inset,
    disabledContainerColor = PhoneDexTheme.colors.inset
)
