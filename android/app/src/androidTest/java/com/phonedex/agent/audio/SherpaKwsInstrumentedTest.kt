package com.phonedex.agent.audio

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.DataInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Verifies that the bundled Sherpa-ONNX KWS model initializes through JNI and
 * decodes a real 16 kHz test speech asset into a keyword hit on-device.
 */
@RunWith(AndroidJUnit4::class)
class SherpaKwsInstrumentedTest {

    @Test
    fun bundledModelDetectsKeywordFromTestWav() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val assets = instrumentation.targetContext.assets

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
        val config = KeywordSpotterConfig().apply {
            featConfig = FeatureConfig().apply {
                sampleRate = 16000
                featureDim = 80
                dither = 0.0f
            }
            this.modelConfig = modelConfig
            maxActivePaths = 4
            keywordsFile = "kws/test_wavs/test_keywords.txt"
            keywordsScore = 1.5f
            keywordsThreshold = 0.25f
            numTrailingBlanks = 1
        }

        val spotter = KeywordSpotter(assets, config)
        try {
            val stream = spotter.createStream("")
            assertTrue("KeywordSpotter stream failed to initialize", stream.ptr != 0L)

            val pcm = readWavPcm16(assets.open("kws/test_wavs/0.wav").use { it.readBytes() })
            val chunk = ShortArray(1600) // 100 ms at 16 kHz
            var detected = ""
            var offset = 0
            while (offset < pcm.size && detected.isEmpty()) {
                val count = minOf(chunk.size, pcm.size - offset)
                val samples = FloatArray(count)
                for (i in 0 until count) {
                    samples[i] = pcm[offset + i] / 32768.0f
                }
                offset += count
                stream.acceptWaveform(samples, sampleRate = 16000)
                while (spotter.isReady(stream)) {
                    spotter.decode(stream)
                    val result = spotter.getResult(stream)
                    if (result.keyword.isNotBlank()) {
                        detected = result.keyword
                        spotter.reset(stream)
                        break
                    }
                }
            }
            assertTrue("Expected a keyword hit in test_wavs/0.wav", detected.isNotBlank())
            assertNotNull(detected)
        } finally {
            spotter.release()
        }
    }

    private fun readWavPcm16(wav: ByteArray): ShortArray {
        require(wav.size > 44) { "WAV asset too small" }
        // Locate the "data" chunk rather than assuming a fixed 44-byte header.
        var pos = 12
        var dataOffset = -1
        var dataSize = 0
        while (pos + 8 <= wav.size) {
            val id = String(wav, pos, 4, Charsets.US_ASCII)
            val size = ByteBuffer.wrap(wav, pos + 4, 4).order(ByteOrder.LITTLE_ENDIAN).int
            if (id == "data") {
                dataOffset = pos + 8
                dataSize = minOf(size, wav.size - dataOffset)
                break
            }
            pos += 8 + size + (size and 1)
        }
        require(dataOffset >= 0) { "No data chunk in WAV" }
        val samples = ShortArray(dataSize / 2)
        val bb = ByteBuffer.wrap(wav, dataOffset, dataSize).order(ByteOrder.LITTLE_ENDIAN)
        bb.asShortBuffer().get(samples)
        return samples
    }
}
