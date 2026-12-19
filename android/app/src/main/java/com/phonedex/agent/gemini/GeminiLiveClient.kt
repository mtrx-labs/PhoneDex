package com.phonedex.agent.gemini

import android.util.Log
import com.phonedex.agent.data.GeminiSettings
import com.phonedex.agent.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import javax.inject.Inject
import javax.inject.Singleton

sealed interface GeminiLiveEvent {
    data object Connected : GeminiLiveEvent
    data object SetupComplete : GeminiLiveEvent
    data class AudioChunk24k(val pcmBytes: ByteArray) : GeminiLiveEvent
    data class InputTranscript(val text: String, val isFinal: Boolean) : GeminiLiveEvent
    data class OutputTranscript(val text: String, val isFinal: Boolean) : GeminiLiveEvent
    data class ToolCallRequested(
        val callId: String,
        val name: String,
        val argsJson: String
    ) : GeminiLiveEvent
    data class ToolCallsCancelled(val ids: List<String>) : GeminiLiveEvent
    data object Interrupted : GeminiLiveEvent
    data object TurnComplete : GeminiLiveEvent
    data class Reconnecting(val attempt: Int, val reason: String) : GeminiLiveEvent
    data class Error(val message: String, val fatal: Boolean) : GeminiLiveEvent
    data object Disconnected : GeminiLiveEvent
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR
}

/**
 * Real-time Gemini Live API client over v1beta BidiGenerateContent WebSocket.
 * Supports streaming 16kHz PCM audio, compressed JPEG screen frames, text turns,
 * function calling, barge-in interruption, and automatic exponential-backoff reconnection.
 */
