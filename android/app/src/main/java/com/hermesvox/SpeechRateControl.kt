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

    /** The 1.0× default position on the scale: 3 of 13 steps, not the midpoint. */
    val DEFAULT_PROGRESS: Int = progressOf(SpeechRate.DEFAULT)

    /** Where the default sits along the track as a 0..1 fraction (3/13, not 1/2). */
    val DEFAULT_FRACTION: Float = DEFAULT_PROGRESS.toFloat() / STEPS.toFloat()

    /** Where any slider position sits along the track as a 0..1 fraction. */
    fun fractionOf(progress: Int): Float =
        progress.coerceIn(0, STEPS).toFloat() / STEPS.toFloat()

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
