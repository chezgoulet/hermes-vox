package com.hermesvox

/**
 * SpeechChunker — the #651 sentence-aware streaming chunker.
 *
 * The 0.10 [StreamTextChunker] was a flat 12+/30-char clause cutter tuned for Piper. Supertonic
 * 3's prosody wants sentences, not 2-second fragments, while the first piece still has to be
 * short for latency. This chunker is profile-driven ([TtsProfile]) and stateful only for the
 * bounded growth schedule; the *text* rule remains a pure function of the accumulated prefix:
 *
 *  1. A short first chunk: a settled sentence seam as soon as one is complete past min chars
 *     (even below the first target), else at the first target a clause seam, else a
 *     word-boundary cut. A clause is never emitted early: the sentence ending later in the
 *     same target window must win identically for whole-text and streamed buffers.
 *  2. Later chunks prefer the earliest complete sentence ending inside the current target
 *     window; growth is bounded by `previous actual length × growth` and the profile max.
 *  3. A clause seam is a fallback only when the target window is reached without a sentence
 *     ending (keeps latency bounded without chopping a live sentence on every comma). While
 *     a live dot is unsettled (NEED_MORE, distinct from NO_SEAM) every clause and cap fallback
 *     waits for the next delta too, mirroring [StreamTextChunker].
 *  4. No token is split, no punctuation-only chunk is emitted, and a dot at the live buffer
 *     end always waits for the next delta (or flush) because the token could still continue
 *     without whitespace (`71.` + `5`, `pierre.` + `cosson`). Once whitespace settles it at
 *     the target an unambiguous word-final dot is accepted, so streaming and whole-text agree
 *     without stalling mid-reply. A single token longer than the profile max is emitted whole
 *     by design (see [TtsProfile.worstChunkAudioSeconds] and docs/evidence/651-speech-chunking.md).
 *  5. [reset] is called at stream begin/flush/stop/engine adoption; the schedule restarts at
 *     short first-chunk sizing after every boundary.
 */
class SpeechChunker(initialProfile: TtsProfile = TtsProfiles.SUPERTONIC) {

    var profile: TtsProfile = initialProfile
        private set

    private var chunkIndex = 0
    private var targetChars: Int = initialProfile.firstChunkTarget.coerceAtLeast(1)

    /** Adopt a profile and restart the schedule (engine adoption / stream begin). */
    fun use(profile: TtsProfile) {
        this.profile = profile
        reset()
    }

    /** Restart the growth schedule for a new stream/engine. */
    fun reset() {
        chunkIndex = 0
        targetChars = profile.firstChunkTarget.coerceAtLeast(1)
    }

    /** The current (bounded) target for the next chunk; exposed for tests. */
    fun currentTargetChars(): Int = targetChars.coerceIn(minChars(), maxChars())

    private fun minChars(): Int = profile.minChunkChars.coerceIn(1, maxChars())
    private fun maxChars(): Int = maxOf(1, profile.maxChunkChars)

    /** Exclusive end of the next chunk to speak, or -1 while it must keep accumulating. */
    fun nextChunkEnd(s: CharSequence): Int = nextChunkEnd(s, final = false)

    private fun nextChunkEnd(s: CharSequence, final: Boolean): Int {
        if (s.isEmpty()) return -1
        val max = maxChars()
        val min = minChars()
        val target = currentTargetChars()
        if (!final && s.length < min) return -1

        // While live and shorter than the target, only a settled complete sentence may be
        // emitted early: it is found from the prefix, so delta packing cannot change the
        // result. Clause and cap fallbacks wait for the full target window so the first-chunk
        // precedence is the same whether the whole text is buffered or arrives char by char.
        val earlyLimit = minOf(max, s.length)
        if (!final && s.length < target) {
            val sentence = firstSentenceSeam(s, min, earlyLimit, final, target)
            if (sentence >= 0) return sentence + 1
            return -1
        }

        // The target window is full (or the buffer is final): decisions now use the fixed
        // target window, never unread text beyond it, so streaming and whole-text agree.
        val limit = minOf(target, s.length)
        when (val sentence = firstSentenceSeam(s, min, limit, final, target)) {
            NEED_MORE -> return -1
            NO_SEAM -> {}
            else -> return sentence + 1
        }

        // An unsettled live buffer-end dot waits for the next delta (or flush) before any
        // clause or cap fallback can fire.
        if (!final && hasUnsettledBufferEndDot(s, target)) return -1

        when (val clause = firstClauseSeam(s, min, limit, final, earliest = chunkIndex == 0)) {
            NEED_MORE -> return -1
            NO_SEAM -> {}
            else -> return clause + 1
        }

        if (final && s.length <= limit) return s.length
        return capCut(s, limit, final)
    }

