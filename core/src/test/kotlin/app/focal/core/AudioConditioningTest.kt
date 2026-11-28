package app.focal.core

import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AudioConditioningTest {
    @Test
    fun acSilentPeakIgnoresConstantDcBiasWhileKeepingQuietSpeech() {
        val dcOnly = ShortArray(16_000) { 6_000 }
        assertTrue(AudioConditioning.isAcSilentPeak(dcOnly))
        assertNull(AudioConditioning.prepareWindowSamples(dcOnly, padLeadInMs = 160L))

        val quietOnDc = ShortArray(16_000) { i -> (6_000 + if (i % 40 < 20) 120 else -120).toShort() }
        assertFalse(AudioConditioning.isAcSilentPeak(quietOnDc))
        assertNotNull(AudioConditioning.prepareWindowSamples(quietOnDc))
    }

    @Test
    fun prepareWindowSamplesBoostsQuietSpeechWithoutAmplifyingStationaryNoise() {
        // Stationary room hiss: uniform amplitude across all frames -> crest ~ 1.0 -> gain stays 1.0x.
        var rng = 1234567L
        val stationaryNoise = ShortArray(16_000) {
            rng = rng * 6364136223846793005L + 1442695040888963407L
            (((rng ushr 33) % 161) - 80).toShort()
        }
        val noisePrepared = assertNotNull(AudioConditioning.prepareWindowSamples(stationaryNoise))
        val rawNoisePeak = stationaryNoise.maxOf { abs(it.toInt()) } / 32_768f
        val outNoisePeak = noisePrepared.maxOf { abs(it) }
        assertEquals(rawNoisePeak, outNoisePeak, 0.002f)

        // Quiet syllabic speech: silence floor (25%) + quiet active speech (75% at ~-34 dBFS) -> boosted cleanly.
        val quietSpeech = ShortArray(16_000) { i ->
            val active = (i / 1_600) % 4 != 0
            val amp = if (active) 600 else 20
            (if ((i % 32) < 16) amp else -amp).toShort()
        }
        val boosted = assertNotNull(AudioConditioning.prepareWindowSamples(quietSpeech, padLeadInMs = 160L))
        assertEquals(16_000 + 2_560, boosted.size)
        // First 2,560 samples (160 ms) are exact synthetic silence.
        assertTrue(boosted.take(2_560).all { it == 0f })
        val rawSpeechPeak = 600 / 32_768f
        val boostedPeak = boosted.drop(2_560).maxOf { abs(it) }
        assertTrue(boostedPeak > rawSpeechPeak * 5f, "expected quiet speech boost, got $boostedPeak vs $rawSpeechPeak")
        assertTrue(boostedPeak <= 0.91f)
    }

    @Test
    fun shiftTokensForLeadInDropsPhantomSilenceTokensAndAlignsRealOnsets() {
        val raw = listOf(
            AsrToken(" ", 0.04, 0.08, -1.2), // wholly inside 160 ms synthetic lead-in
            AsrToken(" Some", 0.14, 0.18, -0.05), // straddles 0.16s onset
            AsrToken(" festivals", 0.36, 0.44, -0.02),
        )
        val shifted = AudioConditioning.shiftTokensForLeadIn(raw, 160L)
        assertEquals(2, shifted.size)
        assertEquals(" Some", shifted[0].text)
        assertEquals(0.0, shifted[0].startSec, 1e-6)
        assertEquals(0.16, shifted[0].durationSec, 1e-6)
        assertEquals(" festivals", shifted[1].text)
        assertEquals(0.20, shifted[1].startSec, 1e-6)
        assertEquals(0.44, shifted[1].durationSec, 1e-6)
    }

    @Test
    fun conditionedDetectorBoostsQuietSpeechAboveThresholdAndRejectsDcAndHiss() {
        val detector = AudioConditioning.conditionedDetector { w ->
            sqrt(w.sumOf { it.toDouble() * it } / w.size) > 0.03
        }
        // Feed 10 windows of quiet room floor + strong DC offset: must never trigger speech.
        repeat(10) { k ->
            val floorWin = FloatArray(512) { i -> 0.18f + (if ((i + k) % 2 == 0) 0.0005f else -0.0005f) }
            assertFalse(detector.isSpeech(floorWin))
        }
        // Feed quiet speech (~0.004 RMS, well below raw 0.03 threshold, but 8x above floor): triggers speech!
        val quietVoiced = FloatArray(512) { i -> 0.18f + (if ((i % 16) < 8) 0.004f else -0.004f) }
        assertTrue(detector.isSpeech(quietVoiced))
    }
}
