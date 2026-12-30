package com.hermesvox

import java.text.Normalizer
import java.util.Locale

/**
 * SemanticEndpoint — the end of a turn as a judgement, not a silence constant (#229).
 *
 * Today a turn ends after a fixed pause (`vad_silence_ms`, 800 ms). That waits the full pause
 * after a finished sentence and still cuts a speaker who stops to think mid-sentence. This
 * judges from what the app already has — no new model (the issue's cheaper arm): how long the
 * caller has been silent, whether the words so far read as finished, and an eagerness preset.
 *
 *  - a partial that ends on a word that cannot end an English sentence ("…and", "…the",
 *    "…because", "…um") needs a long pause before the turn is committed;
 *  - so does one the recogniser is still revising: on the corpus the partial was usually still
 *    changing half a second into a word gap ("…nor" → "…northern"), so a turn counts as
 *    finished only once its text has held still for the preset's [Eagerness.stableMs];
 *  - one that reads as finished, and has stopped changing, commits after a short one;
 *  - every turn ends at the preset's ceiling, whatever the words say (the timeout).
 *
 * The verdicts follow the VoiceManager frame kinds (docs/NOTES-voicemanager.md §1): CONTINUE,
 * PROVISIONAL ("they probably stopped" — a latency hint, revisable) and FINAL (commit). Only
 * FINAL is acted on irreversibly.
 *
 * The thresholds are a first fit to the sttbench corpus, replayed on every build by
 * EndpointBenchTest; they are hypotheses until a field bench says otherwise (D20). Ships behind
 * its own opt-in switch (KEY), off by default, and the whole feature behind the Alpha gate's
 * continuous-listening set (#402).
 */
object SemanticEndpoint {

    const val KEY = "semantic_endpoint"
    const val DEFAULT_ON = false
    const val KEY_EAGERNESS = "endpoint_eagerness"

    /**
     * The presets are three points on the frontier the corpus measured (EndpointBenchTest;
     * 22 sttbench clips, 2026-10-22) — fewer false endpoints costs latency, and no setting of
     * this arm beats the fixed 800 ms pause on both at once by more than 100 ms:
     *
     *     800 ms fixed (today)   6 false   900 ms median after the last word
     *     PATIENT  stable 400    4 false  1000 ms
     *     BALANCED stable 300    6 false   800 ms
     *     EAGER    stable 200   11 false   500 ms
     *
     * [stableMs] is how long the partial must have held still; it is the feature that
     * carries the result (the dangling-word rule moves it little on read speech).
     */
    enum class Eagerness(val key: String, val finishedMs: Long, val stableMs: Long, val unfinishedMs: Long, val ceilingMs: Long) {
        PATIENT("patient", 400, 400, 1600, 2200),
        BALANCED("balanced", 400, 300, 1600, 2200),
        EAGER("eager", 400, 200, 1600, 2200);

        companion object {
            fun of(key: String?): Eagerness = values().firstOrNull { it.key == key } ?: BALANCED
        }
    }

    enum class Verdict { CONTINUE, PROVISIONAL, FINAL }

    /** Words a turn does not end on: conjunctions, articles, prepositions, fillers, a dangling
     *  subject. Seen in the English corpus as the word before a mid-sentence pause; the French
     *  entries are the same closed-class check for the French/Unicode bench
     *  ([FrenchEndpointBenchTest]), folded so accents do not defeat a match. */
    private val DANGLING = setOf(
        "and", "or", "but", "so", "because", "if", "then", "than", "that", "which", "who", "when",
        "while", "where", "the", "a", "an", "my", "your", "his", "her", "their", "our", "its",
        "of", "to", "with", "in", "on", "at", "for", "from", "by", "about", "into", "like",
        "um", "uh", "er", "erm", "i", "we", "you", "they", "he", "she", "it's", "is", "are",
        "was", "were", "be", "been", "do", "does", "did", "have", "has", "had", "will", "would",
        "can", "could", "should", "not", "very", "just", "also", "some",
        // French closed-class endings (bench: EndpointBenchTest + french_traces.json)
        "et", "ou", "mais", "donc", "or", "ni", "car", "que", "qui", "quoi", "dont", "le", "la",
        "les", "un", "une", "des", "du", "de", "au", "aux", "ce", "cet", "cette", "ces", "mon",
        "ma", "mes", "ton", "ta", "tes", "son", "sa", "ses", "notre", "nos", "votre", "vos",
        "leur", "leurs", "je", "tu", "il", "elle", "on", "nous", "vous", "ils", "elles", "me",
        "te", "se", "lui", "dans", "sur", "sous", "avec", "pour", "par", "sans", "chez", "vers",
        "entre", "depuis", "pendant", "avant", "apres", "comme", "quand", "si", "est", "sont",
        "suis", "es", "sommes", "etes", "etait", "etaient", "sera", "avoir", "ai", "as", "avons",
        "avez", "ont", "avais", "avait", "veux", "veut", "voudrais", "voudrait", "peux", "peut",
        "pouvons", "pouvez", "peuvent", "fais", "fait", "faisons", "faites", "font", "vais", "va",
        "allons", "allez", "vont", "euh", "ben", "bah",
    )

