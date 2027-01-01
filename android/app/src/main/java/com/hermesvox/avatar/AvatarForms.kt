package com.hermesvox.avatar

/**
 * AvatarForms — every avatar the app knows, and the two ways of having none.
 *
 * [SHAPES] is the app without an avatar: each state is one of the shapes, drawn by the shape
 * renderer. [NOTHING] draws nothing at all, which also saves battery.
 */
object AvatarForms {
    const val SHAPES = "shapes"
    const val NOTHING = "none"

    /** The avatars, in the order Settings lists them. This list is the only place to add one. */
    val ALL: List<AvatarForm> = listOf(Axolotl)

    /** What an app from before the avatars keeps showing, and the fallback for an id this build lacks. */
    const val DEFAULT = SHAPES

    /** What a new install starts with. */
    val STARTER: String = Axolotl.id

    /** The avatar with this id, or null for a way of having none (or an id this build lacks). */
    fun of(id: String?): AvatarForm? = ALL.firstOrNull { it.id == id }

    /** Every choice, avatars first. */
    val CHOICES: List<String> = ALL.map { it.id } + SHAPES + NOTHING

    /** A stored choice made safe: an avatar this build does not have falls back to the shapes. */
    fun known(id: String?): String = if (id in CHOICES) id!! else DEFAULT
}
