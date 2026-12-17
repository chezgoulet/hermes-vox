package com.hermesvox

/** #40 per-stage latency capture. Not user-facing; logs a per-turn summary on
 *  every gate release plus P50/P95 every 8th turn so the realtime loop is
 *  quantifiable + regression-testable. Bounded ring per metric; the rings are a
 *  true rolling 8-turn window (cleared after every 8th emit). C4: firstText is
 *  the first TEXT delta of a turn; firstAudio is pushed ONLY when the first real
 *  audible audio write of a turn completes (so the field now means what it says —
 *  the two are NOT comparable across 0.4.0 versions). */
object LatencyStats {
    private val lock = Object()
    private val firstByte = ArrayList<Long>()
    private val firstText = ArrayList<Long>()
    private val firstAudio = ArrayList<Long>()
    private val fullReply = ArrayList<Long>()
    private val stt = ArrayList<Long>()
    // Phase-1 (#209 gap 1): the same turn, measured from the END OF SPEECH. The five rings
    // above keep their old origins (turn launch / segment open) for continuity with every
    // baseline already recorded; these four are the conversational ones — what D18's
    // 700 ms / 1.4 s target is actually about, because the caller starts waiting when
    // they stop talking, not when the client opens a buffer.
    private val speechToText = ArrayList<Long>()
    private val speechToAudio = ArrayList<Long>()
    private val speechToRender = ArrayList<Long>()
    private val sttDecode = ArrayList<Long>()
    // Naturalness pass (2026-11-05): speech end → the FIRST thing the caller could hear this
    // turn, whoever made it — the thinking cue, the being's beat, a wait line, the reply, or a
    // repair. It is the number the ~700 ms target is about: silence after the caller stops is
    // what reads as "not heard", and the reply is only one of the sounds that can end it.
    private val speechToFirstSound = ArrayList<Long>()
    // The session copy of speech-to-audio. The ring above is the rolling 8-turn window the
    // per-turn log uses; it is cleared on every eighth emit, which makes it the wrong source
    // for a diagnostic summary copied at the end of a call. This ring is cleared only where
    // the session is (resetSessionTurns), so the block's e2 is the call's own p50.
    private val sessionSpeechToAudio = ArrayList<Long>()
    private const val MAX = 128L
    private const val SESSION_MAX = 512
    private var turns = 0L
    // Monotonic session boundary: advances on resetSessionTurns()/reset(). VoiceController
    // uses it to tell a route-rebuild stop/re-open of the same call (same epoch) from the
    // next call (new epoch) when deciding whether a stop is a completed call for the sampler.
    private var sessionEpoch = 0L
    // C3 session hygiene (measurement only — NO truncation/summarization behavior):
    // turns counted since the last resetConversation / new call, surfaced on every
    // event=turn so gateway context creep is visible in field logs. MainActivity
    // calls resetSessionTurns() beside every session.resetConversation() (the sites
    // where a conversation is born); summaryLines increments it per completed turn.
    private var sessionTurns = 0L
    // Per-turn last values: set by each push*, cleared after each summary emit.
    // Default -1L renders as "-" (no metric this turn).
    private var turnStt = -1L
    private var turnFirstByte = -1L
    private var turnFirstText = -1L
    private var turnFirstAudio = -1L
    private var turnFullReply = -1L
    // Phase 1: speech-end anchored + the recogniser's own time for this turn's segment.
    private var turnSpeechToText = -1L
    private var turnSpeechToAudio = -1L
    private var turnSpeechToRender = -1L
    private var turnSttDecode = -1L
    private var turnSpeechToFirstSound = -1L
    private var turnFirstSoundBy = ""
    // G0.1/G0.2: the turn's route (lowercase runs/responses), the reply's speech segments
    // (start uptime + duration ms, in playback order), the p95 of the gaps between them,
    // and the last spoken segment's offset from the same speech-end anchor the
    // conversational fields use. Cleared after every summary emit.
    private var turnRoute = ""
    private val turnSegments = ArrayList<Pair<Long, Long>>()
    private val turnGaps = ArrayList<Long>()
    private var turnLastSound = -1L
    // The last settled turn's outcome in this session, for the success sampler's stamp.
    private var lastOutcome = ""

