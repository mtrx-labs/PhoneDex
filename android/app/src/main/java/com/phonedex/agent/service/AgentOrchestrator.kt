package com.phonedex.agent.service

import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.phonedex.agent.accessibility.PhoneDexAccessibilityService
import com.phonedex.agent.audio.LiveSessionConfig
import com.phonedex.agent.audio.MicrophoneArbiter
import com.phonedex.agent.audio.MicrophoneOwner
import com.phonedex.agent.audio.PcmAudioEngine
import com.phonedex.agent.audio.SherpaWakeWordEngine
import com.phonedex.agent.core.AuditEntryDto
import com.phonedex.agent.core.ConfirmationRequestDto
import com.phonedex.agent.core.PermissionManager
import com.phonedex.agent.core.RawScreenSnapshotDto
import com.phonedex.agent.core.RustAgentBridge
import com.phonedex.agent.core.ScreenContextSummaryDto
import com.phonedex.agent.core.TaskPlanDto
import com.phonedex.agent.core.VisualAnnotationDto
import com.phonedex.agent.data.AgentSettings
import com.phonedex.agent.data.GeminiSettings
import com.phonedex.agent.data.SettingsRepository
import com.phonedex.agent.data.WakeWordSettings
import com.phonedex.agent.data.local.HistoryRepository
import com.phonedex.agent.di.ApplicationScope
import com.phonedex.agent.di.IoDispatcher
import com.phonedex.agent.gemini.ConnectionState
import com.phonedex.agent.gemini.GeminiLiveClient
import com.phonedex.agent.gemini.GeminiLiveEvent
import com.phonedex.agent.overlay.FloatingOverlayController
import com.phonedex.agent.projection.ScreenCaptureService
import com.phonedex.agent.projection.VisualFrameGate
import com.phonedex.agent.system.AndroidHostCommandExecutor
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

data class TranscriptMessage(
    val id: String,
    val speaker: String,
    val text: String,
    val isFinal: Boolean,
    val timestampMs: Long
)

/**
 * Maintains bounded transcript history with stable monotonic IDs and updates only the
 * active partial message in place while keeping prior message object references intact.
 */
internal class TranscriptReducer(
    private val maxHistory: Int = MAX_TRANSCRIPT_HISTORY
) {
    private val sequence = AtomicLong(0L)

    fun append(
        current: List<TranscriptMessage>,
        speaker: String,
        text: String,
        isFinal: Boolean,
        nowMs: Long
    ): List<TranscriptMessage>? {
        val last = current.lastOrNull()
        if (last != null && last.speaker == speaker && !last.isFinal) {
            // Live API transcription frames are incremental fragments: always append them.
            if (text.isEmpty() && !isFinal) return null
            val nextText = "${last.text}$text"
            if (nextText == last.text && isFinal == last.isFinal) return null
            val updated = ArrayList<TranscriptMessage>(current.size)
            for (i in 0 until current.lastIndex) {
                updated.add(current[i])
            }
            updated.add(
                last.copy(
                    text = nextText,
                    isFinal = isFinal,
                    timestampMs = nowMs
                )
            )
            return updated
        }

        if (text.isEmpty()) return null
        val newItem = TranscriptMessage(
            id = "msg-${sequence.incrementAndGet()}",
            speaker = speaker,
            text = text,
            isFinal = isFinal,
            timestampMs = nowMs
        )
        val dropCount = (current.size + 1 - maxHistory).coerceAtLeast(0)
        val updated = ArrayList<TranscriptMessage>(current.size + 1 - dropCount)
        for (i in dropCount until current.size) {
            updated.add(current[i])
        }
        updated.add(newItem)
        return updated
    }

    /**
     * Marks every open transcript message (optionally filtered by [speaker]) as final
     * without altering IDs, text, or ordering. Returns the updated history and the
     * messages finalized in order.
     */
    fun finalizeAll(
        current: List<TranscriptMessage>,
        speaker: String? = null,
        nowMs: Long
    ): Pair<List<TranscriptMessage>, List<TranscriptMessage>>? {
        val finalized = mutableListOf<TranscriptMessage>()
        val updated = ArrayList<TranscriptMessage>(current.size)
        for (message in current) {
            if (!message.isFinal && (speaker == null || message.speaker == speaker)) {
                val done = message.copy(isFinal = true, timestampMs = nowMs)
                finalized.add(done)
                updated.add(done)
            } else {
                updated.add(message)
            }
        }
        if (finalized.isEmpty()) return null
        return updated to finalized
    }

    /**
     * Marks the last open transcript message as final (optionally only when it
     * belongs to [speaker]) without altering its ID or text.
     */
    fun finalize(
        current: List<TranscriptMessage>,
        speaker: String? = null,
        nowMs: Long
    ): Pair<List<TranscriptMessage>, TranscriptMessage>? {
        val last = current.lastOrNull() ?: return null
        if (last.isFinal) return null
        if (speaker != null && last.speaker != speaker) return null
        val finalized = last.copy(isFinal = true, timestampMs = nowMs)
        val updated = ArrayList<TranscriptMessage>(current.size)
        for (i in 0 until current.lastIndex) {
            updated.add(current[i])
        }
        updated.add(finalized)
        return updated to finalized
    }

    companion object {
        const val MAX_TRANSCRIPT_HISTORY = 60
    }
}

