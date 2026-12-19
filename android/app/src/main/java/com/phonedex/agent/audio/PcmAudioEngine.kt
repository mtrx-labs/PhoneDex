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

/**
 * Decides whether captured microphone PCM should be replaced with silence to prevent
 * the agent's own loudspeaker output from looping back into Gemini Live as user speech.
 * External headsets/Bluetooth keep full-duplex barge-in active.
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
        hasHeadsetOutput: Boolean,
        nowMs: Long
    ): Boolean {
        if (hasHeadsetOutput) return false
        if (isPlaying) return true
        val endedAt = lastPlaybackEndMs
        return endedAt >= 0L && (nowMs - endedAt) < echoTailMs
    }

    companion object {
        // Covers AudioTrack hardware buffer drain + room decay after final write()
        const val DEFAULT_ECHO_TAIL_MS = 350L
    }
}

/**
 * Full-duplex PCM audio engine:
 * - Captures 16 kHz 16-bit LE mono PCM with hardware AEC/NS when supported.
 * - Plays 24 kHz 16-bit LE mono PCM from Gemini Live with instant barge-in flush.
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
    private val echoGate = SpeakerEchoGate()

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
    }

    private fun exitCommunicationMode() {
        val am = audioManager ?: return
        val prev = previousAudioMode ?: return
        previousAudioMode = null
        runCatching { am.mode = prev }
    }

    private fun hasHeadsetOutput(): Boolean {
        val am = audioManager ?: return false
        val outputs = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull()
            ?: return false
        return outputs.any { dev ->
            when (dev.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE -> true
                else -> Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    dev.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            }
        }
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

        if (AcousticEchoCanceler.isAvailable()) {
            aec = runCatching {
                AcousticEchoCanceler.create(recorder.audioSessionId)?.apply { enabled = true }
            }.getOrNull()
        }
        if (NoiseSuppressor.isAvailable()) {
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
                    val suppressForEcho = echoGate.shouldSuppress(
                        isPlaying = _isPlaying.value,
                        hasHeadsetOutput = hasHeadsetOutput(),
                        nowMs = nowMs
                    )
                    if (_isMuted.value || suppressForEcho) {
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
