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
    data object GenerationComplete : GeminiLiveEvent
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    ERROR
}

internal fun interface GeminiWebSocketFactory {
    fun newWebSocket(request: Request, listener: WebSocketListener): WebSocket
}

/**
 * Real-time Gemini Live API client over v1beta BidiGenerateContent WebSocket.
 * Supports streaming 16kHz PCM audio, compressed JPEG screen frames, text turns,
 * function calling, barge-in interruption, and automatic exponential-backoff reconnection.
 *
 * Every socket attempt owns a monotonically increasing generation token. Listener
 * callbacks and reconnect jobs from older generations are ignored so a replaced or
 * manually-disconnected socket can never mutate current state, emit events, or reconnect.
 */
@Singleton
class GeminiLiveClient @Inject constructor(
    private val okHttpClient: OkHttpClient,
    private val json: Json,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val scope = CoroutineScope(ioDispatcher)
    private val stateLock = Any()

    internal var webSocketFactory: GeminiWebSocketFactory = GeminiWebSocketFactory { request, listener ->
        okHttpClient.newWebSocket(request, listener)
    }

    private var webSocket: WebSocket? = null
    private var socketGeneration: Long = 0L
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
            val oldSocket: WebSocket?
            synchronized(stateLock) {
                manualDisconnect = true
                socketGeneration += 1L
                reconnectJob?.cancel()
                reconnectJob = null
                oldSocket = webSocket
                webSocket = null
                _connectionState.value = ConnectionState.ERROR
            }
            runCatching { oldSocket?.close(1000, "Reopening") }
            _events.tryEmit(GeminiLiveEvent.Error("Gemini API key is not configured", fatal = true))
            return
        }
        synchronized(stateLock) {
            manualDisconnect = false
            reconnectJob?.cancel()
            reconnectJob = null
            activeApiKey = apiKey.trim()
            activeSettings = settings
            activeToolsJson = toolsDeclarationsJson
            activeInputVoiceEnabled = inputVoiceEnabled
            activeOutputVoiceEnabled = outputVoiceEnabled
            reconnectAttempt = 0
        }
        openSocket()
    }

    private fun openSocket(expectedReconnectToken: Long? = null) {
        val generation: Long
        val request: Request
        val oldSocket: WebSocket?
        synchronized(stateLock) {
            if (expectedReconnectToken != null &&
                (manualDisconnect || socketGeneration != expectedReconnectToken)
            ) {
                return
            }
            if (expectedReconnectToken == null) {
                reconnectJob?.cancel()
            }
            reconnectJob = null
            socketGeneration += 1L
            generation = socketGeneration
            oldSocket = webSocket
            webSocket = null
            _connectionState.value = if (reconnectAttempt == 0) {
                ConnectionState.CONNECTING
            } else {
                ConnectionState.RECONNECTING
            }
            // Authenticate with a request header so the API key never appears in URLs,
            // proxy logs, or crash reports.
            request = buildWebSocketRequest(activeApiKey)
        }

        runCatching { oldSocket?.close(1000, "Reopening") }

        val listener = object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                val accepted = synchronized(stateLock) {
                    if (!isCurrentSocketLocked(generation, ws)) return@synchronized false
                    webSocket = ws
                    reconnectAttempt = 0
                    _connectionState.value = ConnectionState.CONNECTED
                    _events.tryEmit(GeminiLiveEvent.Connected)
                    true
                }
                if (accepted) {
                    sendSetupMessage(ws, generation)
                }
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleSocketMessage(generation, ws, text)
            }

            override fun onMessage(ws: WebSocket, bytes: okio.ByteString) {
                handleSocketMessage(generation, ws, bytes.utf8())
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                val current = synchronized(stateLock) {
                    isCurrentSocketLocked(generation, ws)
                }
                if (current) {
                    ws.close(code, reason)
                }
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                handleDisconnect(generation, ws, "Socket closed ($code): $reason")
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                val detail = response?.message ?: t.message ?: "WebSocket failure"
                handleDisconnect(generation, ws, detail)
            }
        }

        val created: WebSocket? = try {
            synchronized(stateLock) {
                if (socketGeneration != generation || manualDisconnect) {
                    return
                }
                webSocketFactory.newWebSocket(request, listener)
            }
        } catch (t: Throwable) {
            handleDisconnect(generation, null, t.message ?: "WebSocket creation failed")
            return
        }

        var staleCreated: WebSocket? = null
        synchronized(stateLock) {
            if (socketGeneration == generation && webSocket == null) {
                webSocket = created
            } else if (webSocket !== created) {
                staleCreated = created
            }
        }
        staleCreated?.let { runCatching { it.cancel() } }
    }

    private fun isCurrentSocketLocked(generation: Long, ws: WebSocket): Boolean {
        if (manualDisconnect || generation != socketGeneration) return false
        val current = webSocket
        return current == null || current === ws
    }

    private fun sendSetupMessage(ws: WebSocket, generation: Long) {
        val message = synchronized(stateLock) {
            if (socketGeneration != generation || manualDisconnect || webSocket !== ws) {
                return
            }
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
        }
        ws.send(message)
    }

    private fun connectedSocket(): WebSocket? = synchronized(stateLock) {
        if (manualDisconnect || _connectionState.value != ConnectionState.CONNECTED) {
            null
        } else {
            webSocket
        }
    }

    fun sendPcmAudio16k(pcmBytes: ByteArray) {
        val ws = connectedSocket() ?: return
        ws.send(GeminiLiveProtocol.buildAudioMessage(pcmBytes))
    }

    fun sendVideoFrameJpeg(jpegBytes: ByteArray) {
        val ws = connectedSocket() ?: return
        ws.send(GeminiLiveProtocol.buildVideoFrameMessage(jpegBytes))
    }

    fun sendTextInstruction(text: String) {
        val ws = connectedSocket() ?: return
        ws.send(GeminiLiveProtocol.buildTextMessage(text))
    }

    fun sendScreenContextUpdate(summaryJson: String) {
        val ws = connectedSocket() ?: return
        ws.send(GeminiLiveProtocol.buildScreenContextMessage(summaryJson))
    }

    fun sendToolResponse(callId: String, toolName: String, responseElement: JsonElement) {
        val ws = connectedSocket() ?: return
        ws.send(GeminiLiveProtocol.buildToolResponseMessage(callId, toolName, responseElement))
    }

    fun disconnect() {
        val oldSocket: WebSocket?
        synchronized(stateLock) {
            manualDisconnect = true
            socketGeneration += 1L
            reconnectJob?.cancel()
            reconnectJob = null
            resumptionHandle = null
            oldSocket = webSocket
            webSocket = null
            _connectionState.value = ConnectionState.DISCONNECTED
        }
        runCatching { oldSocket?.close(1000, "User stopped session") }
        _events.tryEmit(GeminiLiveEvent.Disconnected)
    }

    private fun handleDisconnect(generation: Long, ws: WebSocket?, reason: String) {
        synchronized(stateLock) {
            if (manualDisconnect || generation != socketGeneration) return
            val current = webSocket
            if (ws != null && current != null && current !== ws) return

            // Invalidate this socket's generation immediately so duplicate or late
            // callbacks from the same socket become no-ops.
            socketGeneration += 1L
            webSocket = null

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
            reconnectJob?.cancel()
            val token = socketGeneration
            reconnectJob = scope.launch {
                delay(backoffMs)
                openSocket(expectedReconnectToken = token)
            }
        }
    }

    private fun handleSocketMessage(generation: Long, ws: WebSocket, raw: String) {
        synchronized(stateLock) {
            if (!isCurrentSocketLocked(generation, ws)) return
            handleServerMessage(raw)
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
