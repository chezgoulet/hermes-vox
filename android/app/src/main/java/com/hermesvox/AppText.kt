package com.hermesvox

import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * AppText — small locale helpers shared by the pure-JVM layers (0.11 localisation, #528
 * LOC3–LOC5). The UI itself reads Android string resources; these helpers exist for the
 * language logic and policy objects that have no Context.
 */
object AppText {

    /** Normalise any stored tag/code to the 0.11 supported set, falling back to English. */
    fun locale(language: String?): String {
        val c = language?.trim()?.lowercase(Locale.ROOT)?.replace('_', '-')?.substringBefore('-')
        return if (c in AppLocale.SUPPORTED) c!! else AppLocale.FALLBACK
    }

    fun pick(language: String?, en: String, fr: String, es: String): String = when (locale(language)) {
        "fr" -> fr
        "es" -> es
        else -> en
    }

    fun localeObject(language: String?): Locale = Locale.forLanguageTag(locale(language))

    /** Locale-aware decimal number: `1,0` in French/Spanish, `1.0` in English. */
    fun decimal(value: Double, language: String?, decimals: Int = 1): String {
        val symbols = DecimalFormatSymbols(localeObject(language))
        val fmt = DecimalFormat("0." + "0".repeat(decimals), symbols)
        return fmt.format(value)
    }

    /** Locale-aware size in megabytes (the catalogue numbers are decimal MB). */
    fun megabytes(value: Double, language: String?): String =
        when (locale(language)) {
            "fr" -> "${decimal(value, language)} Mo"
            "es" -> "${decimal(value, language)} MB"
            else -> "${decimal(value, "en")} MB"
        }
}
