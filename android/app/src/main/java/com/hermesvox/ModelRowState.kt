package com.hermesvox

import java.util.Locale

/**
 * ModelRowState — the one place a model's download facts become the words on its
 * row (#219). It is pure JVM: the Models screen feeds in the SAME
 * [ModelDownloads.State] the download path publishes and the SAME acceptance
 * [ModelLicences] enforces, and this object turns them into a label, an action,
 * progress and a tone. No second copy of the state machine, no Android types,
 * so every branch is unit-testable without a device.
 *
 * Tone is supplementary only: every state is spelled out in [Row.state] text, so
 * nothing is conveyed by colour alone.
 */
object ModelRowState {

    /** What the row is saying, in the order a person meets it. */
    enum class Stage {
        NOT_INSTALLED,
        NEEDS_LICENCE,
        QUEUED,
        DOWNLOADING,
        WAITING_NETWORK,
        VERIFYING,
        UNPACKING,
        PAUSED,
        CANNOT_START,
        INSTALLED
    }

    /** What the row's button does. [NONE] renders a disabled button. */
    enum class Action { DOWNLOAD, REVIEW_LICENCE, PAUSE, CANCEL, RESUME, NONE }

    /** Supplementary colour. The label always carries the meaning on its own. */
    enum class Tone { NEUTRAL, WARN, OK, DANGER }

    data class Row(
        val stage: Stage,
        val state: String,
        val action: Action,
        val actionLabel: String,
        /** 0..1 when the transfer reported a total; null when it did not. */
        val progress: Float? = null,
        /** True while the transfer is moving but cannot be measured yet. */
        val indeterminate: Boolean = false,
        val tone: Tone = Tone.NEUTRAL
    )

