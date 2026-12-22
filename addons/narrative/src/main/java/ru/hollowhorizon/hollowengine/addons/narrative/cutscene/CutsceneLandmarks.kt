package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID

/** Read on the level's owner thread. Snapshots never retain an entity or create an attachment. */
internal object CutsceneLandmarks {
    fun supports(entity: Entity) = entity is WorldObjectEntity || entity is NpcEntity

    fun capture(level: ClientLevel, only: UUID? = null): CutsceneLocation =
        capture(level, level.entitiesForRendering(), only)

    fun capture(level: ServerLevel, landmark: CutsceneLandmark?): CutsceneLocation =
        capture(level, listOfNotNull(landmark?.resolve(level)), landmark?.uuid)

    private fun capture(level: Level, entities: Iterable<Entity>, only: UUID?): CutsceneLocation {
        val invalid = mutableSetOf<UUID>()
        val landmarks = buildMap {
            for (entity in entities) {
                if (only != null && entity.uuid != only) continue
                if (entity.level() !== level || entity.isRemoved || !entity.isAlive) continue
                val kind = when (entity) {
                    is WorldObjectEntity -> LandmarkKind.OBJECT
                    is NpcEntity -> LandmarkKind.NPC
                    else -> continue
                }
                val basis = pose(entity)
                if (basis == null) {
                    invalid += entity.uuid
                    continue
                }
                put(entity.uuid, LoadedLandmark(CutsceneLandmark(entity.uuid, kind), entity.name.string, basis))
            }
        }
        return CutsceneLocation(level.dimension().location().toString(), landmarks, invalid)
    }

    fun pose(entity: Entity): CutsceneBasis? {
        val root = entity.sceneObjectOrNull?.takeUnless { it.isRemoved || it.scene.isClosed }
        val transform = root?.worldTransform
        val translation = transform?.getTranslation() ?: Vec3f.ZERO
        val rotation = transform?.getRotation() ?: QuatF.IDENTITY
        if (!translation.sqrLength().isFinite() || !rotation.sqrLength().isFinite() || rotation.sqrLength() == 0f) return null
        return fromRoot(SceneWorldSpace.ofEntity(entity), translation, rotation)
    }

    fun fromRoot(host: SceneWorldSpace, translation: Vec3f, rotation: QuatF): CutsceneBasis {
        val base = CutsceneBasis(host.position.x, host.position.y, host.position.z, host.rotation)
        return base.compose(CutsceneBasis(translation.x.toDouble(), translation.y.toDouble(),
            translation.z.toDouble(), rotation.normed()))
    }
}
