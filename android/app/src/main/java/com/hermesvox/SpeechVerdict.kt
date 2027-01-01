package com.hermesvox

import kotlin.math.max

/**
 * #202: one verdict precedence contract for a spoken reply.
 *
 * The same facts are emitted by the streaming worker, the track and the text side
 * (`tts-stop`, `tts-drain`, `tts-drop`, `tts-fail`, `tts-retire`, `reply-end`, chunk lines).
 * This is the single precedence table over them; `scripts/truncation-triage.py` mirrors it for
 * field logs. The verdict maps to the existing triage names so reports and scripts speak the
 * same vocabulary:
 *
 *   1. user-cut          a stop was asked for (barge/hush/stop/focus-loss/ER) -> user-cut
 *   2. worker-break      worker broke with no stop asked for                 -> retirement
 *   3. drain result      drain timeout/not-playing, or audio frozen short with every chunk
 *                        synthesized                                           -> retirement
 *   4. drop              a chunk was dropped (or retire full=false)          -> retirement
 *   5. synth-failure     explicit synth failure, or a per-utterance duration short against
 *                        the effective-speed formula                         -> synthesis
 *   6. natural completion reply ended naturally and played every chunk      -> heard-whole
 *   7. not-enough-log    a needed line is missing                           -> not-enough-log
 *
 * The first matching rule wins. Numeric measurements are evidence, never a hard acceptance gate
 * (D7/D69). Pure JVM.
 */
enum class SpeechVerdict(val triage: String) {
    USER_CUT("user-cut"),
    WORKER_BREAK("retirement"),
    DRAIN_CUT("retirement"),
    DROP("retirement"),
    SYNTH_FAILURE("synthesis"),
    NATURAL_COMPLETE("heard-whole"),
    FREEZE_SHORT("retirement"),
    NOT_ENOUGH_LOG("not-enough-log"),
}

data class SpeechVerdictFacts(
    val utteranceId: String = "",
    val stopReason: String? = null,
    val cancelledCause: String? = null,
    val workerBreak: Boolean = false,
    val workerBreakChunk: Int? = null,
    val drainResult: String? = null,
    val drops: Int = 0,
    val synthFailures: Int = 0,
    val naturalComplete: Boolean = false,
    val chunksSynthesized: Int = 0,
    val chunkLineCount: Int = 0,
    val retireSeen: Boolean = false,
    val chunksQueued: Int? = null,
    val chunksWrote: Int? = null,
    val retireFull: Boolean? = null,
    val freezeHeardChars: Int? = null,
    val freezeTotalChars: Int? = null,
    val freezeReason: String? = null,
    val textChars: Int? = null,
    val audioSeconds: Double? = null,
    val profile: String = "supertonic",
    val conservativeCharsPerSecond: Double? = null,
    val effectiveSpeed: Double = 1.0,
)

data class SpeechVerdictResult(
    val verdict: SpeechVerdict,
    val triage: String,
    val rule: String,
    val reason: String,
)

data class VerdictRule(
    val order: Int,
    val key: String,
    val triage: String,
)

object SpeechVerdicts {
    const val FRAGMENT_FLOOR_SECONDS = 1.1
    /** A clip shorter than 40% of the effective-speed expectation is synthesizer short. */
    const val SHORT_AUDIO_RATIO = 0.4
    const val MIN_FREEZE_RATIO = 0.95

    /** Mirror of #651's conservative chars/s table, used when no profile value is supplied. */
    fun conservativeCps(profile: String): Double? = when (profile.lowercase()) {
        "supertonic" -> 9.6
        "piper" -> 14.07
        "system" -> null
        else -> 9.6
    }

    val PRECEDENCE: List<VerdictRule> = listOf(
        VerdictRule(1, "user-cut", "user-cut"),
        VerdictRule(2, "worker-break", "retirement"),
        VerdictRule(3, "drain", "retirement"),
        VerdictRule(4, "drop", "retirement"),
        VerdictRule(5, "synth-failure", "synthesis"),
        VerdictRule(6, "natural-completion", "heard-whole"),
        VerdictRule(7, "not-enough-log", "not-enough-log"),
    )

