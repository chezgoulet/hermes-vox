package com.hermesvox

import java.util.Locale

/**
 * User-facing words for a model transfer (#120). A bare percentage says how far
 * along a download is but not WHAT the phone is doing — fetching bytes, checking
 * them, or unpacking a 2.6 GB archive. Both the model card and the background
 * notification read these, so the two surfaces can never disagree.
 *
 * Pure JVM so the copy is testable off-device.
 */
object ModelProgress {

    /** One decimal of a byte count, in MB. */
    fun mb(bytes: Long, locale: String = AppLocale.FALLBACK): String =
        AppText.decimal(bytes / 1048576.0, locale)

    /** Downloading: the size still moving across the network. */
    fun fetching(done: Long, total: Long, locale: String = AppLocale.FALLBACK): String =
        if (total > 0) AppText.pick(locale,
            "Fetching ${mb(done)} of ${mb(total)} MB",
            "Téléchargement de ${mb(done, locale)} sur ${mb(total, locale)} Mo",
            "Descargando ${mb(done, locale)} de ${mb(total, locale)} MB")
        else AppText.pick(locale,
            "Fetching — ${mb(done)} MB so far",
            "Téléchargement — ${mb(done, locale)} Mo pour l'instant",
            "Descargando — ${mb(done, locale)} MB hasta ahora")

    /** Offline: the partial is kept and the transfer resumes by itself. */
    fun waiting(done: Long, locale: String = AppLocale.FALLBACK): String = AppText.pick(locale,
        "Waiting for network — ${mb(done)} MB kept, resumes automatically",
        "En attente du réseau — ${mb(done, locale)} Mo conservés, reprise automatique",
        "Esperando red — ${mb(done, locale)} MB guardados, se reanuda automáticamente")

    /** All bytes are here; the sha256 check is running. */
    fun verifying(locale: String = AppLocale.FALLBACK): String = AppText.pick(locale,
        "Verifying the download…", "Vérification du téléchargement…", "Verificando la descarga…")

    /** The verified archive is being unpacked into the model directory. */
    fun unpacking(locale: String = AppLocale.FALLBACK): String = AppText.pick(locale,
        "Unpacking the files…", "Décompression des fichiers…", "Descomprimiendo los archivos…")

    /** Stopped by a cancel or a transfer error. [reason] is the honest failure text. */
    fun paused(done: Long, reason: String?, locale: String = AppLocale.FALLBACK): String =
        if (reason.isNullOrBlank()) AppText.pick(locale,
            "Paused — ${mb(done)} MB kept, resumes where it stopped",
            "En pause — ${mb(done, locale)} Mo conservés, reprise là où ça s'est arrêté",
            "Pausado — ${mb(done, locale)} MB guardados, se reanuda donde se detuvo")
        else AppText.pick(locale,
            "Stopped — $reason (${mb(done)} MB kept)",
            "Arrêté — $reason (${mb(done, locale)} Mo conservés)",
            "Detenido — $reason (${mb(done, locale)} MB guardados)")
}
