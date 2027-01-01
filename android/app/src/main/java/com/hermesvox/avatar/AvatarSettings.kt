package com.hermesvox.avatar

/** What an avatar does while there is work. */
enum class WorkStyle(val token: String) {
    /** Becomes the object for short jobs. When a job runs long, it takes its own shape again and plays. */
    AUTO("auto"),

    /** Turns into the object completely, and back. */
    BECOME("become"),

    /** Stays whole and uses its body on the object. */
    PLAY("play");

    companion object { fun of(token: String?) = values().firstOrNull { it.token == token } ?: AUTO }
}

/** The body's own colour, and the darker one it shades into. */
enum class BodyColour(val token: String, val rgb: DoubleArray, val deep: DoubleArray) {
    CYAN("cyan", v(0.1, 0.74, 1.0), v(0.05, 0.16, 0.62)),
    ROSE("rose", v(1.0, 0.55, 0.66), v(0.55, 0.1, 0.4)),
    GOLD("gold", v(1.0, 0.74, 0.3), v(0.55, 0.2, 0.05)),
    MOSS("moss", v(0.5, 0.76, 0.42), v(0.1, 0.22, 0.2));

    companion object { fun of(token: String?) = values().firstOrNull { it.token == token } ?: CYAN }
}

/** The colour of the gills, and of whatever an object wants noticed. */
enum class AccentColour(val token: String, val rgb: DoubleArray) {
    CORAL("coral", v(1.0, 0.3, 0.24)),
    VIOLET("violet", v(0.56, 0.32, 1.0)),
    MATCHING("matching", v(0.25, 0.9, 1.0));

    companion object { fun of(token: String?) = values().firstOrNull { it.token == token } ?: CORAL }
}

/**
 * Everything a person can choose about an avatar. Plain values: the screen reads them from
 * preferences through [AvatarControls], and the engine only ever sees this.
 */
data class AvatarSettings(
    val work: WorkStyle = WorkStyle.AUTO,
    /** With [WorkStyle.AUTO], how long a job runs before the avatar plays instead, in seconds. */
    val after: Float = 20f,
    val looseness: Float = 1f,
    val hands: Float = 1f,
    val head: Float = 1f,
    val smell: Float = 1f,
    val tail: Float = 1f,
    val voice: Float = 1f,
    /** How fast it plays, and how much it does when nothing is going on. */
    val pace: Float = 1f,
    val habits: Float = 1f,
    /** It comes to a touch. It shows helper agents as small ones of its kind. */
    val notice: Boolean = true,
    val helpers: Boolean = true,
    val body: BodyColour = BodyColour.CYAN,
    val accent: AccentColour = AccentColour.CORAL,
    val glow: Float = 1f,
    val size: Float = 1f,
    /** The share of particles that is drawn. */
    val detail: Float = 1f,
)
