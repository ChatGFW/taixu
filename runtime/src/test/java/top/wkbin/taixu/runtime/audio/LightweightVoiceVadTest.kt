package top.wkbin.taixu.runtime.audio

import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import top.wkbin.taixu.core.datastore.VadSensitivity

class LightweightVoiceVadTest {

    private fun silenceFrame(amplitude: Int = 20, size: Int = 320, seed: Int = 1): ShortArray {
        val rng = Random(seed)
        return ShortArray(size) { rng.nextInt(-amplitude, amplitude + 1).toShort() }
    }

    private fun voicedFrame(
        frameIndex: Int,
        amplitude: Double = 7_500.0,
        sampleRate: Int = 16_000,
        size: Int = 320,
    ): ShortArray {
        val baseSample = frameIndex * size
        return ShortArray(size) { i ->
            val t = (baseSample + i).toDouble() / sampleRate
            val s = 0.7 * sin(2.0 * PI * 440.0 * t) + 0.3 * sin(2.0 * PI * 880.0 * t)
            (s * amplitude).roundToInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
        }
    }

    private fun highFreqNoiseFrame(amplitude: Int = 6_000, size: Int = 320, seed: Int = 42): ShortArray {
        val rng = Random(seed)
        return ShortArray(size) { idx ->
            // Alternating high-frequency polarity drives ZCR near 1.0 -> non-speech noise
            val sign = if (idx % 2 == 0) 1 else -1
            (sign * rng.nextInt(amplitude / 2, amplitude)).toShort()
        }
    }

    @Test
    fun `quiet noise floor never false triggers`() {
        val vad = LightweightVoiceVad(VadConfig.fromSensitivity(VadSensitivity.BALANCED))
        repeat(60) { i ->
            val decision = vad.processFrame(silenceFrame(amplitude = 25, seed = i))
            assertFalse(decision.speechActive)
            assertEquals(VadEvent.None, decision.event)
        }
    }

    @Test
    fun `detects speech start preserves preroll and emits speech end after hangover`() {
        val config = VadConfig.fromSensitivity(VadSensitivity.BALANCED)
        val vad = LightweightVoiceVad(config)

        // 15 frames of quiet noise to calibrate floor and populate preRoll
        repeat(15) { i ->
            val d = vad.processFrame(silenceFrame(amplitude = 18, seed = 100 + i))
            assertEquals(VadEvent.None, d.event)
        }

        // 20 frames (400 ms) of speech-like tone
        var started = false
        repeat(20) { i ->
            val d = vad.processFrame(voicedFrame(i))
            if (d.event == VadEvent.SpeechStart) started = true
        }
        assertTrue("Expected SpeechStart after speech frames", started)

        // Silence frames until hangover finishes
        var ended: VadEvent.SpeechEnd? = null
        repeat(config.hangoverFrames + 4) { i ->
            val d = vad.processFrame(silenceFrame(amplitude = 18, seed = 200 + i))
            if (d.event is VadEvent.SpeechEnd) {
                ended = d.event
            }
        }
        val finalEnd = ended
        assertNotNull("Expected SpeechEnd after hangover", finalEnd)
        // Includes preRoll + speech + hangover frames
        assertTrue("Duration should include speech + hangover", finalEnd!!.durationMs >= 400L)
        assertTrue("PCM samples should exceed voiced frames alone", finalEnd.pcmSamples.size > 20 * 320)
    }

    @Test
    fun `rejects high zero crossing rate ultrasonic noise`() {
        val vad = LightweightVoiceVad(VadConfig.fromSensitivity(VadSensitivity.SENSITIVE))
        repeat(10) { i -> vad.processFrame(silenceFrame(amplitude = 15, seed = i)) }

        var triggered = false
        repeat(20) { i ->
            val d = vad.processFrame(highFreqNoiseFrame(amplitude = 8_000, seed = 500 + i))
            if (d.event == VadEvent.SpeechStart || d.speechActive) triggered = true
        }
        assertFalse("High-ZCR hiss should not trigger speech detection", triggered)
    }

    @Test
    fun `wav encoder emits valid 44 byte riff wave header`() {
        val pcm = voicedFrame(0, size = 160)
        val wav = PcmWavEncoder.encodeMono16Bit(pcm, sampleRateHz = 16_000)
        assertEquals(44 + pcm.size * 2, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        assertEquals("fmt ", String(wav, 12, 4, Charsets.US_ASCII))
        assertEquals("data", String(wav, 36, 4, Charsets.US_ASCII))
        val dataBytes = (wav[40].toInt() and 0xFF) or
            ((wav[41].toInt() and 0xFF) shl 8) or
            ((wav[42].toInt() and 0xFF) shl 16) or
            ((wav[43].toInt() and 0xFF) shl 24)
        assertEquals(pcm.size * 2, dataBytes)
    }
}