    fun pushFirstByte(ms: Long) { synchronized(lock) { firstByte.add(ms); trim(firstByte); turnFirstByte = ms } }
    fun pushFirstText(ms: Long) { synchronized(lock) { firstText.add(ms); trim(firstText); turnFirstText = ms } }
    fun pushFirstAudio(ms: Long) { synchronized(lock) { firstAudio.add(ms); trim(firstAudio); turnFirstAudio = ms } }
    fun pushFullReply(ms: Long) { synchronized(lock) { fullReply.add(ms); trim(fullReply); turnFullReply = ms } }
    fun pushStt(ms: Long) { synchronized(lock) { stt.add(ms); trim(stt); turnStt = ms } }

    /** speech_end → the first text delta of the reply, in ms. */
    fun pushSpeechToText(ms: Long) { synchronized(lock) { speechToText.add(ms); trim(speechToText); turnSpeechToText = ms } }

    /** speech_end → the first AUDIBLE audio write (the same seam as [pushFirstAudio]). */
    fun pushSpeechToAudio(ms: Long) = synchronized(lock) {
        speechToAudio.add(ms); trim(speechToAudio); turnSpeechToAudio = ms
        sessionSpeechToAudio.add(ms); trimSession(sessionSpeechToAudio)
    }

    /** speech_end → the reply's last audio chunk finished playing ("render done"). */
    fun pushSpeechToRender(ms: Long) { synchronized(lock) { speechToRender.add(ms); trim(speechToRender); turnSpeechToRender = ms } }

    /** The recogniser's own work for this turn's segment: the live feeds plus the tail
     *  decode, or the whole-clip decode when the live stream could not finish. It is NOT
     *  wall clock between utterances — that is the `stt=` field's old, misleading meaning. */
    fun pushSttDecode(ms: Long) { synchronized(lock) { sttDecode.add(ms); trim(sttDecode); turnSttDecode = ms } }

    /** speech_end → the first audible sound of the turn; [by] names its source
     *  (`cue`, `glue:<source>`, `reply`, `reply-oneshot`). One per turn — the caller enforces it. */
    fun pushSpeechToFirstSound(ms: Long, by: String) = synchronized(lock) {
        speechToFirstSound.add(ms); trim(speechToFirstSound)
        turnSpeechToFirstSound = ms; turnFirstSoundBy = by
    }

    /** The active route of this turn, lowercase (`runs` / `responses`), for `event=turn`. */
    fun setTurnRoute(route: String) { synchronized(lock) { turnRoute = route.lowercase() } }

    /**
     * One speech segment the turn played (SherpaTts segments only: `onAudioSegment` is
     * wired only on SherpaTts, so a turn spoken by the fallback/system voice reports
     * `segs=0` even though speech played). [atMs] is the uptime when the segment becomes
     * audible — derived from the playback head and the already-buffered samples, so a
     * chunk registered up to a ~4 s buffer ahead on the persistent stream track is placed
     * at its audible start, not its synthesis-registration time. [durationMs] is its audio
     * length, and [speechEndAt] the caller's speech-end anchor (0 = none, e.g. a typed
     * turn). The gap between two consecutive segments is the silence from the end of the
     * previous segment's audio (`at + duration`) to the next segment's audible start,
     * floored at 0.
     */
    fun pushSpeechSegment(atMs: Long, durationMs: Long, speechEndAt: Long) = synchronized(lock) {
        val last = turnSegments.lastOrNull()
        if (last != null) {
            val prevEnd = last.first + last.second
            turnGaps.add((atMs - prevEnd).coerceAtLeast(0L))
        }
        turnSegments.add(Pair(atMs, durationMs))
        if (speechEndAt > 0L && atMs > speechEndAt) turnLastSound = atMs - speechEndAt
    }

