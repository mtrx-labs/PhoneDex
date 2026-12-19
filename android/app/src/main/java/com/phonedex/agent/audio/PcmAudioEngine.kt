package com.phonedex.agent.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.util.Log
import com.phonedex.agent.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.sqrt

/**
 * Throttles and smooths raw microphone RMS values for UI telemetry without affecting
 * audio capture or PCM streaming rate.
 */
internal class MicLevelSmoother(
    private val minIntervalMs: Long = DEFAULT_UI_UPDATE_INTERVAL_MS,
    private val attackAlpha: Float = 0.45f,
    private val releaseAlpha: Float = 0.18f,
    private val epsilon: Float = 0.005f
) {
    private var smoothed = 0f
    private var lastEmitMs = -1L

    fun update(rawLevel: Float, nowMs: Long): Float? {
        val target = rawLevel.coerceIn(0f, 1f)
        val alpha = if (target > smoothed) attackAlpha else releaseAlpha
        smoothed = (smoothed + alpha * (target - smoothed)).coerceIn(0f, 1f)
        if (lastEmitMs >= 0L && nowMs - lastEmitMs < minIntervalMs) {
            return null
        }
        val snapped = if (target == 0f && smoothed < epsilon) 0f else smoothed
        smoothed = snapped
        lastEmitMs = nowMs
        return snapped
    }

    fun reset(): Float {
        smoothed = 0f
        lastEmitMs = -1L
        return 0f
    }

    companion object {
        // ~12.5 Hz (within 10-15 Hz UI telemetry budget)
        const val DEFAULT_UI_UPDATE_INTERVAL_MS = 80L
    }
}

/** Active output route for echo control, derived from Android's communication device. */
internal enum class OutputRoute {
    BUILTIN_SPEAKER,
    BUILTIN_EARPIECE,
    WIRED_HEADSET,
    BLUETOOTH_COMM,
    USB_HEADSET,
    UNKNOWN;

    /**
     * True only for private/communication headsets where the microphone is acoustically
     * isolated from agent playback and full-duplex barge-in is viable without AEC.
     */
    val isHeadsetIsolated: Boolean
        get() = this == WIRED_HEADSET || this == BLUETOOTH_COMM || this == USB_HEADSET
}

/**
 * Pure routing rules. API 31+ passes the active communication device type here; older
 * platforms fall back to best-effort connected-device classification.
 */
internal object AudioRoutePolicy {
    fun classify(deviceType: Int): OutputRoute = when (deviceType) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> OutputRoute.BUILTIN_SPEAKER
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> OutputRoute.BUILTIN_EARPIECE
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> OutputRoute.WIRED_HEADSET
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET -> OutputRoute.BLUETOOTH_COMM
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE -> OutputRoute.USB_HEADSET
        else -> OutputRoute.UNKNOWN
    }

    /** Lower rank is preferred for communication routing. */
    fun preferenceRank(deviceType: Int): Int? = when (classify(deviceType)) {
        OutputRoute.WIRED_HEADSET -> 0
        OutputRoute.BLUETOOTH_COMM -> 1
        OutputRoute.USB_HEADSET -> 2
        OutputRoute.BUILTIN_SPEAKER -> 3
        else -> null
    }

    fun selectPreferredCommunicationDeviceType(availableTypes: List<Int>): Int? =
        availableTypes
            .mapNotNull { type -> preferenceRank(type)?.let { rank -> rank to type } }
            .minWithOrNull(compareBy<Pair<Int, Int>> { it.first })
            ?.second
}

/**
 * Decides whether captured microphone PCM should be replaced with silence to avoid
 * feeding the agent's own playback back into Gemini Live:
 *
 * - Private headsets (wired/Bluetooth communication/USB) always keep full-duplex open.
 * - Built-in speaker output keeps full-duplex only when Android's hardware AEC effect is
 *   actually available and enabled on the VOICE_COMMUNICATION recorder.
 * - Without hardware AEC on speaker, mic PCM is discarded during playback and for the
 *   echo tail as a safe fallback. In that fallback barge-in via microphone is unavailable
 *   while agent speech is playing; the UI/orb interrupt controls remain available.
 */
