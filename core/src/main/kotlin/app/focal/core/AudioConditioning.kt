package app.focal.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * Decode-only audio conditioning for quiet speech, microphone DC offsets, and unpadded window onsets.
 *
 * Saved `audio.pcm` is never modified: conditioning runs on transient float buffers fed to Silero VAD
 * ([conditionedDetector]) and to Parakeet Ultra ([prepareWindowSamples]), with synthetic lead-in padding
 * stripped from returned token times ([shiftTokensForLeadIn]) before persistence.
 */
object AudioConditioning {
    private const val FRAME_SAMPLES = 320 // 20 ms at 16 kHz
    private const val MIN_FRAMES_FOR_AGN = 4
    private const val TARGET_ACTIVE_RMS = 0.14f
    private const val MIN_ACTIVE_RMS = 0.0004f
    private const val MIN_FLOOR_RMS = 0.00008f
    private const val MIN_SNR_CREST = 2.1f
    private const val MAX_WINDOW_GAIN = 22.0f
    private const val PEAK_HEADROOM = 0.90f

    /** True when the AC-coupled peak (after subtracting constant DC offset) is below [silencePeakDbfs]. */
    fun isAcSilentPeak(pcm: ShortArray, silencePeakDbfs: Double = SpeechTuning.SILENCE_PEAK_DBFS): Boolean {
        if (pcm.isEmpty()) return true
        var sum = 0.0
        for (s in pcm) sum += s.toDouble()
        val mean = sum / pcm.size
        var maxAc = 0.0
        for (s in pcm) {
            val ac = abs(s.toDouble() - mean)
            if (ac > maxAc) maxAc = ac
        }
        return maxAc <= 0.0 || 20.0 * log10(maxAc / 32_768.0) < silencePeakDbfs
    }

    /**
     * Converts [pcm] into a DC-centered, optionally constant-gain-normalized float buffer with [padLeadInMs]
     * of leading pure silence, or returns null when the AC-coupled signal is below [silencePeakDbfs].
     *
     * Applying a single constant scalar gain across the whole window preserves intra-window log-Mel dynamics
     * and avoids AGC pumping between words while keeping pure room noise (`P90 / P15 < 2.1`) unamplified.
     */
    fun prepareWindowSamples(
        pcm: ShortArray,
        padLeadInMs: Long = 0L,
        enableAgn: Boolean = true,
        silencePeakDbfs: Double = SpeechTuning.SILENCE_PEAK_DBFS,
    ): FloatArray? {
        if (pcm.isEmpty()) return null
        var sum = 0.0
        for (s in pcm) sum += s.toDouble() / 32_768.0
        val mean = (sum / pcm.size).toFloat()

        var peak = 0f
        for (s in pcm) {
            val ax = abs(s / 32_768f - mean)
            if (ax > peak) peak = ax
        }
        if (peak <= 0f || 20.0 * log10(peak.toDouble()) < silencePeakDbfs) return null

        var gain = 1f
        val numFrames = pcm.size / FRAME_SAMPLES
        if (enableAgn && numFrames >= MIN_FRAMES_FOR_AGN) {
            val frameRms = FloatArray(numFrames)
            var idx = 0
            for (f in 0 until numFrames) {
                var sq = 0.0
                repeat(FRAME_SAMPLES) {
                    val v = pcm[idx++] / 32_768f - mean
                    sq += v.toDouble() * v.toDouble()
                }
                frameRms[f] = sqrt(sq / FRAME_SAMPLES).toFloat()
            }
            frameRms.sort()
            val floorRms = frameRms[numFrames * 15 / 100]
            val activeRms = frameRms[numFrames * 90 / 100]
            if (activeRms > MIN_ACTIVE_RMS && activeRms < TARGET_ACTIVE_RMS &&
                activeRms >= MIN_SNR_CREST * maxOf(floorRms, MIN_FLOOR_RMS)
            ) {
                val candidate = minOf(MAX_WINDOW_GAIN, TARGET_ACTIVE_RMS / activeRms, PEAK_HEADROOM / peak)
                if (candidate > 1.05f) gain = candidate
            }
        }

        val padSamples = (padLeadInMs.coerceAtLeast(0L) * SpeechTuning.SAMPLES_PER_MS).toInt()
        val out = FloatArray(padSamples + pcm.size)
        for (i in pcm.indices) {
            val scaled = (pcm[i] / 32_768f - mean) * gain
            out[padSamples + i] = scaled.coerceIn(-1f, 1f)
        }
        return out
    }

    /**
     * Shifts token timestamps back by [padLeadInMs] so stored `AsrToken` times stay aligned to `audioStartMs`
     * in `audio.pcm`. Any token emitted wholly inside the synthetic silence lead-in is dropped.
     */
    fun shiftTokensForLeadIn(tokens: List<AsrToken>, padLeadInMs: Long): List<AsrToken> {
        if (padLeadInMs <= 0L || tokens.isEmpty()) return tokens
        val padSec = padLeadInMs / 1000.0
        val out = ArrayList<AsrToken>(tokens.size)
        for (token in tokens) {
            val endSec = token.startSec + token.durationSec
            if (endSec <= padSec && token.durationSec > 0.0) continue
            if (token.startSec < padSec && endSec <= padSec) continue
            val newStart = maxOf(0.0, token.startSec - padSec)
            val newDur = maxOf(0.0, endSec - padSec - newStart)
            out += token.copy(startSec = newStart, durationSec = newDur)
        }
        return out
    }

    /**
     * Wraps a [SpeechDetector] (Silero VAD) with a causal, allocation-free DC blocker and noise-floor-crested
     * speech envelope conditioner so quiet speech triggers VAD reliably without amplifying steady background hiss.
     */
    fun conditionedDetector(delegate: SpeechDetector): SpeechDetector {
        val scratch = FloatArray(SpeechTuning.VAD_WINDOW_SAMPLES)
        var initialized = false
        var dcEstimate = 0f
        var floorRms = 0.0004f
        var envelope = 0f
        val release = exp(-SpeechTuning.VAD_WINDOW_SAMPLES.toDouble() / SpeechTuning.SAMPLE_RATE / 0.45).toFloat()

        return SpeechDetector { window ->
            require(window.size == scratch.size) { "Expected ${scratch.size} VAD samples." }
            if (!initialized) {
                var m = 0.0
                for (x in window) m += x.toDouble()
                dcEstimate = (m / window.size).toFloat()
            }
            var sq = 0.0
            for (i in window.indices) {
                val x = window[i]
                dcEstimate = 0.999f * dcEstimate + 0.001f * x
                val ac = x - dcEstimate
                scratch[i] = ac
                sq += ac.toDouble() * ac.toDouble()
            }
            val rms = sqrt(sq / window.size).toFloat()
            if (!initialized) {
                floorRms = rms.coerceIn(0.00005f, 0.005f)
                initialized = true
            } else if (rms < floorRms) {
                floorRms = 0.85f * floorRms + 0.15f * rms
            } else {
                floorRms = minOf(0.015f, floorRms * 1.002f + 1e-6f)
            }
            envelope = maxOf(rms, envelope * release)
            if (envelope > 2.0f * maxOf(floorRms, MIN_FLOOR_RMS) && envelope < 0.06f) {
                val g = minOf(MAX_WINDOW_GAIN, 0.06f / maxOf(envelope, 1e-6f))
                for (i in scratch.indices) {
                    scratch[i] = (scratch[i] * g).coerceIn(-1f, 1f)
                }
            }
            delegate.isSpeech(scratch)
        }
    }
}
