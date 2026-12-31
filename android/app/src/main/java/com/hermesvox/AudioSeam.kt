package com.hermesvox

import kotlin.math.abs
import kotlin.math.min

/**
 * #651 boundary sound: trim the engine's leading/trailing near-silence to the profile's short
 * margins and insert the profile seam gap between streamed chunks.
 *
 * Trimming never touches the speech itself: only samples below [SILENCE_FLOOR] outside the
 * first/last voiced sample are removed, and at least `leadTrimMs`/`tailTrimMs` of the original
 * silence is kept so the boundary has a short, click-free ramp rather than a hard cut. The
 * streamed gap is prepended to the following chunk, which keeps [SherpaTts]'s speech-cursor
 * accounting consistent (the gap is charged to the phrase that follows, exactly as its comment
 * describes). One-shot `play()` uses the same trim with no inter-chunk gap.
 */
internal object AudioSeam {
    const val SILENCE_FLOOR = 1e-4f

    fun prepare(
        samples: FloatArray,
        sampleRate: Int,
        profile: TtsProfile?,
        gapBeforeMs: Int = 0,
    ): FloatArray {
        if (profile == null || !profile.chunked || samples.isEmpty() || sampleRate <= 0) return samples
        var first = 0
        while (first < samples.size && abs(samples[first]) <= SILENCE_FLOOR) first++
        if (first >= samples.size) return samples   // all silent: caller's audioIsSilent handles it
        var last = samples.size - 1
        while (last >= first && abs(samples[last]) <= SILENCE_FLOOR) last--

        val leadKeep = profile.leadTrimMs * sampleRate / 1000
        val tailKeep = profile.tailTrimMs * sampleRate / 1000
        val start = maxOf(0, first - leadKeep)
        val end = minOf(samples.size, last + 1 + tailKeep)
        val trimmed = samples.copyOfRange(start, end)

        // Fade only inside the kept silence, so the first/last voiced sample is unchanged.
        val leadSilence = (first - start).coerceAtMost(trimmed.size)
        if (leadSilence > 0) {
            for (i in 0 until leadSilence) trimmed[i] *= i.toFloat() / leadSilence
        }
        val tailSilence = (end - (last + 1)).coerceIn(0, trimmed.size)
        if (tailSilence > 0) {
            val tailStart = trimmed.size - tailSilence
            for (i in 0 until tailSilence) {
                trimmed[tailStart + i] *= (tailSilence - i - 1).toFloat() / tailSilence
            }
        }

        val gapSamples = if (gapBeforeMs > 0) gapBeforeMs * sampleRate / 1000 else 0
        if (gapSamples <= 0) return trimmed
        val out = FloatArray(gapSamples + trimmed.size)
        System.arraycopy(trimmed, 0, out, gapSamples, trimmed.size)
        return out
    }
}
