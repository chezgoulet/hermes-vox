package com.hermesvox

/**
 * ReplyFloor — who owns the streaming reply's audio track across a glue line, pure JVM.
 *
 * The old `replyOwnsTrack` boolean was enough while glue was forbidden after the reply began.
 * A tool-gap Presence line is allowed while the stream worker is waiting for post-tool text:
 * the glue one-shot replaces the track, so two orderings must both keep the next reply chunk:
 *
 *  - the glue ends before the next chunk: [glueFinished] says to re-open the stream, so the
 *    next chunk builds/writes into a fresh track instead of hitting a closed fence;
 *  - the next chunk arrives first: the worker cuts the glue and calls [replyChunk], which
 *    claims the re-opened track; the glue's late completion then reports no reopen and cannot
 *    reset the new track the reply is already writing into.
 */
class ReplyFloor {
    private val lock = Any()
    private var replyOwns = false
    private var glueOwns = false

    fun streamBegin() = synchronized(lock) { replyOwns = false; glueOwns = false }

    fun streamAborted() = synchronized(lock) { replyOwns = false; glueOwns = false }

    /** The reply's worker is about to write a chunk (after any handoff); the reply owns the track. */
    fun replyChunk() = synchronized(lock) { replyOwns = true; glueOwns = false }

    /**
     * A glue line is about to play. Returns true when the reply currently owned the track and
     * the caller must stop/detach it before the one-shot takes over.
     */
    fun glueStarted(): Boolean = synchronized(lock) {
        val detach = replyOwns && !glueOwns
        replyOwns = false
        glueOwns = true
        detach
    }

    /**
     * The glue ended (spoken, cut, or unable to start). Returns true when no reply chunk has
     * claimed the track since the glue started, so the stream must be re-opened.
     */
    fun glueFinished(): Boolean = synchronized(lock) {
        if (!glueOwns) return@synchronized false
        glueOwns = false
        true
    }

    fun replyOwnsTrack(): Boolean = synchronized(lock) { replyOwns }

    fun glueOwnsTrack(): Boolean = synchronized(lock) { glueOwns }
}
