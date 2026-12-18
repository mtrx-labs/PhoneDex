package com.phonedex.agent.core

import android.util.Log
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class RustAgentBridge @Inject constructor(
    private val json: Json
) {
    interface NativeCallback {
        fun onAgentEvent(eventJson: String)
        fun onHostCommand(actionId: String, commandJson: String)
        fun onToolResult(callId: String, responseJson: String)
    }

    private var nativeHandle: Long = 0L
    private val pendingToolCalls = ConcurrentHashMap<String, CompletableDeferred<ToolExecutionResponseDto>>()

    private val _agentEvents = MutableSharedFlow<JsonObject>(
        replay = 0,
        extraBufferCapacity = 128,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val agentEvents: SharedFlow<JsonObject> = _agentEvents.asSharedFlow()

    private val _hostCommands = MutableSharedFlow<Pair<String, JsonObject>>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    val hostCommands: SharedFlow<Pair<String, JsonObject>> = _hostCommands.asSharedFlow()

    private val callback = object : NativeCallback {
        override fun onAgentEvent(eventJson: String) {
            runCatching {
                val obj = json.parseToJsonElement(eventJson).jsonObject
                _agentEvents.tryEmit(obj)
            }.onFailure { Log.w(TAG, "Failed to parse agent event", it) }
        }

        override fun onHostCommand(actionId: String, commandJson: String) {
            runCatching {
                val obj = json.parseToJsonElement(commandJson).jsonObject
                _hostCommands.tryEmit(actionId to obj)
            }.onFailure { Log.w(TAG, "Failed to parse host command", it) }
        }

        override fun onToolResult(callId: String, responseJson: String) {
            val deferred = pendingToolCalls.remove(callId) ?: return
            runCatching {
                val resp = json.decodeFromString(ToolExecutionResponseDto.serializer(), responseJson)
                deferred.complete(resp)
            }.onFailure { deferred.completeExceptionally(it) }
        }
    }

    @Synchronized
    fun ensureInitialized() {
        if (nativeHandle == 0L) {
            nativeHandle = nativeCreate(callback)
        }
    }

    fun pushScreenSnapshot(snapshot: RawScreenSnapshotDto): ScreenContextSummaryDto? {
        ensureInitialized()
        val raw = nativePushScreenSnapshot(nativeHandle, json.encodeToString(snapshot))
        if (raw.isBlank() || raw == "null") return null
        return runCatching {
            json.decodeFromString(ScreenContextSummaryDto.serializer(), raw)
        }.getOrNull()
    }

    fun submitUserInstruction(instruction: String) {
        ensureInitialized()
        nativeSubmitUserInstruction(nativeHandle, instruction)
    }

    suspend fun executeToolCall(
        callId: String,
        toolName: String,
        argsJson: String
    ): ToolExecutionResponseDto {
        ensureInitialized()
        val deferred = CompletableDeferred<ToolExecutionResponseDto>()
        pendingToolCalls[callId] = deferred
        nativeExecuteToolCallAsync(nativeHandle, callId, toolName, argsJson)
        return withTimeout(30_000L) {
            deferred.await()
        }
    }

    fun submitHostResult(actionId: String, result: HostActionResultDto) {
        ensureInitialized()
        nativeSubmitHostResult(nativeHandle, actionId, json.encodeToString(result))
    }

    fun respondApproval(requestId: String, approved: Boolean): Boolean {
        ensureInitialized()
        return nativeRespondApproval(nativeHandle, requestId, approved)
    }

    fun interrupt(reason: String) {
        ensureInitialized()
        nativeInterrupt(nativeHandle, reason)
    }

    fun pause() {
        ensureInitialized()
        nativePause(nativeHandle)
    }

    fun resume() {
        ensureInitialized()
        nativeResume(nativeHandle)
    }

    fun stop() {
        ensureInitialized()
        nativeStop(nativeHandle)
    }

    fun setSessionState(state: String) {
        ensureInitialized()
        nativeSetSessionState(nativeHandle, state)
    }

    fun recordTranscript(source: String, text: String, isFinal: Boolean) {
        ensureInitialized()
        nativeRecordTranscript(nativeHandle, source, text, isFinal)
    }

    fun updatePolicyConfig(config: SecurityPolicyConfigDto) {
        ensureInitialized()
        nativeUpdatePolicyConfig(nativeHandle, json.encodeToString(config))
    }

    fun getAuditLog(): List<AuditEntryDto> {
        ensureInitialized()
        val raw = nativeGetAuditLogJson(nativeHandle)
        return runCatching {
            json.decodeFromString<List<AuditEntryDto>>(raw)
        }.getOrDefault(emptyList())
    }

    fun getGeminiToolsJson(): String {
        return nativeGetGeminiToolsJson()
    }

    @Synchronized
    fun destroy() {
        if (nativeHandle != 0L) {
            nativeDestroy(nativeHandle)
            nativeHandle = 0L
        }
    }

    private external fun nativeCreate(callback: NativeCallback): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativePushScreenSnapshot(handle: Long, snapshotJson: String): String
    private external fun nativeSubmitUserInstruction(handle: Long, instruction: String)
    private external fun nativeExecuteToolCallAsync(
        handle: Long,
        callId: String,
        toolName: String,
        argsJson: String
    )
    private external fun nativeSubmitHostResult(handle: Long, actionId: String, resultJson: String)
    private external fun nativeRespondApproval(handle: Long, requestId: String, approved: Boolean): Boolean
    private external fun nativeInterrupt(handle: Long, reason: String)
    private external fun nativePause(handle: Long)
    private external fun nativeResume(handle: Long)
    private external fun nativeStop(handle: Long)
    private external fun nativeSetSessionState(handle: Long, state: String)
    private external fun nativeRecordTranscript(
        handle: Long,
        source: String,
        text: String,
        isFinal: Boolean
    )
    private external fun nativeUpdatePolicyConfig(handle: Long, configJson: String)
    private external fun nativeGetAuditLogJson(handle: Long): String
    private external fun nativeGetGeminiToolsJson(): String

    companion object {
        private const val TAG = "RustAgentBridge"

        init {
            System.loadLibrary("phonedex_jni")
        }
    }
}
