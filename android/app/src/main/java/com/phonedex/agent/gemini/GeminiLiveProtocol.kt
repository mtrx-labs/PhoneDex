package com.phonedex.agent.gemini

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.Base64

/**
 * Pure protocol layer for the Gemini Live API (`v1beta` `BidiGenerateContent`).
 *
 * Kept free of Android/OkHttp dependencies so every client message and server frame
 * can be unit tested deterministically on the JVM.
 */
internal data class ParsedGeminiFrame(
    val events: List<GeminiLiveEvent>,
    val resumptionHandle: String? = null
)

internal object GeminiLiveProtocol {
    const val BIDI_WS_ENDPOINT =
        "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"

    /** API key is sent as an HTTP header, never as a URL query parameter. */
    const val API_KEY_HEADER = "x-goog-api-key"

    val DEFAULT_SYSTEM_PROMPT = """
        You are PhoneDex, a real-time, visually aware Android computer-use agent.
        You operate the user's smartphone alongside them through structured tool calls.

        Core operating rules:
        1. Always observe the current screen first (`screen.observe`) before interacting with UI elements, and pass the exact `expected_screen_version` from the latest screen state on UI actions.
        2. Prefer semantic targeting (`element_id` or `label`) over raw coordinates. Use coordinates only for custom-rendered views or when `sparse_accessibility_tree` is true.
        3. Never claim an action succeeded just because you called a tool—inspect the `verification` field and updated `current_screen` returned by every tool response.
        4. If an unexpected dialog, permission prompt, or loading state appears, adapt your plan and handle or report it.
        5. If a contact search or recipient is ambiguous (e.g., multiple matching contacts), call `agent.request_clarification` and ask the user concisely.
        6. Local safety policy enforces explicit confirmation for sending messages, deleting, sharing, and forbids payments, OTP/password extraction, and security bypasses. Respect policy denials immediately.
        7. Keep spoken responses natural, concise, and direct. Call `agent.complete_task` when the user's goal is achieved.
    """.trimIndent()

    fun normalizeModelPath(model: String): String =
        if (model.startsWith("models/")) model else "models/$model"

