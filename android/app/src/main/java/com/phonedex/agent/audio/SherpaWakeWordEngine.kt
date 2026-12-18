package com.phonedex.agent.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Log
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.phonedex.agent.data.WakeWordSettings
import com.phonedex.agent.di.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local on-device wake-word detector backed directly by Sherpa-ONNX KeywordSpotter.
 * Processes microphone audio strictly locally; never streams audio to Gemini before activation.
 * Suspends and releases AudioRecord while a Gemini Live session owns the microphone.
 */
@Singleton
class SherpaWakeWordEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {
    private val scope = CoroutineScope(ioDispatcher)

    private var spotter: KeywordSpotter? = null
    private var stream: OnlineStream? = null
    private var audioRecord: AudioRecord? = null
    private var listenJob: Job? = null

    private val _isListening = MutableStateFlow(false)
    val isListening: StateFlow<Boolean> = _isListening.asStateFlow()

    private val _modelReady = MutableStateFlow(false)
    val modelReady: StateFlow<Boolean> = _modelReady.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Synchronized
    fun ensureInitialized(settings: WakeWordSettings): Boolean {
        if (spotter != null) return true
        return runCatching {
            val transducer = OnlineTransducerModelConfig().apply {
                encoder = "kws/encoder-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
                decoder = "kws/decoder-epoch-12-avg-2-chunk-16-left-64.onnx"
                joiner = "kws/joiner-epoch-12-avg-2-chunk-16-left-64.int8.onnx"
            }
            val modelConfig = OnlineModelConfig().apply {
                this.transducer = transducer
                tokens = "kws/tokens.txt"
                numThreads = 2
                debug = false
                provider = "cpu"
                modelType = "zipformer2"
                modelingUnit = "bpe"
                bpeVocab = "kws/bpe.model"
            }
            val featConfig = FeatureConfig().apply {
                sampleRate = SAMPLE_RATE
                featureDim = 80
                dither = 0.0f
            }
            val kwsConfig = KeywordSpotterConfig().apply {
                this.featConfig = featConfig
                this.modelConfig = modelConfig
                maxActivePaths = 4
                keywordsFile = "kws/keywords.txt"
                keywordsScore = settings.sensitivityScore.coerceIn(0.5f, 3.0f)
                keywordsThreshold = settings.triggerThreshold.coerceIn(0.05f, 0.95f)
                numTrailingBlanks = 1
            }

            val instance = KeywordSpotter(context.assets, kwsConfig)
            spotter = instance
            stream = instance.createStream("")
            _modelReady.value = true
            _lastError.value = null
            true
        }.getOrElse { err ->
            Log.e(TAG, "Failed to initialize Sherpa-ONNX KWS", err)
            _lastError.value = err.message ?: "Sherpa-ONNX initialization failed"
            _modelReady.value = false
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun startListening(settings: WakeWordSettings, onWakeDetected: (String) -> Unit): Boolean {
        if (!settings.enabled) return false
        if (_isListening.value) return true
        if (!ensureInitialized(settings)) return false

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) {
            _lastError.value = "AudioRecord unavailable on this device"
            return false
        }

        val recorder = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf * 2, 6400)
            )
        }.getOrNull()

        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder?.release()
            _lastError.value = "Microphone busy or permission denied"
            return false
        }

        audioRecord = recorder
        recorder.startRecording()
        _isListening.value = true
        _lastError.value = null

        listenJob = scope.launch {
            val shortBuf = ShortArray(1600) // 100ms at 16 kHz
            val floatBuf = FloatArray(1600)
            val currentSpotter = spotter ?: return@launch
            var currentStream = stream ?: currentSpotter.createStream("").also { stream = it }

            while (isActive && _isListening.value) {
                val read = recorder.read(shortBuf, 0, shortBuf.size)
                if (read > 0) {
                    for (i in 0 until read) {
                        floatBuf[i] = shortBuf[i] / 32768.0f
                    }
                    val samples = if (read == floatBuf.size) floatBuf else floatBuf.copyOf(read)
                    currentStream.acceptWaveform(samples, SAMPLE_RATE)

                    while (currentSpotter.isReady(currentStream)) {
                        currentSpotter.decode(currentStream)
                        val result = currentSpotter.getResult(currentStream)
                        if (result.keyword.isNotBlank()) {
                            Log.i(TAG, "Wake word detected locally: ${result.keyword}")
                            currentSpotter.reset(currentStream)
                            // Suspend mic ownership immediately before handing off to Gemini Live
                            stopListening()
                            onWakeDetected(result.keyword)
                            return@launch
                        }
                    }
                }
            }
        }
        return true
    }

    /**
     * Releases AudioRecord cleanly so Gemini Live can acquire the microphone.
     */
    fun stopListening() {
        _isListening.value = false
        listenJob?.cancel()
        listenJob = null
        runCatching {
            audioRecord?.stop()
            audioRecord?.release()
        }
        audioRecord = null
    }

    @Synchronized
    fun release() {
        stopListening()
        runCatching { stream?.release() }
        stream = null
        runCatching { spotter?.release() }
        spotter = null
        _modelReady.value = false
    }

    companion object {
        private const val TAG = "SherpaWakeWordEngine"
        private const val SAMPLE_RATE = 16000
    }
}