    private fun hasUnsettledBufferEndDot(s: CharSequence, target: Int): Boolean {
        var last = s.length - 1
        while (last >= 0 && s[last].isWhitespace()) last--
        return last >= 0 && s[last] == '.' && dotKind(s, last, false, target) == Dot.NEEDS_MORE
    }

    /** Hand every complete chunk in [acc] to [emit], consuming it from [acc]. */
    fun drain(acc: StringBuilder, emit: (String) -> Unit) = drainInto(acc, final = false, emit = emit)

    private fun drainInto(acc: StringBuilder, final: Boolean, emit: (String) -> Unit) {
        while (acc.isNotEmpty() && acc[0].isWhitespace()) acc.deleteCharAt(0)
        while (true) {
            val end = nextChunkEnd(acc, final)
            if (end <= 0) return
            val chunk = acc.substring(0, end).trim()
            acc.delete(0, end)
            while (acc.isNotEmpty() && acc[0].isWhitespace()) acc.deleteCharAt(0)
            if (chunk.any { it.isLetterOrDigit() }) {
                emit(chunk)
                advance(chunk.length)
            }
        }
    }

    private fun advance(actualChars: Int) {
        chunkIndex++
        val grown = Math.round(actualChars * profile.growth).toInt()
        targetChars = grown.coerceIn(minChars(), maxChars())
    }

    /** End of turn: finish the tail with settled dot handling, then reset the schedule. */
    fun flush(acc: StringBuilder): List<String> {
        val out = ArrayList<String>()
        drainInto(acc, final = true) { out += it }
        val rest = acc.toString().trim()
        acc.setLength(0)
        if (rest.any { it.isLetterOrDigit() }) out += rest
        reset()
        return out
    }

    /**
     * A text/tool boundary inside one live stream: emit the held tail (including a buffer-end
     * dot that would otherwise wait for the next delta) and restart the schedule for the
     * post-tool text, without ending the stream. A tool before any text is a no-op: the empty
     * buffer is left untouched and the schedule is not reset.
     */
    fun flushBoundary(acc: StringBuilder): List<String> {
        if (acc.isBlank()) return emptyList()
        return flush(acc)
    }

    /** Test/tooling helper: chunks of a whole string, deterministic from a fresh schedule. */
    fun chunkAll(text: String): List<String> {
        reset()
        val acc = StringBuilder(text)
        val out = ArrayList<String>()
        drain(acc) { out += it }
        out += flush(acc)
        return out
    }

    private enum class Dot { SENTENCE, NOT_SENTENCE, NEEDS_MORE }

    /**
     * Earliest sentence-ending punctuation in [from, to). A live buffer-end dot is settled only
     * once the buffer has reached the target (or at end of turn); below that it waits for the
     * next delta, and abbreviations/initials/numbers are never sentence ends.
     */
    private fun firstSentenceSeam(s: CharSequence, from: Int, to: Int, final: Boolean, target: Int): Int {
        var i = from
        val end = minOf(to, s.length)
        while (i < end) {
            when (s[i]) {
                '!', '?', '\n' -> if (speakable(s, i + 1)) return i
                '.' -> when (dotKind(s, i, final, target)) {
                    Dot.SENTENCE -> if (speakable(s, i + 1)) return i
                    Dot.NOT_SENTENCE -> {}
                    Dot.NEEDS_MORE -> return NEED_MORE
                }
            }
            i++
        }
        return NO_SEAM
    }

    /**
     * Clause punctuation only; used as a latency fallback when no sentence ends in the window.
     * Returns the seam index, [NO_SEAM], or [NEED_MORE] when punctuation at the live buffer end
     * could still be extended by the next delta (e.g. `3,` + `14`, or a spaced dash arriving).
     */
    private fun firstClauseSeam(s: CharSequence, from: Int, to: Int, final: Boolean, earliest: Boolean): Int {
        var found = NO_SEAM
        var i = from
        val end = minOf(to, s.length)
        while (i < end) {
            val c = s[i]
            if (c == ',' || c == ';' || c == ':') {
                if (i + 1 >= s.length) {
                    if (!final) return NEED_MORE
                    if (speakable(s, i + 1)) {
                        if (earliest) return i
                        found = i
                    }
                } else if (s[i + 1].isWhitespace() && speakable(s, i + 1)) {
                    if (earliest) return i
                    found = i
                }
                i++
                continue
            }
            if (c == '-' && i + 1 >= s.length && !final) return NEED_MORE
            val hit = when (c) {
                '—', '–' -> speakable(s, i + 1)
                '-' -> i > 0 && s[i - 1].isWhitespace() && i + 1 < s.length &&
                    s[i + 1].isWhitespace() && speakable(s, i + 1)
                else -> false
            }
            if (hit) {
                if (earliest) return i
                found = i
            }
            i++
        }
        return found
    }