    fun buildSetupMessage(
        model: String,
        voiceName: String,
        thinkingLevel: String,
        customSystemPrompt: String,
        toolsDeclarationsJson: String,
        resumptionHandle: String? = null,
        inputVoiceEnabled: Boolean = true,
        outputVoiceEnabled: Boolean = true,
        json: Json = Json
    ): String {
        val declarations = runCatching {
            json.parseToJsonElement(toolsDeclarationsJson).jsonArray
        }.getOrElse { JsonArray(emptyList()) }

        val systemText = buildString {
            append(DEFAULT_SYSTEM_PROMPT)
            if (customSystemPrompt.isNotBlank()) {
                append("\n\nAdditional user preferences:\n")
                append(customSystemPrompt.trim())
            }
        }

        val setupJson = buildJsonObject {
            put("setup", buildJsonObject {
                put("model", JsonPrimitive(normalizeModelPath(model)))
                put("generationConfig", buildJsonObject {
                    put("responseModalities", buildJsonArray {
                        add(JsonPrimitive(if (outputVoiceEnabled) "AUDIO" else "TEXT"))
                    })
                    // BidiGenerateContent requires UPPERCASE thinkingLevel
                    if (model.contains("live-1") || model.contains("4-live")) {
                        put("thinkingConfig", buildJsonObject {
                            put("thinkingLevel", JsonPrimitive(thinkingLevel.uppercase()))
                        })
                    }
                    if (outputVoiceEnabled) {
                        put("speechConfig", buildJsonObject {
                            put("voiceConfig", buildJsonObject {
                                put("prebuiltVoiceConfig", buildJsonObject {
                                    put("voiceName", JsonPrimitive(voiceName.ifBlank { "Fola" }))
                                })
                            })
                        })
                    }
                })
                if (inputVoiceEnabled) {
                    put("inputAudioTranscription", buildJsonObject {})
                }
                if (outputVoiceEnabled) {
                    put("outputAudioTranscription", buildJsonObject {})
                }
                resumptionHandle?.let { handle ->
                    put("sessionResumption", buildJsonObject {
                        put("handle", JsonPrimitive(handle))
                    })
                }
                put("systemInstruction", buildJsonObject {
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", JsonPrimitive(systemText)) })
                    })
                })
                put("tools", buildJsonArray {
                    add(buildJsonObject {
                        put("functionDeclarations", declarations)
                    })
                })
            })
        }
        return setupJson.toString()
    }

    fun buildAudioMessage(pcm16kBytes: ByteArray): String {
        val b64 = Base64.getEncoder().encodeToString(pcm16kBytes)
        return buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("audio", buildJsonObject {
                    put("mimeType", JsonPrimitive("audio/pcm;rate=16000"))
                    put("data", JsonPrimitive(b64))
                })
            })
        }.toString()
    }

    fun buildVideoFrameMessage(jpegBytes: ByteArray): String {
        val b64 = Base64.getEncoder().encodeToString(jpegBytes)
        return buildJsonObject {
            put("realtimeInput", buildJsonObject {
                put("video", buildJsonObject {
                    put("mimeType", JsonPrimitive("image/jpeg"))
                    put("data", JsonPrimitive(b64))
                })
            })
        }.toString()
    }

    fun buildTextMessage(text: String): String = buildJsonObject {
        put("clientContent", buildJsonObject {
            put("turns", buildJsonArray {
                add(buildJsonObject {
                    put("role", JsonPrimitive("user"))
                    put("parts", buildJsonArray {
                        add(buildJsonObject { put("text", JsonPrimitive(text)) })
                    })
                })
            })
            put("turnComplete", JsonPrimitive(true))
        })
    }.toString()

    fun buildScreenContextMessage(summaryJson: String): String = buildJsonObject {
        put("realtimeInput", buildJsonObject {
            put("text", JsonPrimitive("[SCREEN_STATE_UPDATE]\n$summaryJson"))
        })
    }.toString()

    fun buildToolResponseMessage(
        callId: String,
        toolName: String,
        responseElement: JsonElement
    ): String {
        val responseObj = if (responseElement is JsonObject) {
            responseElement
        } else {
            buildJsonObject { put("result", responseElement) }
        }
        return buildJsonObject {
            put("toolResponse", buildJsonObject {
                put("functionResponses", buildJsonArray {
                    add(buildJsonObject {
                        put("id", JsonPrimitive(callId))
                        put("name", JsonPrimitive(toolName))
                        put("response", responseObj)
                    })
                })
            })
        }.toString()
    }

    fun parseServerFrame(raw: String, json: Json = Json): ParsedGeminiFrame {
        val root = json.parseToJsonElement(raw).jsonObject
        val events = mutableListOf<GeminiLiveEvent>()

        if (root.containsKey("setupComplete")) {
            events += GeminiLiveEvent.SetupComplete
        }

        val newHandle = root["sessionResumptionUpdate"]
            ?.let { runCatching { it.jsonObject["newHandle"]?.jsonPrimitive?.content }.getOrNull() }

        root["toolCall"]?.let { toolCallEl ->
            runCatching {
                toolCallEl.jsonObject["functionCalls"]?.jsonArray
            }.getOrNull()?.forEach { elem ->
                val callObj = runCatching { elem.jsonObject }.getOrNull() ?: return@forEach
                val id = callObj["id"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() } ?: ""
                val name = callObj["name"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() } ?: ""
                val args = callObj["args"]?.toString() ?: "{}"
                if (name.isNotBlank()) {
                    events += GeminiLiveEvent.ToolCallRequested(id, name, args)
                }
            }
        }

        root["toolCallCancellation"]?.let { cancelEl ->
            val ids = runCatching {
                cancelEl.jsonObject["ids"]?.jsonArray
            }.getOrNull()?.mapNotNull { el ->
                runCatching { el.jsonPrimitive.content }.getOrNull()
            }.orEmpty()
            if (ids.isNotEmpty()) {
                events += GeminiLiveEvent.ToolCallsCancelled(ids)
            }
        }

        root["serverContent"]?.let { scEl ->
            val sc = runCatching { scEl.jsonObject }.getOrNull() ?: return@let
            if (sc.bool("interrupted")) {
                events += GeminiLiveEvent.Interrupted
            }
            sc["inputTranscription"]?.let { tEl ->
                val t = runCatching { tEl.jsonObject }.getOrNull()
                val txt = t?.get("text")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                if (txt != null) {
                    // v1beta transcription frames carry incremental text fragments only;
                    // turn boundaries come from interrupted/generationComplete/turnComplete.
                    events += GeminiLiveEvent.InputTranscript(txt, isFinal = false)
                }
            }
            sc["outputTranscription"]?.let { tEl ->
                val t = runCatching { tEl.jsonObject }.getOrNull()
                val txt = t?.get("text")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                if (txt != null) {
                    events += GeminiLiveEvent.OutputTranscript(txt, isFinal = false)
                }
            }
            runCatching {
                sc["modelTurn"]?.jsonObject?.get("parts")?.jsonArray
            }.getOrNull()?.forEach { part ->
                val partObj = runCatching { part.jsonObject }.getOrNull() ?: return@forEach
                val inlineData = runCatching { partObj["inlineData"]?.jsonObject }.getOrNull() ?: return@forEach
                val mime = inlineData["mimeType"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() } ?: ""
                val dataB64 = inlineData["data"]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() } ?: ""
                if (mime.startsWith("audio/") && dataB64.isNotEmpty()) {
                    val pcm = runCatching { Base64.getDecoder().decode(dataB64) }.getOrNull()
                    if (pcm != null) {
                        events += GeminiLiveEvent.AudioChunk24k(pcm)
                    }
                }
            }
            if (sc.bool("generationComplete")) {
                events += GeminiLiveEvent.GenerationComplete
            }
            if (sc.bool("turnComplete")) {
                events += GeminiLiveEvent.TurnComplete
            }
        }

        root["error"]?.let { errEl ->
            val err = runCatching { errEl.jsonObject }.getOrNull()
            val msg = err?.get("message")?.let { runCatching { it.jsonPrimitive.content }.getOrNull() }
                ?: errEl.toString()
            events += GeminiLiveEvent.Error(msg, fatal = false)
        }

        return ParsedGeminiFrame(events = events, resumptionHandle = newHandle)
    }

    private fun JsonObject.bool(key: String): Boolean {
        val content = this[key]?.let { runCatching { it.jsonPrimitive.content }.getOrNull() } ?: return false
        return content == "true"
    }
}
