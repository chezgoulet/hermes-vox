package com.hermesvox

import android.content.SharedPreferences

/**
 * SttLanguage — the rules behind Settings → Hearing → "Spoken language".
 *
 * The row exists on Pierre's branch, and it was a lie: it offered a language for
 * every recogniser, including the `.en` Whisper checkpoints and the English-only
 * transducers, which cannot decode anything but English. A choice stored there was
 * silently discarded by [ModelCatalog.whisperLanguage] on the next call.
 *
 * Here the row is a consequence of the selected recogniser instead of a second
 * opinion about it:
 *
 *  - **hidden** unless the recogniser that will actually run is multilingual
 *    (the multilingual Whisper exports — [ModelCatalog.isMultilingualStt]);
 *  - when it is shown, the chosen code is the one passed to the recogniser
 *    (`OfflineWhisperStt` reads [ModelCatalog.KEY_STT_LANGUAGE]);
 *  - when an English-only model is selected while a non-English language is
 *    stored, [englishOnlyMismatch] is true and Settings offers the matching
 *    multilingual model **with its real download size** instead of leaving the
 *    choice to be dropped in silence ([multilingualSibling]).
 *
 * Pure Kotlin (no Android deps) so every branch above is testable off-device.
 */
object SttLanguage {

    /** C4: the auto sentinel — follow the resolved UI locale. Existing stored values
     *  (including "" for Whisper auto-detect, and de/it) are preserved. */
    const val AUTO = "auto"

    /** One entry of the picker. [code] is what the recogniser receives (after [effectiveCode]). */
    data class Choice(val code: String, val label: String)

    /**
     * The offered languages, in the order a French-first owner meets them. [AUTO]
     * follows the app/UI locale; "" is Whisper's own auto-detect and stays valid for
     * existing installs. English-only models still decode English only.
     */
    val CHOICES: List<Choice> = listOf(
        Choice(AUTO, "Auto"),
        Choice("", "Auto-detect"),
        Choice("fr", "Français (France)"),
        Choice("en", "English"),
        Choice("es", "Español"),
        Choice("de", "Deutsch"),
        Choice("it", "Italiano"),
    )

    /** Localised choices for the covered locales; English keeps [CHOICES]. */
    fun choices(locale: String?): List<Choice> = when (AppText.locale(locale)) {
        "fr" -> listOf(
            Choice(AUTO, "Auto (suivre l'application)"),
            Choice("", "Détection automatique"),
            Choice("fr", "Français (France)"),
            Choice("en", "Anglais"),
            Choice("es", "Espagnol"),
            Choice("de", "Allemand"),
            Choice("it", "Italien"),
        )
        "es" -> listOf(
            Choice(AUTO, "Auto (seguir la aplicación)"),
            Choice("", "Detección automática"),
            Choice("fr", "Francés (Francia)"),
            Choice("en", "Inglés"),
            Choice("es", "Español"),
            Choice("de", "Alemán"),
            Choice("it", "Italiano"),
        )
        else -> CHOICES
    }

    /** The human label for a stored code; an unknown code is shown as itself, never
     *  disguised as a language this build knows. */
    fun label(code: String?, locale: String = AppLocale.FALLBACK): String {
        val c = code.orEmpty().trim().lowercase()
        return choices(locale).firstOrNull { it.code == c }?.label
            ?: if (c.isEmpty()) AppText.pick(locale, "Auto-detect", "Détection automatique", "Detección automática") else c
    }

    /**
     * Resolve the stored `stt_language` value against the resolved UI locale. A missing
     * key or the new [AUTO] sentinel follows the UI locale; every existing stored value
     * (including "" = Whisper auto-detect) is returned unchanged.
     */
    fun effectiveCode(stored: String?, appLocale: String): String {
        val c = stored?.trim()?.lowercase()
        return if (c == null || c == AUTO) appLocale else c
    }

    /**
     * Migration path for recognition following locale: an install with no
     * `stt_language` key gets [AUTO] once. A stored value — including "" — is never
     * rewritten, so existing choices keep their meaning.
     */
    interface Store {
        fun contains(key: String): Boolean
        fun putString(key: String, value: String)
    }

    fun migrate(store: Store) {
        if (!store.contains(ModelCatalog.KEY_STT_LANGUAGE)) {
            store.putString(ModelCatalog.KEY_STT_LANGUAGE, AUTO)
        }
    }

    fun migrate(prefs: SharedPreferences) = migrate(object : Store {
        override fun contains(key: String): Boolean = prefs.contains(key)
        override fun putString(key: String, value: String) {
            prefs.edit().putString(key, value).apply()
        }
    })

    /**
     * The recogniser that will actually run: the streaming arm when one is selected
     * (it replaces the shipped model), else the shipped model.
     */
    fun chosenModel(shippedModel: String?, streamingModel: String?): String? =
        if (ModelCatalog.isStreamingStt(streamingModel)) streamingModel else shippedModel

    /** Is the language row shown? Only for the on-device recogniser, and only when
     *  that recogniser can decode a language at all. */
    fun rowVisible(backend: String?, shippedModel: String?, streamingModel: String?): Boolean =
        backend?.trim() == ModelCatalog.BACKEND_ONDEVICE &&
            ModelCatalog.isMultilingualStt(chosenModel(shippedModel, streamingModel))

    /**
     * The stored language cannot be honoured: an English-only recogniser is selected
     * and the owner picked something other than English. This is the state the old
     * row hid — the pref looked saved and was thrown away at decode time.
     */
    fun englishOnlyMismatch(
        shippedModel: String?,
        streamingModel: String?,
        code: String?,
        appLocale: String = AppLocale.FALLBACK,
    ): Boolean {
        val model = chosenModel(shippedModel, streamingModel) ?: return false
        if (ModelCatalog.isMultilingualStt(model)) return false
        val c = effectiveCode(code, appLocale)
        return c.isNotEmpty() && c != "en"
    }

    /**
     * The multilingual model to offer when [modelId] cannot hear the chosen language.
     * Same size tier where one exists (tiny/base/small), else the balanced default —
     * the honest "closest model that does hear you", never a promise of an identical
     * download.
     */
    fun multilingualSibling(modelId: String?): String = when (modelId?.trim()) {
        "whisper-tiny" -> "whisper-tiny-multi"
        "whisper-base" -> "whisper-base-multi"
        "whisper-small" -> "whisper-small-multi"
        else -> "whisper-base-multi"
    }
}
