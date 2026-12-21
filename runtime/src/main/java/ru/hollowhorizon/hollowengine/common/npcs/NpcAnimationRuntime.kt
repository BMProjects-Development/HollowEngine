package ru.hollowhorizon.hollowengine.common.npcs

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.animation.AnimationPlayback
import ru.hollowhorizon.hollowengine.common.animation.ModelAnimations
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.ServerModelAnimationMetadata
import ru.hollowhorizon.hollowengine.common.scene.firstModelLocation

object NpcAnimationRuntime {
    /** The model [entity] shows, when its scene carries one. */
    fun modelOf(entity: Entity): String? =
        entity.sceneObjectOrNull?.firstModelLocation()

    /** The clip names of [entity]'s model, or null when the entity has no model the server can read. */
    fun animationNames(entity: Entity): Set<String>? =
        modelOf(entity)?.let { model ->
            ServerModelAnimationMetadata.model(model)?.let { ModelAnimations.names(model, it.animationsByName.keys, false) }
        }

    fun animationDuration(entity: Entity, animation: String): Float? {
        return AnimationPlayback.resolve(entity, animation)?.duration
    }

    fun apply(
        entity: Entity,
        from: String?,
        to: String?,
        playMode: AnimationPlayMode,
        duration: Float = DEFAULT_FADE_DURATION,
        fadeIn: Float = DEFAULT_FADE_DURATION,
        fadeOut: Float = DEFAULT_FADE_DURATION,
    ) {
        if (!from.isNullOrBlank()) AnimationPlayback.stop(entity, from, duration)
        if (!to.isNullOrBlank()) AnimationPlayback.start(entity, to, fadeIn, fadeOut, 1f, playMode)
    }

    fun clear(entity: Entity) = AnimationPlayback.clear(entity)

    private const val DEFAULT_FADE_DURATION = 0.2f
}
