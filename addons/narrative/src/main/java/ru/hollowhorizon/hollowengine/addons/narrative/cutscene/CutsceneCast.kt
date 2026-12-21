package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.common.animation.SceneAnimationBinding
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.UUID

/** Resolve once on the level thread. A presentation cannot create, replace or reparent a world entity. */
internal fun CutsceneAsset.resolveCast(level: Level, entities: Iterable<Entity>): Map<UUID, SceneObject> {
    if (participants.isEmpty()) return emptyMap()
    val wanted = participants.associateBy { it.uuid }
    val result = mutableMapOf<UUID, SceneObject>()
    for (entity in entities) {
        val key = wanted[entity.uuid] ?: continue
        val valid = when (key.kind) {
            LandmarkKind.NPC -> entity is NpcEntity
            LandmarkKind.OBJECT -> entity is WorldObjectEntity
        }
        require(valid) { "Unexpected participant type for $key" }
        result[key.uuid] = requireNotNull(SceneAnimationBinding.target(entity, level)) { "Unavailable participant $key" }
    }
    require(result.keys == wanted.keys) { "Missing cutscene participants: ${wanted.keys - result.keys}" }
    return result
}

internal fun CutsceneAsset.prepare(stage: SceneObject, actors: Map<UUID, SceneObject>): SceneAnimationBinding.Prepared {
    require(actors.keys == participants.mapTo(hashSetOf()) { it.uuid }) { "Cutscene participants do not match the document" }
    return SceneAnimationBinding.prepareStage(stage, animation, actors.mapKeys { SceneAddress.external(it.key) })
}
