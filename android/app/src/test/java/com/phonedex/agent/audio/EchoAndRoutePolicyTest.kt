package com.phonedex.agent.audio

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EchoAndRoutePolicyTest {

    @Test
    fun `audio route classification identifies speaker wired headset and bluetooth comm`() {
        assertEquals(OutputRoute.BUILTIN_SPEAKER, AudioRoutePolicy.classify(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertEquals(OutputRoute.WIRED_HEADSET, AudioRoutePolicy.classify(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertEquals(OutputRoute.WIRED_HEADSET, AudioRoutePolicy.classify(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertEquals(OutputRoute.BLUETOOTH_COMM, AudioRoutePolicy.classify(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertEquals(OutputRoute.BLUETOOTH_COMM, AudioRoutePolicy.classify(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertEquals(OutputRoute.USB_HEADSET, AudioRoutePolicy.classify(AudioDeviceInfo.TYPE_USB_HEADSET))

        assertTrue(OutputRoute.WIRED_HEADSET.isHeadsetIsolated)
        assertTrue(OutputRoute.BLUETOOTH_COMM.isHeadsetIsolated)
        assertTrue(OutputRoute.USB_HEADSET.isHeadsetIsolated)
        assertFalse(OutputRoute.BUILTIN_SPEAKER.isHeadsetIsolated)
        assertFalse(OutputRoute.UNKNOWN.isHeadsetIsolated)

        // A2DP is playback-only and does not guarantee a communication mic route.
        assertEquals(OutputRoute.UNKNOWN, AudioRoutePolicy.classify(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
    }

    @Test
    fun `communication route prefers wired headset then bluetooth comm then speaker`() {
        val speaker = AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val wired = AudioDeviceInfo.TYPE_WIRED_HEADSET
        val bt = AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        val usb = AudioDeviceInfo.TYPE_USB_HEADSET

        assertEquals(wired, AudioRoutePolicy.selectPreferredCommunicationDeviceType(listOf(speaker, bt, usb, wired)))
        assertEquals(bt, AudioRoutePolicy.selectPreferredCommunicationDeviceType(listOf(speaker, bt, usb)))
        assertEquals(usb, AudioRoutePolicy.selectPreferredCommunicationDeviceType(listOf(speaker, usb)))
        assertEquals(speaker, AudioRoutePolicy.selectPreferredCommunicationDeviceType(listOf(speaker)))
        assertEquals(
            speaker,
            AudioRoutePolicy.selectPreferredCommunicationDeviceType(
                listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, speaker)
            )
        )
        assertNull(AudioRoutePolicy.selectPreferredCommunicationDeviceType(emptyList()))
        assertNull(
            AudioRoutePolicy.selectPreferredCommunicationDeviceType(
                listOf(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP)
            )
        )
    }

    @Test
    fun `built-in speaker suppresses mic playback only when hardware AEC is unavailable`() {
        val gate = SpeakerEchoGate()
        val policy = MicCapturePolicy(gate)

        assertTrue(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = true,
                outputRoute = OutputRoute.BUILTIN_SPEAKER,
                hardwareAecActive = false,
                nowMs = 100L
            )
        )
        assertFalse(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = true,
                outputRoute = OutputRoute.BUILTIN_SPEAKER,
                hardwareAecActive = true,
                nowMs = 100L
            )
        )
    }

    @Test
    fun `wired headset and bluetooth comm route keep full-duplex mic open even without AEC`() {
        val gate = SpeakerEchoGate()
        val policy = MicCapturePolicy(gate)

        for (route in listOf(OutputRoute.WIRED_HEADSET, OutputRoute.BLUETOOTH_COMM, OutputRoute.USB_HEADSET)) {
            assertFalse(
                "Expected full-duplex capture on $route",
                policy.shouldReplaceWithSilence(
                    isMuted = false,
                    isPlaying = true,
                    outputRoute = route,
                    hardwareAecActive = false,
                    nowMs = 100L
                )
            )
        }
    }

    @Test
    fun `playback tail suppresses only non-isolated routes without AEC and expires`() {
        val gate = SpeakerEchoGate(echoTailMs = 350L)
        val policy = MicCapturePolicy(gate)
        gate.onPlaybackEnded(nowMs = 500L)

        assertTrue(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = false,
                outputRoute = OutputRoute.BUILTIN_SPEAKER,
                hardwareAecActive = false,
                nowMs = 700L
            )
        )
        assertFalse(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = false,
                outputRoute = OutputRoute.WIRED_HEADSET,
                hardwareAecActive = false,
                nowMs = 700L
            )
        )
        assertFalse(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = false,
                outputRoute = OutputRoute.BLUETOOTH_COMM,
                hardwareAecActive = false,
                nowMs = 700L
            )
        )
        assertFalse(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = false,
                outputRoute = OutputRoute.BUILTIN_SPEAKER,
                hardwareAecActive = true,
                nowMs = 700L
            )
        )
        assertFalse(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = false,
                outputRoute = OutputRoute.BUILTIN_SPEAKER,
                hardwareAecActive = false,
                nowMs = 850L
            )
        )
    }

    @Test
    fun `playback flush clears echo tail immediately`() {
        val gate = SpeakerEchoGate(echoTailMs = 350L)
        val policy = MicCapturePolicy(gate)
        gate.onPlaybackEnded(nowMs = 1000L)
        assertTrue(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = false,
                outputRoute = OutputRoute.BUILTIN_SPEAKER,
                hardwareAecActive = false,
                nowMs = 1010L
            )
        )

        gate.onPlaybackFlushed()
        assertFalse(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = false,
                outputRoute = OutputRoute.BUILTIN_SPEAKER,
                hardwareAecActive = false,
                nowMs = 1010L
            )
        )
    }

    @Test
    fun `muted microphone always sends silence regardless of route or AEC`() {
        val gate = SpeakerEchoGate()
        gate.onPlaybackEnded(nowMs = 100L)
        val policy = MicCapturePolicy(gate)

        assertTrue(
            policy.shouldReplaceWithSilence(
                isMuted = true,
                isPlaying = false,
                outputRoute = OutputRoute.WIRED_HEADSET,
                hardwareAecActive = true,
                nowMs = 110L
            )
        )
        assertTrue(
            policy.shouldReplaceWithSilence(
                isMuted = true,
                isPlaying = true,
                outputRoute = OutputRoute.BLUETOOTH_COMM,
                hardwareAecActive = true,
                nowMs = 110L
            )
        )
        assertTrue(
            policy.shouldReplaceWithSilence(
                isMuted = true,
                isPlaying = false,
                outputRoute = OutputRoute.BUILTIN_SPEAKER,
                hardwareAecActive = false,
                nowMs = 110L
            )
        )
    }

    @Test
    fun `user interruption during agent speech is uploaded when full-duplex is viable`() {
        val gate = SpeakerEchoGate()
        val policy = MicCapturePolicy(gate)
        val playingHeldSet = listOf(OutputRoute.WIRED_HEADSET, OutputRoute.BLUETOOTH_COMM)

        // Full-duplex route or speaker+AEC: user voice during agent playback is sent.
        for (route in playingHeldSet) {
            assertFalse(
                policy.shouldReplaceWithSilence(
                    isMuted = false,
                    isPlaying = true,
                    outputRoute = route,
                    hardwareAecActive = false,
                    nowMs = 200L
                )
            )
        }
        assertFalse(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = true,
                outputRoute = OutputRoute.BUILTIN_SPEAKER,
                hardwareAecActive = true,
                nowMs = 200L
            )
        )

        // After barge-in flush, capture continues immediately on speaker+AEC.
        gate.onPlaybackFlushed()
        assertFalse(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = false,
                outputRoute = OutputRoute.BUILTIN_SPEAKER,
                hardwareAecActive = true,
                nowMs = 210L
            )
        )

        // Safe fallback: speaker without AEC discards mic PCM during speech, so
        // acoustic barge-in via the microphone is explicitly unavailable there.
        assertTrue(
            policy.shouldReplaceWithSilence(
                isMuted = false,
                isPlaying = true,
                outputRoute = OutputRoute.BUILTIN_SPEAKER,
                hardwareAecActive = false,
                nowMs = 200L
            )
        )
    }

    @Test
    fun `audio format constants preserve 16k capture 24k playback and 1280 byte chunks`() {
        assertEquals(16000, PcmAudioEngine.CAPTURE_SAMPLE_RATE)
        assertEquals(24000, PcmAudioEngine.PLAYBACK_SAMPLE_RATE)
        assertEquals(1280, PcmAudioEngine.CHUNK_BYTES)
    }
}