    /** The effective-speed formula: max(fragment floor, chars / (charsPerSecond × speed)). */
    fun expectedAudioSeconds(chars: Int, cps: Double, effectiveSpeed: Double): Double {
        if (chars <= 0 || cps <= 0.0 || effectiveSpeed <= 0.0) return 0.0
        return max(FRAGMENT_FLOOR_SECONDS, chars / (cps * effectiveSpeed))
    }

    fun isUserCut(reason: String?): Boolean {
        val r = reason?.trim()?.lowercase().orEmpty()
        if (r.isEmpty()) return false
        return r in setOf("barge-in", "hush", "stop", "focus-loss") || r.startsWith("er-")
    }

    fun isDurationShort(f: SpeechVerdictFacts): Boolean {
        val chars = f.textChars ?: return false
        val audio = f.audioSeconds ?: return false
        val cps = f.conservativeCharsPerSecond ?: conservativeCps(f.profile) ?: return false
        val expected = expectedAudioSeconds(chars, cps, f.effectiveSpeed)
        return expected > 0.0 && audio < expected * SHORT_AUDIO_RATIO
    }

    fun reduce(f: SpeechVerdictFacts): SpeechVerdictResult {
        if (isUserCut(f.stopReason) || isUserCut(f.cancelledCause)) {
            val r = if (isUserCut(f.stopReason)) f.stopReason else f.cancelledCause
            return result(SpeechVerdict.USER_CUT, 1, "stop=$r")
        }
        if (f.workerBreak) {
            val at = f.workerBreakChunk?.let { "chunkIdx=$it" } ?: "chunkIdx=-"
            return result(SpeechVerdict.WORKER_BREAK, 2, "worker-break/$at")
        }
        val drainBad = f.drainResult?.lowercase() in setOf("timeout", "not-playing")
        val freezeSeen = f.freezeHeardChars != null && f.freezeTotalChars != null
        val freezeTotal = f.freezeTotalChars ?: 0
        val freezeShort = freezeSeen && freezeTotal > 0 &&
            f.freezeHeardChars!! < freezeTotal * MIN_FREEZE_RATIO
        // Direct SpeechVerdictFacts callers have no chunk lines, so a synthesized count is
        // the evidence a retire/drain-witness exists; log reduction fills chunkLineCount.
        val hasChunks = f.chunkLineCount > 0 || (f.chunkLineCount == 0 && f.chunksSynthesized > 0)
        val hasRetire = f.retireSeen || (f.chunkLineCount == 0 && f.chunksSynthesized > 0)
        val allSynthesized = freezeShort && hasRetire && f.chunkLineCount > 0 &&
            f.chunksSynthesized >= f.chunkLineCount
        if (drainBad || allSynthesized) {
            val why = if (drainBad) "drain=${f.drainResult}" else listOf(
                "freeze=${f.freezeHeardChars}/${f.freezeTotalChars}",
                "chunks=${f.chunksSynthesized}",
            ).joinToString(" ")
            return result(SpeechVerdict.DRAIN_CUT, 3, why)
        }
        if (f.drops > 0 || (f.retireFull == false && f.synthFailures == 0 && !isDurationShort(f))) {
            val why = if (f.drops > 0) "drops=${f.drops}" else "retire/full=false"
            return result(SpeechVerdict.DROP, 4, why)
        }
        if (f.synthFailures > 0 || isDurationShort(f)) {
            val why = if (f.synthFailures > 0) "synthFailures=${f.synthFailures}"
            else "short/audio=" + SpeechEnv.num((f.audioSeconds ?: 0.0).toFloat(), 2) +
                "s/chars=${f.textChars}"
            return result(SpeechVerdict.SYNTH_FAILURE, 5, why)
        }
        if (freezeSeen && freezeTotal > 0 && !freezeShort) {
            return result(SpeechVerdict.NATURAL_COMPLETE, 6,
                "freeze=${f.freezeHeardChars}/${f.freezeTotalChars}")
        }
        if (hasChunks && hasRetire && !freezeSeen) {
            return result(SpeechVerdict.NATURAL_COMPLETE, 6,
                "retired/chunks=${f.chunksSynthesized}")
        }
        if (f.naturalComplete && hasChunks && hasRetire) {
            val why = "chunks=${f.chunksSynthesized}" +
                (f.chunksQueued?.let { " queued=$it" } ?: "") +
                (f.retireFull?.let { " full=$it" } ?: "")
            return result(SpeechVerdict.NATURAL_COMPLETE, 6, why)
        }
        val missing = ArrayList<String>()
        if (!freezeSeen) missing += "reveal-freeze"
        if (!hasRetire) missing += "tts-retire"
        if (!hasChunks) missing += "chunks"
        return result(SpeechVerdict.NOT_ENOUGH_LOG, 7,
            "missing=" + if (missing.isEmpty()) "evidence" else missing.joinToString(","))
    }