internal class SpeakerEchoGate(
    private val echoTailMs: Long = DEFAULT_ECHO_TAIL_MS
) {
    @Volatile
    private var lastPlaybackEndMs: Long = -1L

    fun onPlaybackEnded(nowMs: Long) {
        lastPlaybackEndMs = nowMs
    }

    fun onPlaybackFlushed() {
        lastPlaybackEndMs = -1L
    }

    fun shouldSuppress(
        isPlaying: Boolean,
        outputRoute: OutputRoute,
        hardwareAecActive: Boolean,
        nowMs: Long
    ): Boolean {
        if (outputRoute.isHeadsetIsolated) return false
        if (isPlaying) {
            // Speaker playback: without hardware echo cancellation, keep the mic closed
            // to avoid self-echo loops. With hardware AEC active, keep full-duplex open.
            return !hardwareAecActive
        }
        if (hardwareAecActive) return false
        val endedAt = lastPlaybackEndMs
        return endedAt >= 0L && (nowMs - endedAt) < echoTailMs
    }

    companion object {
        // Covers AudioTrack hardware buffer drain + room decay after final write()
        const val DEFAULT_ECHO_TAIL_MS = 350L
    }
}

/**
 * Single decision point used by the capture loop. Mute always wins; otherwise echo
 * suppression depends on the active route and whether hardware AEC is actually enabled.
 */
internal class MicCapturePolicy(
    private val echoGate: SpeakerEchoGate
) {
    fun shouldReplaceWithSilence(
        isMuted: Boolean,
        isPlaying: Boolean,
        outputRoute: OutputRoute,
        hardwareAecActive: Boolean,
        nowMs: Long
    ): Boolean {
        if (isMuted) return true
        return echoGate.shouldSuppress(
            isPlaying = isPlaying,
            outputRoute = outputRoute,
            hardwareAecActive = hardwareAecActive,
            nowMs = nowMs
        )
    }
}

/**
 * Full-duplex PCM audio engine:
 * - Captures 16 kHz 16-bit LE mono PCM with hardware AEC/NS when supported.
 * - Plays 24 kHz 16-bit LE mono PCM from Gemini Live with instant barge-in flush.
 * - Routes API 31+ communication audio to the preferred active headset/speaker device.
 *
 * Unavoidable limitations: on API < 31 the active communication route cannot be read
 * reliably, so connected-device classification is best-effort; on built-in speaker
 * without a working hardware AEC, mic PCM is silenced during playback/tail, which means
 * acoustic barge-in during agent speech is not available in that fallback.
 */
