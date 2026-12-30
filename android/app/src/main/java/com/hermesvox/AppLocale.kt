package com.hermesvox

import android.app.LocaleManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import java.util.Locale

/**
 * AppLocale — the one locale resolver for the localisation contract (docs/LOCALISATION.md).
 *
 * The app language is a single preference ([KEY]) with the sentinel [AUTO] (the default)
 * plus an explicit override for each language in [SUPPORTED]: English, French and Spanish
 * for 0.11. [AUTO] follows the device's ordered locale list, taking the first supported
 * language and falling back to [FALLBACK] (English) when none is supported. An explicit
 * override wins over the device.
 *
 * The resolver is the single source for UI resources, recognition and voice capability
 * checks. Pure JVM core (the overloads taking tags) plus the thin Android adapters for the
 * platform's per-app locale APIs:
 *
 *  - API 33+ ([LocaleManager]) sets the app's locales directly; the platform recreates the
 *    activities and drives resource selection;
 *  - below API 33 AppCompat's [AppCompatDelegate.setApplicationLocales] backports the same
 *    behaviour through its own storage;
 *  - device languages come from [Configuration.locales] on API 24+ (the app's minSdk), with
 *    [Locale.getDefault] as the last-resort fallback.
 *
 * Migration ([migrate]) writes the [AUTO] sentinel once for an install that has no app
 * language stored, normalises old tags like `fr-FR` to `fr`, and resets an unsupported or
 * blank value to [AUTO]. It never touches `stt_language`: existing recogniser values stay
 * valid (see [SttLanguage]).
 */
object AppLocale {

    const val KEY = "app_language"
    const val AUTO = "auto"
    const val FALLBACK = "en"

    /** The 0.11 supported set, in the order the picker offers it. */
    val SUPPORTED: List<String> = listOf("en", "fr", "es")

    /** Stored picker tokens: the auto sentinel plus the supported overrides. */
    val CHOICES: List<String> = listOf(AUTO) + SUPPORTED

    /** Normalise a stored or offered choice to `auto` or a language code. An explicit
     *  language outside [SUPPORTED] is kept here so [resolve] can apply the English
     *  fallback deterministically instead of silently switching to the device. */
    fun normalizeChoice(raw: String?): String {
        val v = raw?.trim()?.lowercase(Locale.ROOT)?.replace('_', '-').orEmpty()
        if (v.isEmpty() || v == AUTO || v == "system" || v == "default") return AUTO
        return v.substringBefore('-')
    }

    /** Resolve the effective language code from an app-language choice and the device's
     *  ordered locale tags. Explicit supported override wins; `auto` takes the first
     *  supported device locale; unsupported explicit values and unsupported devices fall
     *  back to English. */
    fun resolve(choice: String?, deviceTags: List<String>): String {
        val c = normalizeChoice(choice)
        if (c != AUTO) return if (c in SUPPORTED) c else FALLBACK
        for (tag in deviceTags) {
            val lang = tag.trim().lowercase(Locale.ROOT).replace('_', '-').substringBefore('-')
            if (lang in SUPPORTED) return lang
        }
        return FALLBACK
    }

    fun resolve(choice: String?, deviceTag: String?): String =
        resolve(choice, listOfNotNull(deviceTag))

    /** The BCP-47 tag passed to recognition and speech. */
    fun localeTag(choice: String?, deviceTags: List<String>): String = resolve(choice, deviceTags)

    /** A [Locale] for the resolved code (safe for an unsupported input: it resolves first). */
    fun localeOf(code: String?): Locale = Locale.forLanguageTag(resolve(code, emptyList()))

    // ---- SharedPreferences adapters ------------------------------------------------

    fun choice(prefs: SharedPreferences): String = normalizeChoice(prefs.getString(KEY, null))

    fun store(prefs: SharedPreferences, choice: String) {
        prefs.edit().putString(KEY, normalizeChoice(choice)).apply()
    }

    /** One-shot, idempotent migration path: a missing key becomes [AUTO]; a stored tag
     *  normalises to its language; an unsupported value resets to [AUTO]. */
    interface Store {
        fun contains(key: String): Boolean
        fun getString(key: String): String?
        fun putString(key: String, value: String)
    }

    private class PrefsStore(private val prefs: SharedPreferences) : Store {
        override fun contains(key: String): Boolean = prefs.contains(key)
        override fun getString(key: String): String? = prefs.getString(key, null)
        override fun putString(key: String, value: String) {
            prefs.edit().putString(key, value).apply()
        }
    }

    fun migrate(prefs: SharedPreferences) = migrate(PrefsStore(prefs))

    fun migrate(store: Store) {
        val present = store.contains(KEY)
        val raw = if (present) store.getString(KEY) else null
        val normalized = normalizeChoice(raw)
        val next = if (normalized == AUTO || normalized in SUPPORTED) normalized else AUTO
        if (!present || raw != next) store.putString(KEY, next)
    }

    // ---- Android locale APIs -------------------------------------------------------

    /** The device's ordered locale tags: [Configuration.locales] on API 24+ (minSdk 24),
     *  falling back to the JVM default when the configuration has no locales. */
    fun deviceLanguageTags(context: Context): List<String> {
        val configuration = context.resources.configuration
        val out = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 24) {
            val locales = configuration.locales
            for (i in 0 until locales.size()) out.add(locales[i].toLanguageTag())
        }
        if (out.isEmpty()) out.add(Locale.getDefault().toLanguageTag())
        return out
    }

    fun current(context: Context): String =
        resolve(prefsOf(context).getString(KEY, null), deviceLanguageTags(context))

    fun current(context: Context, prefs: SharedPreferences): String =
        resolve(choice(prefs), deviceLanguageTags(context))

    fun languageTag(context: Context): String = current(context)

    fun locale(context: Context): Locale = Locale.forLanguageTag(current(context))

    fun locale(context: Context, prefs: SharedPreferences): Locale =
        Locale.forLanguageTag(current(context, prefs))

    /**
     * Apply a stored choice to the Android locale system. API 33+ uses [LocaleManager]
     * directly; older releases use AppCompat's backport. [AUTO] clears the per-app override
     * so the phone's own locale list applies (with the resolver's English fallback when the
     * device language is not in the supported set).
     */
    fun apply(context: Context, choice: String) {
        val normalized = normalizeChoice(choice)
        val resolved = resolve(normalized, deviceLanguageTags(context))
        if (Build.VERSION.SDK_INT >= 33) {
            val manager = context.getSystemService(LocaleManager::class.java)
            if (manager != null) {
                manager.applicationLocales = if (normalized == AUTO) {
                    LocaleList.getEmptyLocaleList()
                } else {
                    LocaleList.forLanguageTags(resolved)
                }
                return
            }
        }
        AppCompatDelegate.setApplicationLocales(
            if (normalized == AUTO) LocaleListCompat.getEmptyLocaleList()
            else LocaleListCompat.forLanguageTags(resolved)
        )
    }

    fun apply(context: Context, prefs: SharedPreferences) = apply(context, choice(prefs))

    private fun prefsOf(context: Context): SharedPreferences =
        context.getSharedPreferences("hv", Context.MODE_PRIVATE)
}
