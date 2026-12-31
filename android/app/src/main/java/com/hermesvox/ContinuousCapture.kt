package com.hermesvox

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * ContinuousCapture — the mic and the streaming recogniser stay live for the whole call (#228).
 *
 * The loop's shape before this was per turn: the VAD gathered one utterance, the recogniser was
 * handed that utterance's *new* audio on a 900 ms cadence, and the turn's text came from ending
 * the stream. The AudioRecord itself has not closed between turns since #12 (the barge drain
 * keeps reading it), but the recogniser had nothing to say between partials: its hypothesis was
 * read at most four times a second, and no hypothesis existed before the VAD opened a segment.
 *
 * Continuous capture changes two things, both behind [KEY]. D29/#402: the switch defaults ON,
 * and the whole feature sits inside the Presence alpha gate ([AlphaGate.FeatureSet.PRESENCE]),
 * so a call without Presence behaves exactly as it did. A tester can still run continuous capture
 * with the existing 800 ms endpointing by turning semantic endpointing off:
 *
 *  1. **The cadence.** The live stream is fed and its partial read every [PARTIAL_MS], and that
 *     starts at the segment's first sample rather than 900 ms in. This is the signal #229's
 *     semantic endpointer needs (it judges from a partial that is never more than one tick old)
 *     and the reason #235's "each audio-second is decoded once" is now measurable per turn in
 *     `event=stt-rtf`.
 *  2. **The recorder.** It is opened once per call and left recording across turns, so the first
 *     word after a reply is never lost to a stop/start seam, and the mic is not re-negotiated
 *     (with its AEC/NS session) on every turn.
 *
 * It is deliberately **not** one recogniser stream for the whole call. sherpa's online stream
 * grows with the audio it has seen, and its own endpointing stays off; one stream per utterance
 * (a cheap [StreamingTranscriber.reset]) is what keeps the decoding state bounded and a turn's
 * text its own. "Continuous" is about the mic and the cadence, not about one endless hypothesis.
 *
 * Cost is the reason this sits behind Alpha: a recogniser reading continuously is a different power
 * profile from one reading between turns, and #228's own precondition is a measured budget. The
 * ten-minute co-residency run (#179) records CPU, RSS and thermal with it on, and the battery
 * figure stays pending because USB power cannot show it (docs/BASELINE.md).
 */
object ContinuousCapture {

    /** The switch: `continuous_capture`. On by default (D29), but read only behind the Alpha
     *  gate — #228 ships it beside, not instead of, the existing endpointing. */
    const val KEY = "continuous_capture"
    const val DEFAULT_ON = true

    /** How often the live stream is fed and its partial read. #229 needs fresh partials about
     *  every 100 ms; the bench that chose its thresholds also replays at 100 ms frames. */
    const val PARTIAL_MS = 100L

    /** The cadence continuous capture replaces: one partial per 900 ms of an open utterance. */
    const val LEGACY_PARTIAL_MS = 900L

    /** Continuous capture can only run on a recogniser that keeps a live stream (#207's
     *  streaming arm, [LiveStt]); on the whole-clip legs there is nothing to keep open, and the
     *  switch must not pretend otherwise. */
    fun active(switchOn: Boolean, hasLiveStream: Boolean): Boolean = switchOn && hasLiveStream

    /** #229's switch only means something once capture produces fresh partials: its thresholds
     *  are fitted to 100 ms frames, and on the legacy 900 ms cadence a "stable" partial is a
     *  quarter-second-old fact. Semantic endpointing without continuous capture therefore does
     *  not engage, and says so once per call. */
    fun semanticReady(semanticSwitchOn: Boolean, continuous: Boolean): Boolean =
        semanticSwitchOn && continuous

    /** Which cadence the capture loop should run, in ms. */
    fun cadenceMs(continuous: Boolean): Long = if (continuous) PARTIAL_MS else LEGACY_PARTIAL_MS
}

/**
 * #228: the logical recorder session for one call. The capture loop opens ONE [AudioRecord]
 * and, with continuous capture on, starts it once and leaves it running across turns — the
 * whole point of the switch is that the first word after a reply never meets a stop/start
 * seam. The only in-call stop is the deliberate C3 focus-loss pause, after which the same
 * recorder object is re-acquired; the pure transitions below make that behaviour testable
 * without a microphone.
 */
class MicSession(val sessionId: Int) {
    var starts: Int = 0
        private set
    var stops: Int = 0
        private set
    var lastStartReason: String = "-"
        private set
    var lastStopReason: String = "-"
        private set

    /** What the loop should do now: null = leave the running recorder alone. "open" is the
     *  call's first start; "turn" is the legacy per-turn start; "reacquire" is a continuous
     *  call starting again after focus loss stopped it deliberately. */
    fun startReason(continuous: Boolean, recording: Boolean): String? = when {
        starts == 0 -> "open"
        continuous && recording -> null
        continuous -> "reacquire"
        else -> "turn"
    }

    fun onStart(reason: String) {
        starts++
        lastStartReason = reason
    }

    fun onStop(reason: String) {
        stops++
        lastStopReason = reason
    }

    fun summary(): String = listOf(
        "session=$sessionId", "starts=$starts", "stops=$stops",
        "lastStart=$lastStartReason", "lastStop=$lastStopReason",
    ).joinToString(" ")
}

/**
 * #229 A′ — the provisional endpoint snapshot, internal to the capture loop by [segId].
 *
 * The choice between the two shapes the brief names is **internal segId -> snapshot**, not a
 * visible provisional caller block: the caller's transcript stays the ordinary whole-utterance
 * text, there is no provisional block to clamp at 4,000 characters, and a provisional decode
 * can never reach the mind. The mind sees only the commit on FINAL (or the ceiling).
 *
 * A PROVISIONAL verdict captures a [Snapshot] — segment id, audio-end sample, hypothesis text,
 * silence and stability clocks — and the capture loop starts a tail decode on a copy of the
 * audio up to [Snapshot.audioEndSample]. Resumed speech calls [onResumedSpeech], which drops
 * both the snapshot and any late decode result for it (a stale result is refused by segment
 * id and audio-end sample). Only [commit] delivers a turn, at most once per segment id; the
 * snapshot is consumed by [resolveFinal] when the segment closes on FINAL or the ceiling.
 */
class ProvisionalEndpoint {

    data class Snapshot(
        val segId: Long,
        val audioEndSample: Int,
        val text: String,
        val silenceMs: Long,
        val stableMs: Long,
    )

    data class Commit(val segId: Long, val text: String)

    private val snapshots = LinkedHashMap<Long, Snapshot>()
    private val decoded = HashMap<Long, String>()
    private val decodeMs = HashMap<Long, Long>()
    private val finished = HashSet<Long>()
    private val latches = HashMap<Long, CountDownLatch>()
    private val committed = HashSet<Long>()
    private var copyDecoding = false

    @Synchronized fun snapshot(segId: Long): Snapshot? = snapshots[segId]

    @Synchronized fun decoded(segId: Long): String? = decoded[segId]

    @Synchronized fun decodeMs(segId: Long): Long = decodeMs[segId] ?: -1L

    /** A PROVISIONAL verdict for [segId]. Returns the snapshot only the first time for a live
     *  segment, which is the caller's cue to start the copy's decode; null means already
     *  captured (or the segment is already committed). */
    @Synchronized fun onProvisional(
        segId: Long,
        audioEndSample: Int,
        text: String,
        silenceMs: Long,
        stableMs: Long,
    ): Snapshot? {
        if (segId in committed || snapshots.containsKey(segId)) return null
        val s = Snapshot(segId, audioEndSample, text, silenceMs, stableMs)
        snapshots[segId] = s
        latches[segId] = CountDownLatch(1)
        return s
    }

    /** The copy's decode finished. A result for a discarded snapshot, or one from a different
     *  audio-end sample, is refused; the snapshot stays live for the caller to discard/consume. */
    @Synchronized fun onDecoded(segId: Long, audioEndSample: Int, text: String?, tookMs: Long = 0L): Boolean {
        val s = snapshots[segId] ?: return false
        if (s.audioEndSample != audioEndSample) return false
        if (text != null) decoded[segId] = text
        decodeMs[segId] = tookMs
        finished.add(segId)
        latches.remove(segId)?.countDown()
        return true
    }

    /** Capture-loop wiring for one read: ANY VAD-speech frame invalidates the snapshot,
     *  including one inside a backchannel mute window. Snapshot validity is about audio
     *  content, never about the silence clock. */
    @Synchronized fun onSpeechFrame(spoke: Boolean, segId: Long): Boolean {
        if (!spoke) return false
        return onResumedSpeech(segId)
    }

    /** Resumed speech invalidates the snapshot and any tail decode already started for it. */
    @Synchronized fun onResumedSpeech(segId: Long): Boolean {
        val had = snapshots.remove(segId) != null
        if (had) {
            decoded.remove(segId)
            decodeMs.remove(segId)
            finished.remove(segId)
            latches.remove(segId)?.countDown()
        }
        return had
    }

    /** Drop everything held for [segId] (closed without a commit, or the call ended). */
    @Synchronized fun discard(segId: Long) {
        snapshots.remove(segId)
        decoded.remove(segId)
        decodeMs.remove(segId)
        finished.remove(segId)
        latches.remove(segId)?.countDown()
    }

    /**
     * Close the segment on FINAL/ceiling/max-hard break: consume the snapshot only when no
     * speech arrived after its [Snapshot.audioEndSample] ([lastSpeechEnd] is the segment end
     * sample of the last VAD speech frame). A stale snapshot is discarded and the caller falls
     * back to the whole-segment decode, so resumed words can never be dropped.
     */
    fun resolveFinalFor(segId: Long, lastSpeechEnd: Int, timeoutMs: Long): String? {
        val stale = synchronized(this) {
            val s = snapshots[segId]
            s != null && lastSpeechEnd > s.audioEndSample
        }
        if (stale) {
            discard(segId)
            return null
        }
        return resolveFinal(segId, timeoutMs)
    }

    /** Start the one in-flight snapshot copy decode, if none is running. Rejecting a second
     *  decode prevents repeated PROVISIONAL ticks after resumed speech from queueing full-copy
     *  decodes that starve the live partials. */
    @Synchronized fun beginCopyDecode(segId: Long): Boolean {
        if (copyDecoding || !snapshots.containsKey(segId)) return false
        copyDecoding = true
        return true
    }

    /** The copy worker finished (decoded or failed); the next snapshot may decode. */
    @Synchronized fun endCopyDecode() { copyDecoding = false }

    /**
     * Close the segment on FINAL/ceiling: wait up to [timeoutMs] for an in-flight snapshot
     * decode and consume the snapshot. Returns the decoded text when a valid copy finished, or
     * null when no snapshot exists / it was discarded / it failed or timed out (the caller then
     * decodes the full segment through the ordinary path).
     */
    fun resolveFinal(segId: Long, timeoutMs: Long): String? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (true) {
            var latch: CountDownLatch? = null
            synchronized(this) {
                if (!snapshots.containsKey(segId)) return null
                if (segId in finished) {
                    val t = decoded.remove(segId)
                    snapshots.remove(segId)
                    finished.remove(segId)
                    latches.remove(segId)
                    return t
                }
                latch = latches[segId]
            }
            val waitOn = latch ?: return consumeQuietly(segId)
            val left = deadline - System.nanoTime()
            if (left <= 0L) break
            try {
                if (!waitOn.await(left, TimeUnit.NANOSECONDS)) break
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        return consumeQuietly(segId)
    }

    private fun consumeQuietly(segId: Long): String? = synchronized(this) {
        val had = snapshots.remove(segId)
        val t = if (had != null && segId in finished) decoded.remove(segId) else null
        decoded.remove(segId)
        finished.remove(segId)
        latches.remove(segId)?.countDown()
        t
    }

    companion object {
        /** Bound on the provisional copy decode: segments longer than this are not copied at
         *  all (they use the ordinary live finish path). Until device RTF evidence exists this
         *  keeps the extra work, and any lock contention it causes, bounded. */
        const val MAX_COPY_MS = 4_000L

        fun withinCopyBudget(audioEndSample: Int, sampleRate: Int): Boolean =
            sampleRate > 0 && audioEndSample.toLong() * 1000L <= sampleRate.toLong() * MAX_COPY_MS
    }

    /** The one delivery path to the mind: a second commit for the same segment returns null. */
    @Synchronized fun commit(segId: Long, text: String): Commit? {
        if (!committed.add(segId)) return null
        snapshots.remove(segId)
        decoded.remove(segId)
        decodeMs.remove(segId)
        finished.remove(segId)
        latches.remove(segId)?.countDown()
        return Commit(segId, text)
    }
}

/**
 * When the next partial is due, on a fixed cadence that does not drift with how long a decode
 * took. [intervalMs] comes from the switches ([ContinuousCapture.cadenceMs]); [startMs] is the
 * segment's own clock, so the first tick is one interval after the utterance opened rather than
 * "as soon as anyone asks".
 */
class PartialCadence(
    private val intervalMs: Long = ContinuousCapture.PARTIAL_MS,
    startMs: Long = 0L,
) {
    private var lastAt = startMs

    /** True at most once per [intervalMs], measured from the previous *granted* tick. */
    fun due(nowMs: Long): Boolean {
        if (nowMs - lastAt < intervalMs) return false
        lastAt = nowMs
        return true
    }

    fun reset(nowMs: Long) { lastAt = nowMs }
}

/**
 * #229's wiring: [SemanticEndpoint] judged against the partials continuous capture produces.
 *
 * The endpointer is pure and already benched ([SemanticEndpoint], EndpointBenchTest); what it
 * cannot know by itself is *when the last partial changed*, which is the feature that carries
 * the decision ("stableMs" — the corpus showed the hypothesis still revising half a second into
 * a word gap). This keeps that clock: one partial per tick, the time it last changed, and the
 * silence the caller has accumulated, and asks the endpointer for a verdict.
 *
 * Only [SemanticEndpoint.Verdict.FINAL] commits (or the ceiling, which is also FINAL);
 * PROVISIONAL captures a [ProvisionalEndpoint] snapshot and starts a tail decode on a copy,
 * never a turn. Called from the capture thread and from the partial worker, hence synchronized.
 */
class EndpointWatch(
    val eagerness: SemanticEndpoint.Eagerness = SemanticEndpoint.Eagerness.BALANCED,
    val locale: String = AppLocale.FALLBACK,
) {

    private var partial = ""
    private var changedAt = 0L
    private var heard = false

    /** The caller is speaking (the VAD said so at least once in this segment). */
    @Synchronized fun onSpeech(nowMs: Long) {
        if (!heard) { heard = true; changedAt = nowMs; partial = "" }
    }

    /** A fresh hypothesis from the live stream. */
    @Synchronized fun onPartial(text: String, nowMs: Long) {
        if (text != partial) { partial = text; changedAt = nowMs }
    }

    /** How long the hypothesis has held still; 0 before the first partial. */
    @Synchronized fun stableMs(nowMs: Long): Long =
        if (!heard || changedAt <= 0L) 0L else (nowMs - changedAt).coerceAtLeast(0L)

    @Synchronized fun verdict(silenceMs: Long, nowMs: Long): SemanticEndpoint.Verdict =
        SemanticEndpoint.decide(silenceMs, partial, stableMs(nowMs), eagerness, locale)

    @Synchronized fun text(): String = partial

    @Synchronized fun reset() { partial = ""; changedAt = 0L; heard = false }
}
