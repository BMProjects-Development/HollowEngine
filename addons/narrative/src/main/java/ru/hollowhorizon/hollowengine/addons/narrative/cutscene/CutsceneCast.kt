package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.server.level.ServerLevel
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjects
import ru.hollowhorizon.hollowengine.common.npcs.registry.npcs
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.animation.SceneAnimationBinding
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.UUID

/** Resolve once on the level thread. A presentation cannot create, replace or reparent a world entity. */
internal fun CutsceneAsset.resolveCast(level: Level, entities: Iterable<Entity>, partial: Boolean = false): Map<UUID, SceneObject> {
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
        val target = SceneAnimationBinding.target(entity, level)
        if (target == null && partial) continue
        result[key.uuid] = requireNotNull(target) { "Unavailable participant $key" }
    }
    require(partial || result.keys == wanted.keys) { "Missing cutscene participants: ${wanted.keys - result.keys}" }
    return result
}

internal fun CutsceneAsset.prepare(
    stage: SceneObject, actors: Map<UUID, SceneObject>, partial: Boolean = false,
): SceneAnimationBinding.Prepared {
    val declared = participants.mapTo(hashSetOf()) { it.uuid }
    require(if (partial) declared.containsAll(actors.keys) else actors.keys == declared) { "Cutscene participants do not match the document" }
    return SceneAnimationBinding.prepareStage(stage, animation, actors.mapKeys { SceneAddress.external(it.key) }, declared - actors.keys)
}

internal fun CutsceneLandmark.resolve(level: ServerLevel): Entity? = when (kind) {
    LandmarkKind.NPC -> level.server.npcs.run {
        record(uuid)?.takeIf { !it.isDead && it.dimension == level.dimension() }?.let { resolve(uuid) }
    }
    LandmarkKind.OBJECT -> level.server.worldObjects.run {
        record(uuid)?.takeIf { it.dimension == level.dimension() }?.let { resolve(uuid) }
    }
}?.takeIf { it.level() === level && it.isAlive }

internal fun CutsceneAsset.serverCast(level: ServerLevel) =
    resolveCast(level, participants.mapNotNull { it.resolve(level) })

internal fun Scene.publishPlacement(level: ServerLevel, save: Boolean) {
    when (val host = extensionOrNull<Entity>()) {
        is NpcEntity -> level.server.npcs.publishPlacement(host, save)
        is WorldObjectEntity -> level.server.worldObjects.publishPlacement(host, save)
    }
}

internal fun Scene.isEmbodied(level: ServerLevel): Boolean = when (val host = extensionOrNull<Entity>()) {
    is NpcEntity -> level.server.npcs.isLoaded(host.uuid)
    is WorldObjectEntity -> level.server.worldObjects.isLoaded(host.uuid)
    else -> true
}