    /**
     * The audible start of a segment registered at [nowMs]: [registeredSamples] are already
     * on the playback track before this segment and [playedSamples] have been rendered, so
     * the buffered lead is heard later by `(registered - played) / sampleRate`. A negative
     * lead (head ahead of registration) clamps to 0; an unknown rate returns [nowMs].
     */
    fun audibleSegmentStart(nowMs: Long, registeredSamples: Int, playedSamples: Int, sampleRate: Int): Long {
        if (sampleRate <= 0) return nowMs
        val lead = (registeredSamples - playedSamples).coerceAtLeast(0)
        return nowMs + lead.toLong() * 1000L / sampleRate
    }

    private fun trim(l: ArrayList<Long>) { while (l.size > MAX) l.removeAt(0) }
    private fun trimSession(l: ArrayList<Long>) { while (l.size > SESSION_MAX) l.removeAt(0) }

    /** Zero the per-session turn count. Called by the host beside every
     *  session.resetConversation() (a new call / new conversation).
     *
     *  This is also where the mind-work counters (ErTelemetry) start a new session: the
     *  diagnostic summary reports the call, not the process, so its `turns`,
     *  `answered_by_voice` and `escalated` numbers share this boundary. */
    fun resetSessionTurns() {
        synchronized(lock) { sessionTurns = 0L; sessionSpeechToAudio.clear(); lastOutcome = ""; sessionEpoch++ }
        ErTelemetry.beginSession()
    }

    /** The current session boundary (advances on [resetSessionTurns] / [reset]). */
    internal fun sessionEpoch(): Long = synchronized(lock) { sessionEpoch }

    /** #284: turns since the last reset — when a conversation is long enough to offer /compress. */
    fun sessionTurns(): Long = synchronized(lock) { sessionTurns }

    /** The last settled turn's outcome in this session ("" before any turn). */
    fun sessionOutcome(): String = synchronized(lock) { lastOutcome }

    /** The session's speech-end → first audible reply-word p50, or null before the first
     *  measured turn. This is E2 in the Presence report block; it never substitutes a zero
     *  for "not measured". */
    fun sessionSpeechToAudioP50(): Long? = synchronized(lock) {
        if (sessionSpeechToAudio.isEmpty()) null else pct(sessionSpeechToAudio, 0.50)
    }

    fun log(label: String, outcome: String, gen: Long) {
        summaryLines(label, outcome, gen).forEach { VoxLog.d(it) }
    }