    /**
     * Reduce log lines grouped by utterance (the enriched `utt=`/`gen=` identity when present,
     * otherwise the legacy rolling group the Python triage uses). The boundary rules mirror
     * `scripts/truncation-triage.py` exactly:
     *  - a chunk line closes the current group when a freeze/stop/end/retire was seen or the
     *    line carries a different `utt=`;
     *  - a `tts-retire` does not close immediately, so its reply's trailing `reply-end` still
     *    belongs to it, but the next chunk starts a new group;
     *  - an event line with a different `utt=` starts a new group;
     *  - a non-start event (e.g. a lone `tts-speak`) opens no group when none is active.
     */
    fun reduceLines(lines: List<String>): List<SpeechVerdictResult> {
        val groups = ArrayList<SpeechVerdictFacts>()
        var cur: MutableFacts? = null
        fun close() { cur?.let { groups += it.build() }; cur = null }
        fun bind(kv: Map<String, String>): MutableFacts {
            val utt = kv["utt"]
            val active = cur
            if (utt != null && utt.isNotBlank() && active != null &&
                active.utteranceId.isNotBlank() && active.utteranceId != utt) close()
            val f = cur ?: MutableFacts().also { cur = it }
            if (utt != null && utt.isNotBlank()) f.utteranceId = utt
            kv["profile"]?.let { f.profile = it }
            kv["rate"]?.toDoubleOrNull()?.let { f.effectiveSpeed = it }
            return f
        }
        for (line in lines) {
            val chunk = CHUNK.find(line)
            if (chunk != null) {
                val kv = parseKv(line)
                val utt = kv["utt"]
                val active = cur
                if (active != null && (
                        active.freezeHeard != null || active.stop != null || active.ended ||
                            active.retireSeen ||
                            (utt != null && utt.isNotBlank() && active.utteranceId.isNotBlank() &&
                                utt != active.utteranceId)
                        )
                ) close()
                val f = bind(kv)
                val smp = chunk.groupValues[1].toLong()
                val sr = chunk.groupValues[2].toLong()
                val ch = chunk.groupValues[3].toInt()
                if (sr > 0) {
                    f.chunks += 1
                    f.audioSeconds += smp.toDouble() / sr
                    f.textChars += ch
                }
                continue
            }
            if (!line.contains("event=")) continue
            val kv = parseKv(line)
            val ev = kv["event"] ?: continue
            if (cur == null && ev !in EVENT_STARTS) continue
            val f = bind(kv)
            if (ev == "speech-env") continue
            when (ev) {
                "tts-stop" -> if (line.contains("worker-break")) {
                    f.workerBreak = true
                    kv["chunkIdx"]?.toIntOrNull()?.let { f.workerBreakChunk = it }
                } else if (kv["reason"] != null) {
                    f.stop = kv["reason"]
                }
                "tts-drop" -> f.drops += 1
                "tts-fail" -> {
                    val code = kv["code"] ?: kv["reason"]
                    if (code != "track-unavailable") f.synthFailures += 1
                }
                "tts-drain" -> f.drainResults += (kv["result"] ?: "unknown")
                "reveal-freeze" -> {
                    f.freezeHeard = kv["chars"]?.toIntOrNull() ?: 0
                    f.freezeTotal = kv["of"]?.toIntOrNull() ?: 0
                    f.freezeReason = kv["reason"]
                }
                "tts-retire" -> {
                    f.retireSeen = true
                    f.retireChunks = kv["chunks"]?.toIntOrNull() ?: 0
                    f.chunksQueued = kv["queued"]?.toIntOrNull()
                    f.chunksWrote = kv["wrote"]?.toIntOrNull()
                    kv["full"]?.toBooleanStrictOrNull()?.let { f.retireFull = it }
                }
                "reply-end" -> {
                    f.ended = true
                    if (kv["reason"] == "done") f.naturalComplete = true
                    else if (kv["reason"] == "cancelled") {
                        f.cancelledCause = kv["cause"] ?: "cancelled"
                        if (f.stop == null) f.stop = kv["cause"] ?: "cancelled"
                    }
                }
            }
        }
        close()
        return groups.map { reduce(it) }
    }