    /** Word-boundary cut at [limit]; a single token longer than the cap is never split. */
    private fun capCut(s: CharSequence, limit: Int, final: Boolean): Int {
        val lim = minOf(limit, s.length)
        var ws = lim - 1
        while (ws >= 0 && !s[ws].isWhitespace()) ws--
        if (ws > 0 && speakable(s, ws)) {
            var k = ws
            while (k < s.length && s[k].isWhitespace()) k++
            if (k >= s.length) return if (final) ws else -1
            var t = k
            while (t < s.length && !s[t].isWhitespace()) t++
            if ((k until t).any { s[it].isLetterOrDigit() }) return ws
            if (t >= s.length && !final) return -1
            var w = ws - 1
            while (w >= 0 && !s[w].isWhitespace()) w--
            return if (w > 0) w else t
        }
        return firstSpeakableTokenEnd(s, final)
    }

    /** Exclusive end of the first whitespace-delimited token with a letter/digit, or -1. */
    private fun firstSpeakableTokenEnd(s: CharSequence, final: Boolean): Int {
        var i = 0
        while (i < s.length) {
            while (i < s.length && s[i].isWhitespace()) i++
            val start = i
            while (i < s.length && !s[i].isWhitespace()) i++
            if (i >= s.length) return if (final) i else -1
            if ((start until i).any { s[it].isLetterOrDigit() }) return i
        }
        return -1
    }

    private fun speakable(s: CharSequence, end: Int): Boolean {
        for (k in 0 until minOf(end, s.length)) if (s[k].isLetterOrDigit()) return true
        return false
    }

    private fun dotKind(s: CharSequence, i: Int, final: Boolean, target: Int): Dot {
        val j = i + 1
        // A dot with nothing after it yet could still continue without whitespace in the next
        // delta (a decimal like `71.` + `5`, or a domain/email like `pierre.` + `cosson`).
        // Wait for the next delta (or flush) regardless of the target; never split the token.
        if (j >= s.length) {
            if (!final) return Dot.NEEDS_MORE
            val token = tokenBeforeDot(s, i)
            if (token.any { it.isDigit() }) return Dot.NOT_SENTENCE
            return if (isAbbreviationToken(s, i)) Dot.NOT_SENTENCE else Dot.SENTENCE
        }
        if (!s[j].isWhitespace()) return Dot.NOT_SENTENCE
        var k = j
        while (k < s.length && s[k].isWhitespace()) k++
        if (k >= s.length) {
            // A whitespace delta has arrived after the dot: the token is complete, so the
            // target rule applies; below target (live) keep waiting for a settled boundary.
            if (!final && s.length < target) return Dot.NEEDS_MORE
            return if (isAbbreviationToken(s, i)) Dot.NOT_SENTENCE else Dot.SENTENCE
        }
        if (!s[k].isLetter()) return Dot.NOT_SENTENCE
        return if (isAbbreviationToken(s, i)) Dot.NOT_SENTENCE else Dot.SENTENCE
    }

    /** The whitespace-delimited token immediately before [dot], including internal punctuation. */
    private fun tokenBeforeDot(s: CharSequence, dot: Int): String {
        var w = dot - 1
        while (w >= 0 && !s[w].isWhitespace()) w--
        return s.substring(w + 1, dot)
    }

    private fun isAbbreviationToken(s: CharSequence, dot: Int): Boolean {
        var w = dot - 1
        while (w >= 0 && (s[w].isLetterOrDigit() || s[w] == '.')) w--
        val token = s.substring(w + 1, dot).lowercase()
        return token.length <= 1 || token in STREAM_CHUNK_ABBREVIATIONS
    }

    companion object {
        private const val NO_SEAM = -1
        private const val NEED_MORE = -2
    }
}