/**
 * Prevents flooding the floating WindowManager overlay on every partial transcript token
 * while ensuring state transitions, approvals, errors, and final transcripts sync immediately.
 */
internal class OverlaySyncGate(
    private val minPartialIntervalMs: Long = DEFAULT_PARTIAL_INTERVAL_MS,
    private val minPartialDeltaChars: Int = DEFAULT_MIN_DELTA_CHARS
) {
    private var lastSyncedState: String? = null
    private var lastSyncedTask: String? = null
    private var lastSyncedAction: String? = null
    private var lastSyncedMuted: Boolean? = null
    private var lastSyncedApprovalId: String? = null
    private var lastSyncedError: String? = null
    private var lastSyncedTranscript: String? = null
    private var lastTranscriptSyncMs: Long = -1L

    fun shouldSync(
        state: String,
        task: String?,
        action: String?,
        transcript: String?,
        isMuted: Boolean,
        pendingApprovalId: String?,
        errorText: String?,
        nowMs: Long,
        force: Boolean,
        isTranscriptFinal: Boolean
    ): Boolean {
        val criticalChanged = force ||
            state != lastSyncedState ||
            task != lastSyncedTask ||
            action != lastSyncedAction ||
            isMuted != lastSyncedMuted ||
            pendingApprovalId != lastSyncedApprovalId ||
            errorText != lastSyncedError

        val transcriptChanged = transcript != lastSyncedTranscript
        val allowTranscriptSync = when {
            !transcriptChanged -> false
            isTranscriptFinal -> true
            lastTranscriptSyncMs < 0L -> true
            nowMs - lastTranscriptSyncMs >= minPartialIntervalMs &&
                kotlin.math.abs((transcript?.length ?: 0) - (lastSyncedTranscript?.length ?: 0)) >= minPartialDeltaChars -> true
            else -> false
        }

        if (!criticalChanged && !allowTranscriptSync) {
            return false
        }

        lastSyncedState = state
        lastSyncedTask = task
        lastSyncedAction = action
        lastSyncedMuted = isMuted
        lastSyncedApprovalId = pendingApprovalId
        lastSyncedError = errorText
        if (transcriptChanged && (criticalChanged || allowTranscriptSync)) {
            lastSyncedTranscript = transcript
            lastTranscriptSyncMs = nowMs
        }
        return true
    }

    companion object {
        const val DEFAULT_PARTIAL_INTERVAL_MS = 250L
        const val DEFAULT_MIN_DELTA_CHARS = 8
    }
}

data class LiveSessionSnapshot(
    val sessionId: String = "",
    val sessionState: String = "idle",
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val wakeWordActive: Boolean = false,
    val wakeModelReady: Boolean = false,
    val currentInstruction: String? = null,
    val currentAction: String? = null,
    val currentPlan: TaskPlanDto? = null,
    val screenSummary: ScreenContextSummaryDto? = null,
    val pendingApproval: ConfirmationRequestDto? = null,
    val clarificationQuestion: String? = null,
    val clarificationOptions: List<String> = emptyList(),
    val transcripts: List<TranscriptMessage> = emptyList(),
    val recentAudits: List<AuditEntryDto> = emptyList(),
    val isMuted: Boolean = false,
    val isAgentSpeaking: Boolean = false,
    val lastError: String? = null,
    val voiceInputEnabled: Boolean = false,
    val voiceOutputEnabled: Boolean = false,
    val micOwner: String = MicrophoneOwner.NONE.name
)

/**
 * Central coordinator connecting Rust Core, Gemini Live API, Sherpa-ONNX Wake Word,
 * Accessibility Perception/Control, Audio Engine, Policy Approvals, and Floating Overlay.
 *
 * Tool calls are processed through a single FIFO queue, microphone ownership is
 * explicitly arbitrated between wake-word detection and Gemini Live, and visual frames
 * are streamed only for active sessions on meaningful screen changes.
 */