    private fun result(v: SpeechVerdict, order: Int, why: String) =
        SpeechVerdictResult(v, v.triage, PRECEDENCE.first { it.order == order }.key, why)

    private val CHUNK = Regex("""\bchunk\x20(\d+)\x20smp\x20@(\d+)Hz\x20\((\d+)\x20ch\)""")
    private val KV = Regex("""(\w+)=([^\s]+)""")
    private val EVENT_STARTS = setOf(
        "speech-env", "tts-stop", "reveal-freeze", "tts-retire", "reply-end",
        "tts-drain", "tts-drop", "tts-fail",
    )

    private fun parseKv(line: String): Map<String, String> =
        KV.findAll(line).associate { it.groupValues[1] to it.groupValues[2] }

    private class MutableFacts {
        var utteranceId = ""
        var stop: String? = null
        var cancelledCause: String? = null
        var workerBreak = false
        var workerBreakChunk: Int? = null
        val drainResults = ArrayList<String>()
        var drops = 0
        var synthFailures = 0
        var naturalComplete = false
        var retireChunks: Int? = null
        var retireSeen = false
        var chunksQueued: Int? = null
        var chunksWrote: Int? = null
        var retireFull: Boolean? = null
        var freezeHeard: Int? = null
        var freezeTotal: Int? = null
        var freezeReason: String? = null
        var chunks = 0
        var textChars = 0
        var audioSeconds = 0.0
        var profile = "supertonic"
        var effectiveSpeed = 1.0
        var ended = false

        fun build(): SpeechVerdictFacts {
            val drain = drainResults.lastOrNull { it in setOf("timeout", "not-playing") }
                ?: drainResults.lastOrNull()
            return SpeechVerdictFacts(
                utteranceId = utteranceId,
                stopReason = stop,
                cancelledCause = cancelledCause,
                workerBreak = workerBreak,
                workerBreakChunk = workerBreakChunk,
                drainResult = drain,
                drops = drops,
                synthFailures = synthFailures,
                naturalComplete = naturalComplete,
                chunksSynthesized = retireChunks ?: chunks,
                chunkLineCount = chunks,
                retireSeen = retireSeen,
                chunksQueued = chunksQueued,
                chunksWrote = chunksWrote,
                retireFull = retireFull,
                freezeHeardChars = freezeHeard,
                freezeTotalChars = freezeTotal,
                freezeReason = freezeReason,
                textChars = textChars.takeIf { it > 0 },
                audioSeconds = audioSeconds.takeIf { it > 0.0 },
                profile = profile,
                conservativeCharsPerSecond = conservativeCps(profile),
                effectiveSpeed = effectiveSpeed,
            )
        }
    }
}