    /**
     * Map the download state (the exact object [ModelDownloads] hands the UI) and the
     * licence gate (the exact check [ModelDownloader] enforces) to display facts.
     *
     * Precedence: an installed model is simply installed — its licence was already
     * accepted on the way in. Otherwise a non-permissive licence that has not been
     * accepted IS the state, because no download can start until it is.
     */
    fun of(
        state: ModelDownloads.State,
        licence: ModelLicence?,
        licenceAccepted: Boolean,
        locale: String = AppLocale.FALLBACK,
    ): Row {
        fun L(en: String, fr: String, es: String) = AppText.pick(locale, en, fr, es)
        if (state is ModelDownloads.State.Installed) {
            return Row(Stage.INSTALLED, L("Installed and ready", "Installé et prêt", "Instalado y listo"),
                Action.NONE, L("Installed", "Installé", "Instalado"), tone = Tone.OK)
        }
        if (licence != null && !licenceAccepted) {
            return Row(
                Stage.NEEDS_LICENCE,
                L("Needs a licence accepted — ${licence.name}",
                  "Licence à accepter — ${licence.name}",
                  "Se requiere aceptar una licencia — ${licence.name}"),
                Action.REVIEW_LICENCE,
                L("Review licence", "Lire la licence", "Revisar licencia"),
                tone = Tone.WARN
            )
        }
        return when (state) {
            ModelDownloads.State.Installed ->
                Row(Stage.INSTALLED, L("Installed and ready", "Installé et prêt", "Instalado y listo"),
                    Action.NONE, L("Installed", "Installé", "Instalado"), tone = Tone.OK)

            ModelDownloads.State.Idle ->
                Row(Stage.NOT_INSTALLED, L("Not installed", "Non installé", "No instalado"),
                    Action.DOWNLOAD, L("Download", "Télécharger", "Descargar"))

            ModelDownloads.State.Queued ->
                Row(Stage.QUEUED,
                    L("Waiting — downloads run one at a time",
                      "En attente — les téléchargements se font un par un",
                      "En espera — las descargas se hacen de una en una"),
                    Action.CANCEL, L("Cancel", "Annuler", "Cancelar"), indeterminate = true)

            is ModelDownloads.State.Running -> when (state.phase) {
                ModelDownloader.Phase.DOWNLOAD -> {
                    val fraction =
                        if (state.total > 0) (state.done.toDouble() / state.total).toFloat()
                            .coerceIn(0f, 1f) else null
                    val text =
                        if (state.total > 0)
                            L("Downloading — ${AppText.decimal(state.done / 1048576.0, locale)} of " +
                                "${AppText.decimal(state.total / 1048576.0, locale)} MB",
                              "Téléchargement — ${AppText.decimal(state.done / 1048576.0, locale)} sur " +
                                "${AppText.decimal(state.total / 1048576.0, locale)} Mo",
                              "Descargando — ${AppText.decimal(state.done / 1048576.0, locale)} de " +
                                "${AppText.decimal(state.total / 1048576.0, locale)} MB")
                        else
                            L("Downloading — no progress reported yet" +
                                (if (state.done > 0) " (${AppText.decimal(state.done / 1048576.0, locale)} MB so far)" else ""),
                              "Téléchargement — aucun progrès signalé pour l'instant" +
                                (if (state.done > 0) " (${AppText.decimal(state.done / 1048576.0, locale)} Mo pour l'instant)" else ""),
                              "Descargando — todavía sin progreso informado" +
                                (if (state.done > 0) " (${AppText.decimal(state.done / 1048576.0, locale)} MB hasta ahora)" else ""))
                    Row(Stage.DOWNLOADING, text, Action.PAUSE,
                        L("Pause", "Pause", "Pausar"),
                        progress = fraction, indeterminate = fraction == null)
                }
                ModelDownloader.Phase.WAITING_NETWORK ->
                    Row(Stage.WAITING_NETWORK,
                        L("Waiting for network — ${AppText.decimal(state.done / 1048576.0, locale)} MB kept, resumes automatically",
                          "En attente du réseau — ${AppText.decimal(state.done / 1048576.0, locale)} Mo conservés, reprise automatique",
                          "Esperando red — ${AppText.decimal(state.done / 1048576.0, locale)} MB guardados, se reanuda automáticamente"),
                        Action.PAUSE, L("Pause", "Pause", "Pausar"), indeterminate = true, tone = Tone.WARN)

                ModelDownloader.Phase.VERIFY ->
                    Row(Stage.VERIFYING,
                        L("Verifying the download…", "Vérification du téléchargement…", "Verificando la descarga…"),
                        Action.NONE, L("Verifying…", "Vérification…", "Verificando…"), indeterminate = true)

                ModelDownloader.Phase.UNPACK ->
                    Row(Stage.UNPACKING,
                        L("Unpacking the files…", "Décompression des fichiers…", "Descomprimiendo los archivos…"),
                        Action.NONE, L("Unpacking…", "Décompression…", "Descomprimiendo…"), indeterminate = true)
            }

            is ModelDownloads.State.Paused -> {
                val fraction =
                    if (state.total > 0 && state.done > 0) (state.done.toDouble() / state.total)
                        .toFloat().coerceIn(0f, 1f) else null
                if (state.reason != null) {
                    val kept = if (state.done > 0)
                        L(" (${AppText.decimal(state.done / 1048576.0, locale)} MB kept)",
                          " (${AppText.decimal(state.done / 1048576.0, locale)} Mo conservés)",
                          " (${AppText.decimal(state.done / 1048576.0, locale)} MB guardados)") else ""
                    Row(Stage.CANNOT_START,
                        L("Cannot start — ${state.reason}$kept",
                          "Impossible de démarrer — ${state.reason}$kept",
                          "No se puede iniciar — ${state.reason}$kept"),
                        Action.RESUME, L("Resume", "Reprendre", "Reanudar"), progress = fraction, tone = Tone.DANGER)
                } else if (state.done <= 0) {
                    Row(Stage.PAUSED,
                        L("Paused — nothing downloaded yet", "En pause — rien de téléchargé pour l'instant",
                          "Pausado — nada descargado todavía"),
                        Action.RESUME, L("Resume", "Reprendre", "Reanudar"), tone = Tone.WARN)
                } else {
                    Row(Stage.PAUSED,
                        L("Paused — ${AppText.decimal(state.done / 1048576.0, locale)} MB kept, resumes where it stopped",
                          "En pause — ${AppText.decimal(state.done / 1048576.0, locale)} Mo conservés, reprise là où ça s'est arrêté",
                          "Pausado — ${AppText.decimal(state.done / 1048576.0, locale)} MB guardados, se reanuda donde se detuvo"),
                        Action.RESUME, L("Resume", "Reprendre", "Reanudar"), progress = fraction, tone = Tone.WARN)
                }
            }
        }
    }

    /** The licence chip's words, or null when the licence is permissive. Tapping it
     *  opens the existing acceptance dialog; the text says so. */
    fun licenceBadge(licence: ModelLicence?, accepted: Boolean, locale: String = AppLocale.FALLBACK): String? = when {
        licence == null -> null
        accepted -> AppText.pick(locale,
            "Licence: ${licence.name} — tap to review",
            "Licence : ${licence.name} — appuyez pour relire",
            "Licencia: ${licence.name} — toca para revisar")
        else -> AppText.pick(locale,
            "Licence needed: ${licence.name} — tap to review and accept",
            "Licence requise : ${licence.name} — appuyez pour relire et accepter",
            "Licencia necesaria: ${licence.name} — toca para revisar y aceptar")
    }

    /** A voice whose licence permits use but asks for attribution (#477: the fr-FR
     *  Piper voices) needs no acceptance, so it gets a card chip instead of a gate:
     *  the model card is where the licence claim can be read. Null when the row
     *  publishes no card. */
    fun cardBadge(cardUrl: String, locale: String = AppLocale.FALLBACK): String? =
        if (cardUrl.isBlank()) null else AppText.pick(locale,
            "Licence & model card — tap to read",
            "Licence et fiche du modèle — appuyez pour lire",
            "Licencia y ficha del modelo — toca para leer")

    /** The catalogue's decimal MB, rendered exactly as catalogued (no re-rounding). */
    fun sizeLabel(sizeMB: Double, locale: String = AppLocale.FALLBACK): String =
        AppText.megabytes(sizeMB, locale)
}
