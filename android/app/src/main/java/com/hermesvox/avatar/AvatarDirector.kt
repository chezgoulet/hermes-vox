package com.hermesvox.avatar

import com.hermesvox.MotionState

/**
 * AvatarDirector — when the avatar does what.
 *
 * The call changes faster than a body can: a tool may run for a fifth of a second, and three may
 * follow each other. So work, once shown, stays long enough to be seen, and a short gap between two
 * tools does not bring the whole animal back. You always come first, though. Listening, speaking
 * and a question for you take effect at once.
 *
 * Pure: time comes in as milliseconds, so every rule here is tested off the phone.
 */
class AvatarDirector {
    /** What the call is doing, as far as the avatar cares. */
    data class Scene(
        val mood: Mood,
        /** The object, for [Mood.WORK]. */
        val thing: String? = null,
    )

    var shown = Scene(Mood.REST)
        private set
    private var since = 0L
    private var wanted = Scene(Mood.REST)
    private var wantedSince = 0L

    /** The call wants [want] at [now]. Returns what to show. */
    fun direct(want: Scene, now: Long): Scene {
        if (want != wanted) { wanted = want; wantedSince = now }
        if (want == shown) return shown
        val working = shown.mood == Mood.WORK || shown.mood == Mood.HELPERS
        val ready = when {
            want.mood in AT_ONCE || !working -> true
            now - since < SEEN_MS -> false
            want.mood == Mood.WORK || want.mood == Mood.HELPERS -> true
            else -> now - wantedSince >= GAP_MS
        }
        if (ready) { shown = want; since = now }
        return shown
    }

    companion object {
        /** How long an object is shown at least. Becoming one takes about a second and a half. */
        const val SEEN_MS = 3_200L

        /** How long a gap between two tools may be before the animal comes back. */
        const val GAP_MS = 1_200L

        /** Silence this long, with no tool running, calls for the hourglass. */
        const val STALL_MS = 6_000L

        private val AT_ONCE = setOf(Mood.LISTEN, Mood.SPEAK, Mood.ASK)

        /**
         * The tool that is running now, out of the [last] one named. Nobody clears the name when a tool is
         * done, but the motion moves on: after a tool and its result, thinking is only thinking.
         * [motion] is null where a state is set by hand, as in the Settings preview. In a stall it is the
         * motion from before, and [stalled] is true: a tool that is only slow is still running.
         */
        fun toolNow(motion: MotionState.Motion?, stalled: Boolean, last: String?): String? = when (motion) {
            null, MotionState.Motion.TOOL -> last
            MotionState.Motion.TOOL_RESULT -> last.takeIf { !stalled }
            else -> null
        }

        /**
         * What the being's state asks of an avatar. [state] is the being's own word for it
         * ([com.hermesvox.MotionState.Params.shape]), [tool] the gateway's name of the running tool.
         */
        fun read(state: String, tool: String?, asking: Boolean, stallMs: Long, before: Scene): Scene = when {
            asking -> Scene(Mood.ASK)
            state == "listening" -> Scene(Mood.LISTEN)
            state == "speaking" -> Scene(Mood.SPEAK)
            tool != null && (state == "thinking" || state == "waiting") ->
                if (AvatarCast.isHandOff(tool)) Scene(Mood.HELPERS) else Scene(Mood.WORK, AvatarCast.objectFor(tool))
            state == "waiting" -> if (stallMs >= STALL_MS) Scene(Mood.WORK, AvatarCast.WAITING)
                else if (before.mood == Mood.WORK || before.mood == Mood.HELPERS) before else Scene(Mood.THINK)
            state == "thinking" || state == "gather" || state == "streaming" -> Scene(Mood.THINK)
            state == "recoil" -> Scene(Mood.LISTEN)
            state == "settle" || state == "bloom" -> Scene(Mood.DONE)
            else -> Scene(Mood.REST)
        }
    }
}
