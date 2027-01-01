package com.hermesvox.avatar.objects

import com.hermesvox.avatar.AvatarObject
import com.hermesvox.avatar.Particle
import com.hermesvox.avatar.Scene

/** Every object there is. One shelf belongs to one engine, because objects keep a little state. */
internal class ObjectShelf(pt: Particle, scene: Scene) {
    val all: List<AvatarObject> = WorkObjects(pt, scene).all + ClassicObjects(pt, scene).all + MoreObjects(pt, scene).all
    private val byId = all.associateBy { it.id }

    fun has(id: String) = id in byId
    fun of(id: String): AvatarObject = byId.getValue(id)
}