@Singleton
class AgentOrchestrator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val rustBridge: RustAgentBridge,
    private val geminiClient: GeminiLiveClient,
    private val audioEngine: PcmAudioEngine,
    private val wakeWordEngine: SherpaWakeWordEngine,
    private val hostExecutor: AndroidHostCommandExecutor,
    private val overlayController: FloatingOverlayController,
    private val permissionManager: PermissionManager,
    private val settingsRepository: SettingsRepository,
    private val historyRepository: HistoryRepository,
    private val json: Json,
    @ApplicationScope private val appScope: CoroutineScope,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private data class QueuedToolCall(val epoch: Long, val event: GeminiLiveEvent.ToolCallRequested)

    private val _sessionState = MutableStateFlow(LiveSessionSnapshot())
    val sessionSnapshot: StateFlow<LiveSessionSnapshot> = _sessionState.asStateFlow()

    /** Dedicated smoothed microphone telemetry stream decoupled from [sessionSnapshot]. */
    val micLevel: StateFlow<Float> = audioEngine.micLevel

    private val transcriptLock = Any()
    private val transcriptReducer = TranscriptReducer()
    private val overlaySyncGate = OverlaySyncGate()

    private var cachedAgentSettings = AgentSettings()
    private var cachedGeminiSettings = GeminiSettings()
    private var cachedWakeSettings = WakeWordSettings()
    private var sessionActive = false
    private var lastContextPushMs = 0L
    private var lastVisualScreenVersion = -1L

    @Volatile
    private var sessionConfig: LiveSessionConfig? = null
    @Volatile
    private var sessionEpoch: Long = 0L

    private val micArbiter = MicrophoneArbiter()
    private val visualGate = VisualFrameGate()
    private val frameInFlight = AtomicBoolean(false)
    private val pendingToolCallIds = ConcurrentHashMap.newKeySet<String>()

    private val toolCallQueue = Channel<QueuedToolCall>(capacity = Channel.UNLIMITED)

    init {
        rustBridge.ensureInitialized()
        observeSettings()
        observeRustEvents()
        observeHostCommands()
        observeAccessibilitySnapshots()
        observeGeminiEvents()
        observeAudioState()
        startToolCallWorker()

        overlayController.setControlsListener(object : FloatingOverlayController.ControlsListener {
            override fun onPauseClicked() = pauseSession()
            override fun onResumeClicked() = resumeSession()
            override fun onStopClicked() = stopSession()
            override fun onToggleMuteClicked() = toggleMute()
            override fun onApprovalDecision(requestId: String, approved: Boolean) =
                respondToApproval(requestId, approved)
            override fun onInterruptClicked() = interruptCurrentTask()
        })
    }

    private fun observeSettings() {
        appScope.launch {
            settingsRepository.agentSettings.collect { cachedAgentSettings = it }
        }
        appScope.launch {
            settingsRepository.geminiSettings.collect { cachedGeminiSettings = it }
        }
        appScope.launch {
            settingsRepository.wakeWordSettings.collect { cachedWakeSettings = it }
        }
        appScope.launch {
            settingsRepository.securityPolicy.collect { rustBridge.updatePolicyConfig(it) }
        }
    }

    private fun observeAudioState() {
        appScope.launch {
            audioEngine.isMuted.collect { muted ->
                _sessionState.value = _sessionState.value.copy(isMuted = muted)
                syncOverlay(force = true)
            }
        }
        appScope.launch {
            audioEngine.isPlaying.collect { speaking ->
                _sessionState.value = _sessionState.value.copy(isAgentSpeaking = speaking)
            }
        }
        appScope.launch {
            geminiClient.connectionState.collect { conn ->
                _sessionState.value = _sessionState.value.copy(connectionState = conn)
            }
        }
        appScope.launch {
            wakeWordEngine.isListening.collect { active ->
                _sessionState.value = _sessionState.value.copy(wakeWordActive = active)
            }
        }
        appScope.launch {
            wakeWordEngine.modelReady.collect { ready ->
                _sessionState.value = _sessionState.value.copy(wakeModelReady = ready)
            }
        }
    }

    private fun observeRustEvents() {
        appScope.launch {
            rustBridge.agentEvents.collect { ev ->
                val type = ev["event_type"]?.jsonPrimitive?.contentOrNull ?: return@collect
                when (type) {
                    "state_changed" -> {
                        val sid = ev["session_id"]?.jsonPrimitive?.contentOrNull ?: ""
                        val st = ev["state"]?.jsonPrimitive?.contentOrNull ?: "idle"
                        val instr = ev["instruction"]?.jsonPrimitive?.contentOrNull
                        val act = ev["current_action"]?.jsonPrimitive?.contentOrNull
                        val err = ev["error"]?.jsonPrimitive?.contentOrNull
                        _sessionState.value = _sessionState.value.copy(
                            sessionId = sid,
                            sessionState = st,
                            currentInstruction = instr,
                            currentAction = act,
                            lastError = err ?: _sessionState.value.lastError
                        )
                        syncOverlay()
                    }
                    "plan_updated" -> {
                        ev["plan"]?.let { planEl ->
                            runCatching {
                                json.decodeFromString(TaskPlanDto.serializer(), planEl.toString())
                            }.getOrNull()?.let { plan ->
                                _sessionState.value = _sessionState.value.copy(currentPlan = plan)
                            }
                        }
                    }
                    "annotation_update" -> {
                        val items = ev["annotations"]?.jsonArray?.mapNotNull { el ->
                            runCatching {
                                json.decodeFromString(VisualAnnotationDto.serializer(), el.toString())
                            }.getOrNull()
                        } ?: emptyList()
                        overlayController.showAnnotations(items, cachedAgentSettings.enableOverlayAnnotations)
                    }
                    "clear_annotations" -> overlayController.clearAnnotations()
                    "approval_required" -> {
                        val req = ev["request"]?.let {
                            runCatching {
                                json.decodeFromString(ConfirmationRequestDto.serializer(), it.toString())
                            }.getOrNull()
                        }
                        _sessionState.value = _sessionState.value.copy(pendingApproval = req)
                        syncOverlay()
                    }
                    "clarification_required" -> {
                        val q = ev["question"]?.jsonPrimitive?.contentOrNull
                        val opts = ev["options"]?.jsonArray?.mapNotNull {
                            runCatching { it.jsonPrimitive.content }.getOrNull()
                        } ?: emptyList()
                        _sessionState.value = _sessionState.value.copy(
                            clarificationQuestion = q,
                            clarificationOptions = opts
                        )
                    }
                    "audit_logged" -> {
                        val entry = ev["entry"]?.let {
                            runCatching {
                                json.decodeFromString(AuditEntryDto.serializer(), it.toString())
                            }.getOrNull()
                        }
                        if (entry != null) {
                            val updated = (listOf(entry) + _sessionState.value.recentAudits).take(60)
                            _sessionState.value = _sessionState.value.copy(recentAudits = updated)
                            historyRepository.saveAuditEntry(entry)
                        }
                    }
                    "task_completed" -> {
                        _sessionState.value = _sessionState.value.copy(
                            pendingApproval = null,
                            clarificationQuestion = null
                        )
                        syncOverlay()
                    }
                    "interrupted" -> {
                        audioEngine.flushPlayback()
                        _sessionState.value = _sessionState.value.copy(
                            pendingApproval = null,
                            clarificationQuestion = null
                        )
                        syncOverlay()
                    }
                }
            }
        }
    }

    private fun observeHostCommands() {
        appScope.launch(ioDispatcher) {
            rustBridge.hostCommands.collect { (actionId, cmdObj) ->
                val result = hostExecutor.execute(actionId, cmdObj)
                rustBridge.submitHostResult(actionId, result)
            }
        }
    }

    private fun observeAccessibilitySnapshots() {
        appScope.launch(ioDispatcher) {
            // Seed immediately from the connected service so UI readiness reflects
            // perception without waiting for the next accessibility event.
            PhoneDexAccessibilityService.instance?.let { service ->
                val raw = runCatching { service.captureSnapshotNow() }.getOrNull()
                if (raw != null) {
                    handleAccessibilitySnapshot(raw)
                }
            }
            PhoneDexAccessibilityService.snapshots.collect { rawSnapshot ->
                handleAccessibilitySnapshot(rawSnapshot)
            }
        }
    }

    private fun handleAccessibilitySnapshot(rawSnapshot: RawScreenSnapshotDto) {
        val summary = rustBridge.pushScreenSnapshot(rawSnapshot) ?: return
        _sessionState.value = _sessionState.value.copy(screenSummary = summary)
        if (sessionActive && geminiClient.connectionState.value == ConnectionState.CONNECTED) {
            val now = System.currentTimeMillis()
            if (now - lastContextPushMs > 500L) {
                lastContextPushMs = now
                geminiClient.sendScreenContextUpdate(json.encodeToString(summary))
            }
            maybeSendVisualFrame(summary)
        }
    }

    /**
     * Controlled real-time visual stream: uploads at most one deduplicated JPEG per
     * meaningful screen change, throttled by the configured interval. Frames are never
     * queued unboundedly (latest-frame backpressure) and never sent after a session ends.
     */
    private fun maybeSendVisualFrame(summary: ScreenContextSummaryDto) {
        val cfg = sessionConfig ?: return
        if (!sessionActive) return
        if (!cachedGeminiSettings.sendVisualFrames) return
        if (summary.screenVersion == lastVisualScreenVersion) return
        if (geminiClient.connectionState.value != ConnectionState.CONNECTED) return
        if (!frameInFlight.compareAndSet(false, true)) return

        appScope.launch(ioDispatcher) {
            try {
                val latest = ScreenCaptureService.latestFrame.get()
                val bytes = latest?.jpegBytes
                    ?: PhoneDexAccessibilityService.instance?.captureCompressedScreenshot()
                if (bytes == null || bytes.isEmpty()) return@launch

                val cfgNow = sessionConfig
                if (cfgNow == null || cfgNow.sessionId != cfg.sessionId || !sessionActive) return@launch

                val capturedAtMs = latest?.capturedAtMs ?: System.currentTimeMillis()
                val hash = sha256Hex(bytes)
                val now = System.currentTimeMillis()
                val eligible = visualGate.shouldSend(
                    frameHash = hash,
                    capturedAtMs = capturedAtMs,
                    sessionActive = sessionActive && sessionConfig?.sessionId == cfg.sessionId,
                    connected = geminiClient.connectionState.value == ConnectionState.CONNECTED,
                    visualEnabled = cachedGeminiSettings.sendVisualFrames,
                    screenChanged = summary.screenVersion != lastVisualScreenVersion,
                    minIntervalMs = cachedGeminiSettings.visualFrameIntervalMs,
                    nowMs = now
                )
                if (eligible) {
                    geminiClient.sendVideoFrameJpeg(bytes)
                    lastVisualScreenVersion = summary.screenVersion
                }
            } finally {
                frameInFlight.set(false)
            }
        }
    }

    private fun startToolCallWorker() {
        appScope.launch(ioDispatcher) {
            for (job in toolCallQueue) {
                val event = job.event
                val callId = event.callId
                try {
                    if (job.epoch != sessionEpoch || !sessionActive) {
                        sendToolError(callId, event.name, "Session or task changed; tool call discarded")
                        continue
                    }
                    val resp = try {
                        rustBridge.executeToolCall(callId, event.name, event.argsJson)
                    } catch (err: Throwable) {
                        sendToolError(callId, event.name, "Tool execution failed: ${err.message ?: err.javaClass.simpleName}")
                        continue
                    }
                    geminiClient.sendToolResponse(resp.callId, event.name, resp.result)
                } finally {
                    pendingToolCallIds.remove(callId)
                }
            }
        }
    }

    private fun sendToolError(callId: String, toolName: String, message: String) {
        geminiClient.sendToolResponse(
            callId,
            toolName,
            buildJsonObject {
                put("error", message)
                put("verification", buildJsonObject { put("status", "failed") })
            }
        )
    }

    private fun observeGeminiEvents() {
        appScope.launch(ioDispatcher) {
            geminiClient.events.collect { event ->
                when (event) {
                    GeminiLiveEvent.Connected -> {
                        _sessionState.value = _sessionState.value.copy(lastError = null)
                    }
                    GeminiLiveEvent.SetupComplete -> {
                        rustBridge.setSessionState("listening")
                        PhoneDexAccessibilityService.instance?.let { svc ->
                            val summary = rustBridge.pushScreenSnapshot(svc.captureSnapshotNow())
                            if (summary != null) {
                                _sessionState.value = _sessionState.value.copy(screenSummary = summary)
                                geminiClient.sendScreenContextUpdate(json.encodeToString(summary))
                            }
                        }
                        val cfg = sessionConfig
                        if (cfg != null && cfg.voiceInputEnabled) {
                            val micGranted = permissionManager.snapshot().micGranted
                            if (!micGranted) {
                                _sessionState.value = _sessionState.value.copy(
                                    lastError = "Microphone permission revoked; voice capture is unavailable."
                                )
                            } else if (micArbiter.acquireGemini()) {
                                val started = audioEngine.startCapture { pcm ->
                                    // Guard inside the callback too: text-only or ended sessions never upload audio.
                                    val current = sessionConfig
                                    if (current != null && current.voiceInputEnabled && sessionActive &&
                                        micArbiter.owner == MicrophoneOwner.GEMINI_LIVE
                                    ) {
                                        geminiClient.sendPcmAudio16k(pcm)
                                    }
                                }
                                if (!started) {
                                    micArbiter.releaseGemini()
                                    _sessionState.value = _sessionState.value.copy(
                                        lastError = "Unable to start microphone capture for the live session."
                                    )
                                }
                            } else {
                                _sessionState.value = _sessionState.value.copy(
                                    lastError = "Microphone is still owned by another component."
                                )
                            }
                        }
                        // Text-only sessions (voiceInputEnabled=false) never start capture.
                        _sessionState.value = _sessionState.value.copy(
                            micOwner = micArbiter.owner.name,
                            voiceInputEnabled = cfg?.voiceInputEnabled ?: false,
                            voiceOutputEnabled = cfg?.voiceOutputEnabled ?: false
                        )
                    }
                    is GeminiLiveEvent.AudioChunk24k -> {
                        if (sessionConfig?.voiceOutputEnabled == true) {
                            audioEngine.enqueuePlaybackPcm24k(event.pcmBytes)
                        }
                    }
                    is GeminiLiveEvent.InputTranscript -> {
                        appendTranscript("user", event.text)
                    }
                    is GeminiLiveEvent.OutputTranscript -> {
                        appendTranscript("agent", event.text)
                    }
                    is GeminiLiveEvent.ToolCallRequested -> {
                        val callId = event.callId.ifBlank { "call-${System.nanoTime()}" }
                        val normalized = event.copy(callId = callId)
                        if (!pendingToolCallIds.add(callId)) {
                            sendToolError(callId, event.name, "Duplicate tool call id rejected")
                        } else {
                            toolCallQueue.trySend(QueuedToolCall(sessionEpoch, normalized))
                        }
                    }
                    is GeminiLiveEvent.ToolCallsCancelled -> {
                        sessionEpoch++
                        drainQueuedToolCalls()
                        rustBridge.interrupt("Gemini cancelled pending tool calls")
                    }
                    GeminiLiveEvent.Interrupted -> {
                        audioEngine.flushPlayback()
                        sessionEpoch++
                        drainQueuedToolCalls()
                        finalizeOpenTranscript("agent")
                        rustBridge.interrupt("User voice barge-in")
                    }
                    GeminiLiveEvent.GenerationComplete -> {
                        finalizeOpenTranscript("agent")
                    }
                    GeminiLiveEvent.TurnComplete -> {
                        finalizeOpenTranscript(null)
                        if (_sessionState.value.sessionState == "thinking") {
                            rustBridge.setSessionState("listening")
                        }
                    }
                    is GeminiLiveEvent.Reconnecting -> {
                        audioEngine.stopCapture()
                        micArbiter.releaseGemini()
                        _sessionState.value = _sessionState.value.copy(
                            lastError = "Reconnecting (${event.attempt}): ${event.reason}",
                            micOwner = micArbiter.owner.name
                        )
                        syncOverlay()
                    }
                    is GeminiLiveEvent.Error -> {
                        if (event.fatal) {
                            audioEngine.stopCapture()
                            micArbiter.releaseGemini()
                        }
                        _sessionState.value = _sessionState.value.copy(
                            lastError = event.message,
                            micOwner = micArbiter.owner.name
                        )
                        syncOverlay()
                    }
                    GeminiLiveEvent.Disconnected -> {
                        audioEngine.stopCapture()
                        audioEngine.stopPlayback()
                        micArbiter.releaseGemini()
                        _sessionState.value = _sessionState.value.copy(micOwner = micArbiter.owner.name)
                    }
                }
            }
        }
    }

    private fun drainQueuedToolCalls() {
        while (true) {
            val item = toolCallQueue.tryReceive().getOrNull() ?: break
            pendingToolCallIds.remove(item.event.callId)
            sendToolError(item.event.callId, item.event.name, "Tool call cancelled because the task changed")
        }
    }

    fun startLiveSession(withVoice: Boolean = true) {
        appScope.launch {
            val apiKey = settingsRepository.apiKey.value
            if (apiKey.isBlank()) {
                sessionActive = false
                rustBridge.setSessionState("idle")
                _sessionState.value = _sessionState.value.copy(
                    sessionState = "idle",
                    lastError = settingsRepository.credentialStorageError.value
                        ?: "Set your Gemini API key in Gemini Config before starting a session."
                )
                return@launch
            }

            // Release the wake-word microphone before Gemini Live acquires it.
            wakeWordEngine.stopListening()
            micArbiter.releaseWakeWord()
            micArbiter.releaseGemini()

            val sessionId = "live-${System.currentTimeMillis()}"
            val config = LiveSessionConfig(
                sessionId = sessionId,
                voiceInputEnabled = withVoice,
                voiceOutputEnabled = withVoice,
                wakeWordEnabled = cachedWakeSettings.enabled,
                visualInputEnabled = cachedGeminiSettings.sendVisualFrames
            )
            sessionConfig = config
            sessionEpoch++
            drainQueuedToolCalls()
            sessionActive = true
            lastVisualScreenVersion = -1L
            lastContextPushMs = 0L
            frameInFlight.set(false)
            visualGate.onSessionStarted()
            startForegroundSessionService()

            if (cachedAgentSettings.enableFloatingCapsule) {
                overlayController.showSessionOverlay()
            }

            _sessionState.value = _sessionState.value.copy(
                sessionId = sessionId,
                voiceInputEnabled = withVoice,
                voiceOutputEnabled = withVoice,
                micOwner = micArbiter.owner.name,
                lastError = null
            )

            val gemSettings = settingsRepository.geminiSettings.first()
            val toolsJson = rustBridge.getGeminiToolsJson()
            geminiClient.connect(
                apiKey = apiKey,
                settings = gemSettings,
                toolsDeclarationsJson = toolsJson,
                inputVoiceEnabled = withVoice,
                outputVoiceEnabled = withVoice
            )

            if (withVoice) {
                rustBridge.setSessionState("listening")
            }
        }
    }

    fun submitTextInstruction(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return

        if (settingsRepository.apiKey.value.isBlank()) {
            sessionActive = false
            rustBridge.setSessionState("idle")
            _sessionState.value = _sessionState.value.copy(
                sessionState = "idle",
                lastError = settingsRepository.credentialStorageError.value
                    ?: "Set your Gemini API key in Gemini Config before starting a session."
            )
            return
        }

        appendTranscript("user", trimmed, isFinal = true)
        sessionEpoch++
        drainQueuedToolCalls()
        rustBridge.submitUserInstruction(trimmed)
        appScope.launch {
            historyRepository.saveTurn(_sessionState.value.sessionId, "user", trimmed)
        }

        if (!sessionActive || geminiClient.connectionState.value != ConnectionState.CONNECTED) {
            startLiveSession(withVoice = false)
            appScope.launch {
                // Wait briefly for SetupComplete then dispatch text
                geminiClient.events.first { it is GeminiLiveEvent.SetupComplete }
                geminiClient.sendTextInstruction(trimmed)
            }
        } else {
            geminiClient.sendTextInstruction(trimmed)
        }
    }

    fun startWakeWordListener() {
        appScope.launch {
            if (sessionActive) return@launch
            val caps = permissionManager.snapshot()
            if (!caps.micGranted) {
                _sessionState.value = _sessionState.value.copy(
                    lastError = "Microphone permission is required for 'Hey Phone' wake word."
                )
                return@launch
            }
            val wakeSettings = settingsRepository.wakeWordSettings.first()
            if (!wakeSettings.enabled) return@launch
            if (!micArbiter.acquireWakeWord()) {
                _sessionState.value = _sessionState.value.copy(
                    lastError = "Microphone is busy; cannot start wake-word listener."
                )
                return@launch
            }

            startForegroundSessionService()
            val started = wakeWordEngine.startListening(wakeSettings) { phrase ->
                Log.i(TAG, "Wake phrase '$phrase' triggered live session")
                // Wake detector already released its AudioRecord; finish the handoff.
                micArbiter.releaseWakeWord()
                _sessionState.value = _sessionState.value.copy(micOwner = micArbiter.owner.name)
                startLiveSession(withVoice = true)
            }
            if (started) {
                rustBridge.setSessionState("wake_listening")
                _sessionState.value = _sessionState.value.copy(micOwner = micArbiter.owner.name)
            } else {
                micArbiter.releaseWakeWord()
                _sessionState.value = _sessionState.value.copy(
                    lastError = wakeWordEngine.lastError.value ?: "Unable to start wake-word listener",
                    micOwner = micArbiter.owner.name
                )
            }
        }
    }

    fun stopWakeWordListener() {
        wakeWordEngine.stopListening()
        micArbiter.releaseWakeWord()
        _sessionState.value = _sessionState.value.copy(micOwner = micArbiter.owner.name)
        if (!sessionActive) {
            rustBridge.setSessionState("idle")
        }
    }

    fun pauseSession() {
        audioEngine.setMuted(true)
        rustBridge.pause()
    }

    fun resumeSession() {
        audioEngine.setMuted(false)
        rustBridge.resume()
    }

    fun toggleMute() {
        audioEngine.setMuted(!audioEngine.isMuted.value)
    }

    fun interruptCurrentTask(reason: String = "Interrupted by user") {
        audioEngine.flushPlayback()
        sessionEpoch++
        drainQueuedToolCalls()
        rustBridge.interrupt(reason)
    }

    fun respondToApproval(requestId: String, approved: Boolean) {
        rustBridge.respondApproval(requestId, approved)
        _sessionState.value = _sessionState.value.copy(pendingApproval = null)
        syncOverlay()
    }

    fun answerClarification(option: String) {
        _sessionState.value = _sessionState.value.copy(
            clarificationQuestion = null,
            clarificationOptions = emptyList()
        )
        submitTextInstruction(option)
    }

    fun stopSession() {
        sessionActive = false
        sessionConfig = null
        sessionEpoch++
        drainQueuedToolCalls()
        pendingToolCallIds.clear()
        visualGate.onSessionEnded()
        lastVisualScreenVersion = -1L
        frameInFlight.set(false)
        audioEngine.stopCapture()
        audioEngine.stopPlayback()
        micArbiter.releaseAll()
        geminiClient.disconnect()
        rustBridge.stop()
        overlayController.hideSessionOverlay()
        _sessionState.value = _sessionState.value.copy(
            pendingApproval = null,
            clarificationQuestion = null,
            clarificationOptions = emptyList(),
            currentAction = null,
            voiceInputEnabled = false,
            voiceOutputEnabled = false,
            micOwner = micArbiter.owner.name
        )

        // Resume wake word automatically if enabled in settings
        if (cachedWakeSettings.enabled && permissionManager.snapshot().micGranted) {
            startWakeWordListener()
        } else {
            context.stopService(Intent(context, AgentSessionService::class.java))
        }
    }

    /** Called when the Android service is destroyed to release microphone/audio resources. */
    fun onServiceDestroyed() {
        audioEngine.stopCapture()
        audioEngine.stopPlayback()
        wakeWordEngine.stopListening()
        micArbiter.releaseAll()
        frameInFlight.set(false)
        _sessionState.value = _sessionState.value.copy(micOwner = micArbiter.owner.name)
    }

    /** Called when permissions may have changed; stops capture if microphone access was revoked. */
    fun onCapabilitiesChanged() {
        val caps = permissionManager.snapshot()
        if (!caps.micGranted) {
            var changed = false
            if (audioEngine.isCapturing.value) {
                audioEngine.stopCapture()
                micArbiter.releaseGemini()
                changed = true
            }
            if (wakeWordEngine.isListening.value) {
                wakeWordEngine.stopListening()
                micArbiter.releaseWakeWord()
                changed = true
            }
            if (changed) {
                _sessionState.value = _sessionState.value.copy(
                    lastError = "Microphone permission revoked; audio capture stopped.",
                    micOwner = micArbiter.owner.name
                )
            }
        }
    }

    private fun startForegroundSessionService() {
        val intent = Intent(context, AgentSessionService::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent)
        } else {
            context.startService(intent)
        }
    }

    private fun appendTranscript(
        speaker: String,
        text: String,
        isFinal: Boolean = false
    ) {
        val nowMs = System.currentTimeMillis()
        val updated = synchronized(transcriptLock) {
            val nextList = transcriptReducer.append(
                current = _sessionState.value.transcripts,
                speaker = speaker,
                text = text,
                isFinal = isFinal,
                nowMs = nowMs
            ) ?: return@synchronized false
            _sessionState.value = _sessionState.value.copy(transcripts = nextList)
            true
        }
        if (updated) {
            syncOverlay(force = false, isTranscriptFinal = isFinal)
        }
    }

    private fun finalizeOpenTranscript(speaker: String?) {
        val nowMs = System.currentTimeMillis()
        val finalized = synchronized(transcriptLock) {
            val (nextList, messages) = transcriptReducer.finalizeAll(
                current = _sessionState.value.transcripts,
                speaker = speaker,
                nowMs = nowMs
            ) ?: return@synchronized null
            _sessionState.value = _sessionState.value.copy(transcripts = nextList)
            messages
        } ?: return
        val sid = _sessionState.value.sessionId
        for (message in finalized) {
            if (message.text.isBlank()) continue
            val st = _sessionState.value.sessionState
            val userBargeIn = message.speaker == "user" &&
                (st == "executing" || st == "awaiting_approval")
            if (userBargeIn) {
                // A new user command during execution/approval is recorded by the
                // instruction itself; avoid duplicate turns in the Rust store.
                audioEngine.flushPlayback()
                sessionEpoch++
                drainQueuedToolCalls()
                rustBridge.submitUserInstruction(message.text)
            } else {
                rustBridge.recordTranscript(message.speaker, message.text, isFinal = true)
            }
            appScope.launch {
                historyRepository.saveTurn(sid, message.speaker, message.text)
            }
        }
        syncOverlay(force = false, isTranscriptFinal = true)
    }

    private fun syncOverlay(force: Boolean = true, isTranscriptFinal: Boolean = false) {
        val snap = _sessionState.value
        val transcript = snap.transcripts.lastOrNull()?.text
        val nowMs = System.nanoTime() / 1_000_000L
        if (!overlaySyncGate.shouldSync(
                state = snap.sessionState,
                task = snap.currentInstruction,
                action = snap.currentAction,
                transcript = transcript,
                isMuted = snap.isMuted,
                pendingApprovalId = snap.pendingApproval?.requestId,
                errorText = snap.lastError,
                nowMs = nowMs,
                force = force,
                isTranscriptFinal = isTranscriptFinal
            )
        ) {
            return
        }
        overlayController.updateState(
            state = snap.sessionState,
            task = snap.currentInstruction,
            action = snap.currentAction,
            transcript = transcript,
            isMuted = snap.isMuted,
            pendingApproval = snap.pendingApproval,
            errorText = snap.lastError,
            planSteps = snap.currentPlan?.steps ?: emptyList(),
            activeStepIndex = snap.currentPlan?.activeStepIndex
        )
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TAG = "AgentOrchestrator"
    }
}
