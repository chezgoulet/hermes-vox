package com.hermesvox

/**
 * ToolGap — a tool wait inside one streamed turn is its own Presence window, pure JVM.
 *
 * The pre-tool text ends the turn's Presence cadence because the reply is speaking. When a
 * `function_call` follows that text, the wait until post-tool text is a new mind-work window:
 * Presence cadence and filler timing run from the tool start, and a line may take the floor
 * once the pre-tool audio is no longer busy. This object owns those state transitions and the
 * delivery gate so the controller and the pure tests ask the same rules.
 */
class ToolGap {
    private val lock = Any()
    private var open = false
    private var startedAtMs = 0L
    private var textSinceBoundary = false

    /** A new turn: no gap, and no pre-tool text yet. */
    fun newTurn() = synchronized(lock) {
        open = false
        startedAtMs = 0L
        textSinceBoundary = false
    }

    /**
     * A non-blank reply text delta. It marks text for the next tool boundary and closes an open
     * tool gap (post-tool text is the reply again). Returns true when it ended an open gap.
     */
    fun text(): Boolean = synchronized(lock) {
        val closed = open
        if (closed) {
            open = false
            startedAtMs = 0L
        }
        textSinceBoundary = true
        closed
    }

    /**
     * A `function_call` event. Opens a tool-gap window only when reply text arrived since the
     * previous boundary and no gap is already open; a tool before any text, or a consecutive
     * tool call inside the same wait, leaves the existing window (or turn window) alone.
     * Returns the gap's start time, or 0 when no new gap opened.
     */
    fun toolCall(nowMs: Long): Long = synchronized(lock) {
        if (open || !textSinceBoundary) return@synchronized 0L
        textSinceBoundary = false
        open = true
        startedAtMs = nowMs
        nowMs
    }

    /** Turn end/cancel: no gap survives the turn. */
    fun endTurn() = synchronized(lock) {
        open = false
        startedAtMs = 0L
        textSinceBoundary = false
    }

    fun isOpen(): Boolean = synchronized(lock) { open }

    fun startedAtMs(): Long = synchronized(lock) { if (open) startedAtMs else 0L }

    /**
     * May Presence take the audio floor in this tool gap? Never when Presence is off, voice is
     * off, the turn is cancelled, an approval card is waiting for the human, or reply audio is
     * still busy (an actively playing chunk, a queued chunk, or a synthesizing worker).
     */
    fun deliveryAllowed(
        presenceOn: Boolean,
        voiceOn: Boolean,
        turnLive: Boolean,
        cancelled: Boolean,
        approvalWaiting: Boolean,
        replyBusy: Boolean,
    ): Boolean = synchronized(lock) {
        open && presenceOn && voiceOn && turnLive && !cancelled && !approvalWaiting && !replyBusy
    }
}
