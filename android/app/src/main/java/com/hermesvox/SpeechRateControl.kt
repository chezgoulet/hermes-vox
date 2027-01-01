package com.hermesvox

import kotlin.math.roundToInt

/**
 * #388: the Settings mapping for the one persisted speech-rate axis.
 *
 * The policy ([SpeechRate]) owns the bounds, the 0.1 grid, the stored string and the engine
 * composition. This object is the pure UI edge: sticky slider positions, the rate at one
 * position and the locale-formatted value line. Keeping the arithmetic here means a unit test
 * can hold the screen against the policy without Android, and the slider cannot round or clamp
 * differently from what the engines use.
 */
object SpeechRateControl {

    /** Layout resource names, named once so the screen and its static tests agree. */
    const val ROW = "row_speech_rate"
    const val SEEK = "set_seek_speech_rate"
    const val VALUE = "set_speech_rate_val"

    /** Slider positions: 0.7..2.0 in 0.1 steps is 13 moves. */
    val STEPS: Int = ((SpeechRate.MAX - SpeechRate.MIN) / SpeechRate.STEP).roundToInt()

    /** The value a slider position stands for, always on the policy grid. */
    fun rateAt(progress: Int): Float {
        val p = progress.coerceIn(0, STEPS)
        return SpeechRate.snap(SpeechRate.MIN + p * SpeechRate.STEP)
    }

    /** The slider position for a stored/raw rate, rounded to the nearest step. */
    fun progressOf(rate: Float): Int {
        val snapped = SpeechRate.sanitize(rate)
        return ((snapped - SpeechRate.MIN) / SpeechRate.STEP).roundToInt().coerceIn(0, STEPS)
    }

    /** The value line: `1.3×` in English, `1,3×` in French/Spanish. */
    fun label(rate: Float, locale: String?): String {
        val shown = if (AppText.locale(locale) == AppText.locale(AppLocale.FALLBACK)) {
            SpeechRate.format(rate)
        } else {
            AppText.decimal(SpeechRate.sanitize(rate).toDouble(), locale)
        }
        return shown + "×"
    }
}