@Singleton
class PcmAudioEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val scope = CoroutineScope(ioDispatcher)
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var previousAudioMode: Int? = null
    private var communicationDeviceSelected = false
    private val echoGate = SpeakerEchoGate()
    private val micCapturePolicy = MicCapturePolicy(echoGate)

    @Volatile
    private var hardwareAecActive = false

    private fun enterCommunicationMode() {
        val am = audioManager ?: return
        if (previousAudioMode == null) {
            previousAudioMode = am.mode
        }
        runCatching {
            if (am.mode != AudioManager.MODE_IN_COMMUNICATION) {
                am.mode = AudioManager.MODE_IN_COMMUNICATION
            }
        }.onFailure { Log.w(TAG, "Unable to set MODE_IN_COMMUNICATION", it) }
        applyCommunicationRoute(am)
    }

    private fun applyCommunicationRoute(am: AudioManager) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        runCatching {
            val available = am.availableCommunicationDevices
            val preferredType = AudioRoutePolicy.selectPreferredCommunicationDeviceType(
                available.map { it.type }
            ) ?: return@runCatching
            val preferred = available.firstOrNull { it.type == preferredType } ?: return@runCatching
            communicationDeviceSelected = am.setCommunicationDevice(preferred)
            if (!communicationDeviceSelected) {
                Log.w(
                    TAG,
                    "Unable to select communication device type ${preferred.type}; keeping default route"
                )
            }
        }.onFailure { Log.w(TAG, "Unable to configure communication device", it) }
    }

    private fun exitCommunicationMode() {
        val am = audioManager ?: return
        val prev = previousAudioMode ?: return
        previousAudioMode = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && communicationDeviceSelected) {
            runCatching { am.clearCommunicationDevice() }
                .onFailure { Log.w(TAG, "Unable to clear communication device", it) }
            communicationDeviceSelected = false
        }
        runCatching { am.mode = prev }
    }

    @Suppress("DEPRECATION")
    private fun legacyOutputRoute(am: AudioManager): OutputRoute {
        // Pre-31 fallback: the active communication route is not directly queryable.
        // If speakerphone is off, trust only connected private headsets; otherwise treat
        // the route as non-isolated so echo suppression stays conservative.
        if (am.isSpeakerphoneOn) return OutputRoute.BUILTIN_SPEAKER
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: return OutputRoute.UNKNOWN
        for (dev in outputs) {
            val route = AudioRoutePolicy.classify(dev.type)
            if (route.isHeadsetIsolated) return route
        }
        return OutputRoute.UNKNOWN
    }

    private fun currentOutputRoute(): OutputRoute {
        val am = audioManager ?: return OutputRoute.UNKNOWN
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val active = runCatching { am.communicationDevice }.getOrNull()
            if (active != null) return AudioRoutePolicy.classify(active.type)
            // No readable communication device: conservatively treat as non-isolated.
            // Hardware AEC can still keep full-duplex active; otherwise suppress playback.
            return OutputRoute.UNKNOWN
        }
        return legacyOutputRoute(am)
    }

    private fun requestAudioFocus(): Boolean {
        enterCommunicationMode()
        val am = audioManager ?: return true
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs)
            .setAcceptsDelayedFocusGain(false)
            .setOnAudioFocusChangeListener { focusChange ->
                when (focusChange) {
                    AudioManager.AUDIOFOCUS_LOSS -> {
                        stopCapture()
                        flushPlayback()
                    }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        setMuted(true)
                    }
                    AudioManager.AUDIOFOCUS_GAIN -> {
                        setMuted(false)
                    }
                }
            }
            .build()
        audioFocusRequest = request
        return am.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    private fun abandonAudioFocus() {
        val request = audioFocusRequest ?: return
        audioFocusRequest = null
        runCatching { audioManager?.abandonAudioFocusRequest(request) }
        exitCommunicationMode()
    }

    private var recordJob: Job? = null
    private var playJob: Job? = null
    private var audioRecord: AudioRecord? = null
    private var audioTrack: AudioTrack? = null
    private var aec: AcousticEchoCanceler? = null
    private var noiseSuppressor: NoiseSuppressor? = null

    private val playbackQueue = Channel<ByteArray>(capacity = 128)

    private val _isCapturing = MutableStateFlow(false)
    val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()

    private val _isMuted = MutableStateFlow(false)
    val isMuted: StateFlow<Boolean> = _isMuted.asStateFlow()

    private val _micLevel = MutableStateFlow(0f)
    val micLevel: StateFlow<Float> = _micLevel.asStateFlow()
    private val micLevelSmoother = MicLevelSmoother()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    fun setMuted(muted: Boolean) {
        _isMuted.value = muted
    }

    @SuppressLint("MissingPermission")
    fun startCapture(onPcmChunk: (ByteArray) -> Unit): Boolean {
        stopCapture()
        val minBuf = AudioRecord.getMinBufferSize(
            CAPTURE_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return false
        val bufferSize = maxOf(minBuf * 2, CHUNK_BYTES * 4)

        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                CAPTURE_SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSize
            )
        }.getOrNull() ?: return false

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return false
        }

        hardwareAecActive = false
        if (runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)) {
            val effect = runCatching {
                AcousticEchoCanceler.create(recorder.audioSessionId)
            }.getOrNull()
            if (effect != null) {
                val enabled = runCatching {
                    effect.enabled = true
                    effect.enabled
                }.getOrDefault(false)
                if (enabled) {
                    aec = effect
                    hardwareAecActive = true
                } else {
                    runCatching { effect.release() }
                    Log.w(TAG, "Hardware AEC could not be enabled; speaker playback will use mic fallback")
                }
            }
        }
        if (runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)) {
            noiseSuppressor = runCatching {
                NoiseSuppressor.create(recorder.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }

        requestAudioFocus()
        audioRecord = recorder
        recorder.startRecording()
        _isCapturing.value = true

        recordJob = scope.launch {
            val buffer = ByteArray(CHUNK_BYTES)
            val silence = ByteArray(CHUNK_BYTES)
            while (isActive && _isCapturing.value) {
                val read = recorder.read(buffer, 0, buffer.size)
                if (read > 0) {
                    val nowMs = System.nanoTime() / 1_000_000L
                    val isMuted = _isMuted.value
                    val suppressForEcho = micCapturePolicy.shouldReplaceWithSilence(
                        isMuted = isMuted,
                        isPlaying = _isPlaying.value,
                        outputRoute = if (isMuted) OutputRoute.UNKNOWN else currentOutputRoute(),
                        hardwareAecActive = hardwareAecActive,
                        nowMs = nowMs
                    )
                    if (suppressForEcho) {
                        micLevelSmoother.reset()
                        _micLevel.value = 0f
                        onPcmChunk(silence)
                    } else {
                        val rawLevel = computeRmsNormalized(buffer, read)
                        micLevelSmoother.update(rawLevel, nowMs)?.let { smoothed ->
                            _micLevel.value = smoothed
                        }
                        onPcmChunk(buffer.copyOf(read))
                    }
                }
            }
        }
        return true
    }

    fun stopCapture() {
        _isCapturing.value = false
        hardwareAecActive = false
        micLevelSmoother.reset()
        _micLevel.value = 0f
        recordJob?.cancel()
        recordJob = null
        runCatching { aec?.release() }
        aec = null
        runCatching { noiseSuppressor?.release() }
        noiseSuppressor = null
        runCatching {
            audioRecord?.stop()
            audioRecord?.release()
        }
        audioRecord = null
        if (playJob?.isActive != true) {
            abandonAudioFocus()
        }
    }

    fun ensurePlaybackStarted() {
        if (playJob?.isActive == true) return
        requestAudioFocus()
        val minBuf = AudioTrack.getMinBufferSize(
            PLAYBACK_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(PLAYBACK_SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(minBuf * 2, 9600))
            .build()

        audioTrack = track
        track.play()

        playJob = scope.launch {
            for (chunk in playbackQueue) {
                if (!isActive) break
                // Filter tiny all-zero leading PCM chunks per Gemini Live guidelines
                if (chunk.size <= 4 && chunk.all { it == 0.toByte() }) continue
                _isPlaying.value = true
                runCatching {
                    track.write(chunk, 0, chunk.size)
                }.onFailure { Log.w(TAG, "AudioTrack write failed", it) }
                if (playbackQueue.isEmpty) {
                    echoGate.onPlaybackEnded(System.nanoTime() / 1_000_000L)
                    _isPlaying.value = false
                }
            }
            echoGate.onPlaybackEnded(System.nanoTime() / 1_000_000L)
            _isPlaying.value = false
        }
    }

    fun enqueuePlaybackPcm24k(pcmBytes: ByteArray) {
        if (pcmBytes.isEmpty()) return
        ensurePlaybackStarted()
        playbackQueue.trySend(pcmBytes)
    }

    /**
     * Immediately stops and drains queued agent speech on user barge-in.
     */
    fun flushPlayback() {
        while (playbackQueue.tryReceive().isSuccess) {
            // drain buffered audio chunks
        }
        echoGate.onPlaybackFlushed()
        _isPlaying.value = false
        runCatching {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.play()
        }
    }

    fun stopPlayback() {
        flushPlayback()
        playJob?.cancel()
        playJob = null
        runCatching {
            audioTrack?.stop()
            audioTrack?.release()
        }
        audioTrack = null
        if (recordJob?.isActive != true) {
            abandonAudioFocus()
        }
    }

    private fun computeRmsNormalized(bytes: ByteArray, length: Int): Float {
        if (length < 2) return 0f
        val samples = length / 2
        val bb = ByteBuffer.wrap(bytes, 0, length).order(ByteOrder.LITTLE_ENDIAN)
        var sumSq = 0.0
        for (i in 0 until samples) {
            val s = bb.short.toDouble()
            sumSq += s * s
        }
        val rms = sqrt(sumSq / samples)
        return (rms / 8000.0).toFloat().coerceIn(0f, 1f)
    }

    companion object {
        private const val TAG = "PcmAudioEngine"
        const val CAPTURE_SAMPLE_RATE = 16000
        const val PLAYBACK_SAMPLE_RATE = 24000
        // 40 ms chunks at 16 kHz mono 16-bit = 1280 bytes
        const val CHUNK_BYTES = 1280
    }
}
