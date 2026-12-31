package com.hermesvox

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * #635: speech-active RMS and gain measurement.
 *
 * A whole-clip RMS is dominated by the silence around and between phrases, so a whisper-quiet
 * profile and a normal profile can look close on a long reply with pauses. This measures only
 * the speech-active frames:
 *
 *  - split into non-overlapping [FRAME_MS] frames;
 *  - a frame is active when its RMS is at or above the larger of [ABSOLUTE_FLOOR] (-50.5 dBFS)
 *    and [RELATIVE_GATE] × the loudest frame (20 dB below peak);
 *  - speech-active RMS is the RMS of the samples in active frames only;
 *  - gain is dB relative to [TARGET_SPEECH_RMS] (nominal conversational speech, 0.10 RMS,
 *    inside the app's own 0.05–0.20 conversational range), so whisper-quiet is a negative gain.
 *
 * Pure JVM, deterministic, no Android types. The Python handoff in
 * `scripts/speech_rms_bench.py` implements the same recipe so a desktop render and a device
 * measurement are comparable.
 */
data class SpeechMeasurement(
    val sampleRate: Int,
    val totalSamples: Int,
    val durationSeconds: Double,
    val frames: Int,
    val activeFrames: Int,
    val activeSeconds: Double,
    val activeFraction: Double,
    val speechActiveRms: Double,
    val peakAbs: Double,
    val peakDbfs: Double,
    val gainDb: Double,
    val clippingFraction: Double,
) {
    /** Compact fields for a speech log line (no spaces). */
    fun fields(): String =
        "rmsActive=" + SpeechEnv.num(speechActiveRms.toFloat(), 4) +
            " gainDb=" + SpeechEnv.num(gainDb.toFloat(), 2) +
            " activeMs=" + (activeSeconds * 1000.0).toLong() +
            " peakDbfs=" + SpeechEnv.num(peakDbfs.toFloat(), 2) +
            " clip=" + SpeechEnv.num(clippingFraction.toFloat(), 4)
}

object SpeechLevel {
    const val FRAME_MS = 20
    const val ABSOLUTE_FLOOR = 0.003f
    const val RELATIVE_GATE = 0.1f
    const val TARGET_SPEECH_RMS = 0.10f
    const val CLIP_LEVEL = 0.999f
    const val FLOOR_DB = -120.0

    fun measure(samples: FloatArray, sampleRate: Int): SpeechMeasurement {
        if (samples.isEmpty() || sampleRate <= 0) {
            return SpeechMeasurement(
                sampleRate = sampleRate, totalSamples = samples.size, durationSeconds = 0.0,
                frames = 0, activeFrames = 0, activeSeconds = 0.0, activeFraction = 0.0,
                speechActiveRms = 0.0, peakAbs = 0.0, peakDbfs = FLOOR_DB, gainDb = FLOOR_DB,
                clippingFraction = 0.0,
            )
        }
        val frameSamples = max(1, sampleRate * FRAME_MS / 1000)
        val frames = (samples.size + frameSamples - 1) / frameSamples
        val frameRms = DoubleArray(frames)
        var peak = 0.0
        var clipped = 0
        for (f in 0 until frames) {
            val from = f * frameSamples
            val to = minOf(samples.size, from + frameSamples)
            var sum = 0.0
            for (i in from until to) {
                val v = samples[i].toDouble()
                sum += v * v
                val a = kotlin.math.abs(v)
                if (a > peak) peak = a
                if (a >= CLIP_LEVEL) clipped++
            }
            val n = to - from
            frameRms[f] = if (n > 0) sqrt(sum / n) else 0.0
        }
        val peakFrame = frameRms.maxOrNull() ?: 0.0
        val gate = max(ABSOLUTE_FLOOR.toDouble(), peakFrame * RELATIVE_GATE)
        var activeSq = 0.0
        var activeN = 0L
        var activeFrames = 0
        for (f in 0 until frames) {
            if (frameRms[f] >= gate && frameRms[f] > 0.0) {
                activeFrames++
                val from = f * frameSamples
                val to = minOf(samples.size, from + frameSamples)
                for (i in from until to) {
                    val v = samples[i].toDouble()
                    activeSq += v * v
                    activeN++
                }
            }
        }
        val activeRms = if (activeN > 0) sqrt(activeSq / activeN) else 0.0
        fun db(x: Double): Double = if (x > 0.0) 20.0 * log10(x) else FLOOR_DB
        return SpeechMeasurement(
            sampleRate = sampleRate,
            totalSamples = samples.size,
            durationSeconds = samples.size.toDouble() / sampleRate,
            frames = frames,
            activeFrames = activeFrames,
            activeSeconds = activeN.toDouble() / sampleRate,
            activeFraction = activeN.toDouble() / samples.size,
            speechActiveRms = activeRms,
            peakAbs = peak,
            peakDbfs = db(peak),
            gainDb = db(activeRms / TARGET_SPEECH_RMS),
            clippingFraction = clipped.toDouble() / samples.size,
        )
    }
}