@Singleton
class GeminiLiveClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val scope = CoroutineScope(ioDispatcher)

    private var webSocket: WebSocket? = null
    private var reconnectJob: Job? = null
    private var activeApiKey: String = ""
    private var activeSettings: GeminiSettings = GeminiSettings()
    private var activeToolsJson: String = "[]"
    private var activeInputVoiceEnabled = true
    private var activeOutputVoiceEnabled = true
    private var manualDisconnect = false
    private var reconnectAttempt = 0
    private var resumptionHandle: String? = null

    private val _connectionState = MutableStateFlow(ConnectionState.DISCONNECTED)
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _events = MutableSharedFlow<GeminiLiveEvent>(extraBufferCapacity = 256)
    val events: SharedFlow<GeminiLiveEvent> = _events.asSharedFlow()

    fun connect(
        apiKey: String,
        settings: GeminiSettings,
        toolsDeclarationsJson: String,
        inputVoiceEnabled: Boolean = true,
        outputVoiceEnabled: Boolean = true
    ) {
        if (apiKey.isBlank()) {
            _connectionState.value = ConnectionState.ERROR
            _events.tryEmit(GeminiLiveEvent.Error("Gemini API key is not configured", fatal = true))
            return
        }
        manualDisconnect = false
        reconnectJob?.cancel()
        activeApiKey = apiKey.trim()
        activeSettings = settings
        activeToolsJson = toolsDeclarationsJson
        activeInputVoiceEnabled = inputVoiceEnabled
        activeOutputVoiceEnabled = outputVoiceEnabled
        reconnectAttempt = 0
        openSocket()
    }

    private fun openSocket() {
        webSocket?.close(1000, "Reopening")
        _connectionState.value = if (reconnectAttempt == 0) {
            ConnectionState.CONNECTING
        } else {
            ConnectionState.RECONNECTING
        }

        // Authenticate with a request header so the API key never appears in URLs,
        // proxy logs, or crash reports.
        val request = buildWebSocketRequest(activeApiKey)

        webSocket = okHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                reconnectAttempt = 0
                _connectionState.value = ConnectionState.CONNECTED
                _events.tryEmit(GeminiLiveEvent.Connected)
                sendSetupMessage(ws)
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleServerMessage(text)
            }

            override fun onMessage(ws: WebSocket, bytes: okio.ByteString) {
                handleServerMessage(bytes.utf8())
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(code, reason)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                handleDisconnect("Socket closed ($code): $reason")
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                val detail = response?.message ?: t.message ?: "WebSocket failure"
                handleDisconnect(detail)
            }
        })
    }

    private fun sendSetupMessage(ws: WebSocket) {
        ws.send(
            GeminiLiveProtocol.buildSetupMessage(
                model = activeSettings.model,
                voiceName = activeSettings.voiceName,
                thinkingLevel = activeSettings.thinkingLevel,
                customSystemPrompt = activeSettings.customSystemPrompt,
                toolsDeclarationsJson = activeToolsJson,
                resumptionHandle = resumptionHandle,
                inputVoiceEnabled = activeInputVoiceEnabled,
                outputVoiceEnabled = activeOutputVoiceEnabled,
                json = json
            )
        )
    }

    fun sendPcmAudio16k(pcmBytes: ByteArray) {
        val ws = webSocket ?: return
        if (_connectionState.value != ConnectionState.CONNECTED) return
        ws.send(GeminiLiveProtocol.buildAudioMessage(pcmBytes))
    }

    fun sendVideoFrameJpeg(jpegBytes: ByteArray) {
        val ws = webSocket ?: return
        if (_connectionState.value != ConnectionState.CONNECTED) return
        ws.send(GeminiLiveProtocol.buildVideoFrameMessage(jpegBytes))
    }

    fun sendTextInstruction(text: String) {
        val ws = webSocket ?: return
        if (_connectionState.value != ConnectionState.CONNECTED) return
        ws.send(GeminiLiveProtocol.buildTextMessage(text))
    }

    fun sendScreenContextUpdate(summaryJson: String) {
        val ws = webSocket ?: return
        if (_connectionState.value != ConnectionState.CONNECTED) return
        ws.send(GeminiLiveProtocol.buildScreenContextMessage(summaryJson))
    }

    fun sendToolResponse(callId: String, toolName: String, responseElement: JsonElement) {
        val ws = webSocket ?: return
        if (_connectionState.value != ConnectionState.CONNECTED) return
        ws.send(GeminiLiveProtocol.buildToolResponseMessage(callId, toolName, responseElement))
    }

    fun disconnect() {
        manualDisconnect = true
        reconnectJob?.cancel()
        resumptionHandle = null
        webSocket?.close(1000, "User stopped session")
        webSocket = null
        _connectionState.value = ConnectionState.DISCONNECTED
        _events.tryEmit(GeminiLiveEvent.Disconnected)
    }

    private fun handleDisconnect(reason: String) {
        webSocket = null
        if (manualDisconnect) {
            _connectionState.value = ConnectionState.DISCONNECTED
            _events.tryEmit(GeminiLiveEvent.Disconnected)
            return
        }
        if (isNonRetryableDisconnect(reason)) {
            _connectionState.value = ConnectionState.ERROR
            _events.tryEmit(GeminiLiveEvent.Error(reason, fatal = true))
            return
        }
        if (reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
            _connectionState.value = ConnectionState.ERROR
            _events.tryEmit(GeminiLiveEvent.Error("Connection lost: $reason", fatal = true))
            return
        }
        reconnectAttempt++
        val backoffMs = (1000L * (1L shl (reconnectAttempt - 1))).coerceAtMost(12_000L)
        _connectionState.value = ConnectionState.RECONNECTING
        _events.tryEmit(GeminiLiveEvent.Reconnecting(reconnectAttempt, reason))
        reconnectJob = scope.launch {
            delay(backoffMs)
            if (!manualDisconnect) {
                openSocket()
            }
        }
    }

    private fun handleServerMessage(raw: String) {
        runCatching {
            GeminiLiveProtocol.parseServerFrame(raw, json)
        }.onSuccess { frame ->
            frame.resumptionHandle?.let { resumptionHandle = it }
            frame.events.forEach { _events.tryEmit(it) }
        }.onFailure {
            // Never log raw frames, audio, transcripts, or credentials.
            Log.w(TAG, "Failed parsing Gemini Live frame (${raw.length} chars)")
        }
    }

    companion object {
        private const val TAG = "GeminiLiveClient"
        private const val MAX_RECONNECT_ATTEMPTS = 5
        internal const val API_KEY_HEADER = GeminiLiveProtocol.API_KEY_HEADER

        internal fun isNonRetryableDisconnect(reason: String): Boolean {
            val lower = reason.lowercase()
            return lower.contains("exceeded your current quota") ||
                lower.contains("resource_exhausted") ||
                lower.contains("check your plan and billing") ||
                lower.contains("api key not valid") ||
                lower.contains("api_key_invalid") ||
                lower.contains("permission denied")
        }

        internal fun buildWebSocketRequest(apiKey: String): Request =
            Request.Builder()
                .url(GeminiLiveProtocol.BIDI_WS_ENDPOINT)
                .header(API_KEY_HEADER, apiKey)
                .build()
    }
}