    internal fun summaryLines(label: String, outcome: String, gen: Long): List<String> = synchronized(lock) {
        turns++
        sessionTurns++   // C3: cumulative turns since the last resetConversation/new call
        val out = ArrayList<String>()
        // G0.1/G0.2 fields, appended in this pinned order:
        //   route    — the turn's route, lowercase (runs / responses; "-" when unset)
        //   segs     — the number of speech segments the turn played (SherpaTts segments
        //               only; a fallback/system-TTS turn reports segs=0 despite playing speech)
        //   lastSound — ms from the caller's speech-end anchor to the last spoken segment's
        //               first audible write (same anchor as speechEndToFirstAudio; "-" when
        //               there was no anchor or no segment)
        //   gapP95   — p95 of the gaps between consecutive speech segments within the reply,
        //               on the same anchor-free segment clock (ms); "-" below two segments
        val gapP95 = if (turnGaps.isEmpty()) -1L else pct(turnGaps, 0.95)
        out += "event=turn label=$label gen=$gen outcome=$outcome stt=${fmt(turnStt)} " +
               "firstByte=${fmt(turnFirstByte)} firstText=${fmt(turnFirstText)} firstAudio=${fmt(turnFirstAudio)} fullReply=${fmt(turnFullReply)} " +
               "speechEndToFirstText=${fmt(turnSpeechToText)} speechEndToFirstAudio=${fmt(turnSpeechToAudio)} " +
               "speechEndToRenderDone=${fmt(turnSpeechToRender)} sttDecodeMs=${fmt(turnSttDecode)} " +
               "speechEndToFirstSound=${fmt(turnSpeechToFirstSound)} firstSoundBy=${turnFirstSoundBy.ifEmpty { "-" }} " +
               "session_turns=$sessionTurns route=${turnRoute.ifEmpty { "-" }} segs=${turnSegments.size} " +
               "lastSound=${fmt(turnLastSound)} gapP95=${fmt(gapP95)}"
        lastOutcome = outcome
        turnStt = -1L; turnFirstByte = -1L; turnFirstText = -1L; turnFirstAudio = -1L; turnFullReply = -1L
        turnSpeechToText = -1L; turnSpeechToAudio = -1L; turnSpeechToRender = -1L; turnSttDecode = -1L
        turnSpeechToFirstSound = -1L; turnFirstSoundBy = ""
        turnRoute = ""; turnSegments.clear(); turnGaps.clear(); turnLastSound = -1L
        if (turns % 8L == 0L) {
            out += "event=lat label=$label metric=first-byte p50=${pct(firstByte,0.50)} p95=${pct(firstByte,0.95)} n=${firstByte.size}"
            out += "event=lat label=$label metric=first-text p50=${pct(firstText,0.50)} p95=${pct(firstText,0.95)} n=${firstText.size}"
            out += "event=lat label=$label metric=first-audio p50=${pct(firstAudio,0.50)} p95=${pct(firstAudio,0.95)} n=${firstAudio.size}"
            out += "event=lat label=$label metric=full-reply p50=${pct(fullReply,0.50)} p95=${pct(fullReply,0.95)} n=${fullReply.size}"
            out += "event=lat label=$label metric=stt p50=${pct(stt,0.50)} p95=${pct(stt,0.95)} n=${stt.size}"
            out += "event=lat label=$label metric=speech-to-text p50=${pct(speechToText,0.50)} p95=${pct(speechToText,0.95)} n=${speechToText.size}"
            out += "event=lat label=$label metric=speech-to-audio p50=${pct(speechToAudio,0.50)} p95=${pct(speechToAudio,0.95)} n=${speechToAudio.size}"
            out += "event=lat label=$label metric=speech-to-render p50=${pct(speechToRender,0.50)} p95=${pct(speechToRender,0.95)} n=${speechToRender.size}"
            out += "event=lat label=$label metric=stt-decode p50=${pct(sttDecode,0.50)} p95=${pct(sttDecode,0.95)} n=${sttDecode.size}"
            out += "event=lat label=$label metric=speech-to-first-sound p50=${pct(speechToFirstSound,0.50)} p95=${pct(speechToFirstSound,0.95)} n=${speechToFirstSound.size}"
            // rolling window
            firstByte.clear(); firstText.clear(); firstAudio.clear(); fullReply.clear(); stt.clear()
            speechToText.clear(); speechToAudio.clear(); speechToRender.clear(); sttDecode.clear(); speechToFirstSound.clear()
        }
        out
    }
    private fun fmt(v: Long) = if (v < 0L) "-" else v.toString()
    internal fun windowCounts(): IntArray = synchronized(lock) {
        intArrayOf(firstByte.size, firstText.size, firstAudio.size, fullReply.size, stt.size,
            speechToText.size, speechToAudio.size, speechToRender.size, sttDecode.size)
    }
    fun reset() {
        synchronized(lock) {
            firstByte.clear(); firstText.clear(); firstAudio.clear(); fullReply.clear(); stt.clear()
            speechToText.clear(); speechToAudio.clear(); speechToRender.clear(); sttDecode.clear(); speechToFirstSound.clear()
            sessionSpeechToAudio.clear()
            turnRoute = ""; turnSegments.clear(); turnGaps.clear(); turnLastSound = -1L; lastOutcome = ""
            turns = 0; sessionTurns = 0; sessionEpoch++
        }
        ErTelemetry.beginSession()
    }

    private fun pct(l: List<Long>, p: Double): Long { if (l.isEmpty()) return 0L; val s = l.sorted(); return s[(s.size - 1).toDouble().times(p).toInt()] }
}