    /** French dangling words: conjunctions, articles, prepositions, fillers and pronouns
     *  that a finished spoken turn does not end on. Per-locale Kotlin (C7). */
    private val DANGLING_FR = setOf(
        "et", "ou", "mais", "donc", "parce", "car", "si", "alors", "que", "qui", "quand",
        "pendant", "où", "le", "la", "les", "un", "une", "des", "mon", "ma", "mes", "ton",
        "ta", "tes", "son", "sa", "ses", "notre", "nos", "votre", "vos", "leur", "leurs",
        "de", "du", "à", "au", "aux", "en", "dans", "sur", "avec", "pour", "par", "vers",
        "chez", "sans", "sous", "entre", "comme", "euh", "ben", "bah", "je", "tu", "il",
        "elle", "on", "nous", "vous", "ils", "elles", "est", "sont", "était", "c'est",
        "ce", "cet", "cette", "ces", "ça", "cela", "ne", "pas", "très", "juste", "aussi",
        "encore", "un peu", "du coup",
    )

    /** Spanish dangling words, same rule. */
    private val DANGLING_ES = setOf(
        "y", "o", "pero", "porque", "si", "entonces", "que", "quien", "cuando", "mientras",
        "donde", "el", "la", "los", "las", "un", "una", "unos", "unas", "mi", "mis", "tu",
        "tus", "su", "sus", "nuestro", "nuestra", "vuestro", "de", "del", "a", "al", "en",
        "con", "para", "por", "hacia", "sin", "sobre", "entre", "como", "eh", "este", "esta",
        "esto", "ese", "esa", "eso", "yo", "tú", "él", "ella", "nosotros", "vosotros",
        "ellos", "ellas", "es", "son", "era", "es que", "no", "muy", "solo", "también",
        "aún", "apenas", "un poco", "o sea",
    )

    private val WORD_SEP = Regex("[^\\p{L}']+")
    private val MARKS = Regex("\\p{M}+")

    /** Unicode-aware words of [partial]: letters keep their accents, both straight and
     *  typographic apostrophes stay inside a word ("c’est" and "c'est" are one word). */
    fun words(partial: String): List<String> =
        partial.trim().lowercase(Locale.ROOT)
            .replace('\u2019', '\'')
            .split(WORD_SEP).filter { it.isNotEmpty() }

    /** Lowercase without combining marks, so "à" and "a", "après" and "apres" compare alike
     *  against the dangling-word sets. */
    private fun fold(word: String): String =
        Normalizer.normalize(word, Normalizer.Form.NFD).replace(MARKS, "")

    private val DANGLING_FOLDED = DANGLING.mapTo(HashSet()) { fold(it) }
    private val DANGLING_FR_FOLDED = DANGLING_FR.mapTo(HashSet()) { fold(it) }
    private val DANGLING_ES_FOLDED = DANGLING_ES.mapTo(HashSet()) { fold(it) }

    private fun danglingFor(locale: String?): Set<String> = when (AppText.locale(locale)) {
        "fr" -> DANGLING_FR_FOLDED
        "es" -> DANGLING_ES_FOLDED
        else -> DANGLING_FOLDED
    }

    /** Does [partial] read as a finished turn? Nothing heard yet is not finished. */
    fun finished(partial: String, locale: String = AppLocale.FALLBACK): Boolean {
        val words = words(partial)
        if (words.isEmpty()) return false
        return fold(words.last()) !in danglingFor(locale)
    }

    /** The probability the caller has finished, from the pause, the words and how long the
     *  words have held still [stableMs] (0..1). The words are judged in [locale] so the
     *  production turn-end path uses the per-locale dangling-word list. */
    fun probability(silenceMs: Long, partial: String, stableMs: Long, e: Eagerness,
                    locale: String = AppLocale.FALLBACK): Float {
        val settled = finished(partial, locale) && stableMs >= minOf(silenceMs, e.stableMs)
        val need = if (settled) e.finishedMs else e.unfinishedMs
        return (silenceMs.toFloat() / need).coerceIn(0f, 1f)
    }

    /** The verdict after [silenceMs] of silence following speech, on the words so far, which
     *  have not changed for [stableMs]. */
    fun decide(silenceMs: Long, partial: String, stableMs: Long, e: Eagerness,
               locale: String = AppLocale.FALLBACK): Verdict {
        if (silenceMs >= e.ceilingMs) return Verdict.FINAL
        val p = probability(silenceMs, partial, stableMs, e, locale)
        return when {
            p >= 1f -> Verdict.FINAL
            p >= 0.5f -> Verdict.PROVISIONAL
            else -> Verdict.CONTINUE
        }
    }
}
