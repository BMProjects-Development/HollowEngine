package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import kotlinx.serialization.Serializable
import org.joml.Quaterniond
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForQuatF
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID

/** Rigid frame in blocks. Scale belongs to the actor, not the coordinate system. */
@Serializable
data class CutsceneBasis(
    val x: Double = 0.0, val y: Double = 0.0, val z: Double = 0.0,
    @Serializable(with = ForQuatF::class) val rotation: QuatF = QuatF.IDENTITY,
) {
    init {
        require(x.isFinite() && y.isFinite() && z.isFinite())
        require(rotation.sqrLength() in 0.999f..1.001f) { "Invalid cutscene rotation" }
    }

    val space get() = SceneWorldSpace(Vector3d(x, y, z), rotation)

    private fun rotate(point: Vector3d, inverse: Boolean = false): Vector3d {
        val q = Quaterniond(rotation.x.toDouble(), rotation.y.toDouble(), rotation.z.toDouble(), rotation.w.toDouble()).normalize()
        return if (inverse) q.transformInverse(point) else q.transform(point)
    }

    fun compose(local: CutsceneBasis): CutsceneBasis {
        val point = rotate(Vector3d(local.x, local.y, local.z)).add(x, y, z)
        return CutsceneBasis(point.x, point.y, point.z, (rotation * local.rotation).normed())
    }

    fun relativeTo(parent: CutsceneBasis): CutsceneBasis {
        val point = parent.rotate(Vector3d(x - parent.x, y - parent.y, z - parent.z), inverse = true)
        val q = parent.rotation
        return CutsceneBasis(point.x, point.y, point.z, (QuatF(-q.x, -q.y, -q.z, q.w) * rotation).normed())
    }

    companion object {
        fun from(frame: CutsceneFrame) = CutsceneBasis(
            frame.origin.x.toDouble(), frame.origin.y.toDouble(), frame.origin.z.toDouble(),
            QuatF((-frame.yaw).deg, Vec3f.Y_AXIS),
        )
    }
}

@Serializable
enum class LandmarkKind { OBJECT, NPC }

@Serializable
data class CutsceneLandmark(@Serializable(with = ForUuid::class) val uuid: UUID, val kind: LandmarkKind)

data class LoadedLandmark(val key: CutsceneLandmark, val name: String, val pose: CutsceneBasis)

data class CutsceneLocation(
    val dimension: String,
    val landmarks: Map<UUID, LoadedLandmark>,
    val invalid: Set<UUID> = emptySet(),
)

enum class PlacementProblem { NO_WORLD, WRONG_DIMENSION, UNLOADED, INCOMPATIBLE }

data class PlacementResolution(val basis: CutsceneBasis?, val problem: PlacementProblem? = null)

/** Without a reference the offset is a map pose, otherwise it is local to the referenced root. */
@Serializable
data class CutscenePlacement(
    val dimension: String? = null,
    val reference: CutsceneLandmark? = null,
    val offset: CutsceneBasis = CutsceneBasis(),
) {
    init {
        require(reference == null || !dimension.isNullOrBlank()) { "A landmark requires a dimension" }
    }

    fun resolve(location: CutsceneLocation?): PlacementResolution {
        if (dimension == null) return PlacementResolution(offset)
        if (location == null) return PlacementResolution(null, PlacementProblem.NO_WORLD)
        if (dimension != location.dimension) return PlacementResolution(null, PlacementProblem.WRONG_DIMENSION)
        if (reference == null) return PlacementResolution(offset)
        if (reference.uuid in location.invalid) return PlacementResolution(null, PlacementProblem.INCOMPATIBLE)
        val actor = location.landmarks[reference.uuid] ?: return PlacementResolution(null, PlacementProblem.UNLOADED)
        if (actor.key.kind != reference.kind) return PlacementResolution(null, PlacementProblem.INCOMPATIBLE)
        return PlacementResolution(actor.pose.compose(offset))
    }

    /** Keeping the world path changes the common parent of every curve, including its tangent vectors. */
    fun changeBase(location: CutsceneLocation, target: LoadedLandmark?, preserveWorld: Boolean): CutscenePlacement {
        require(target == null || location.landmarks[target.key.uuid] == target)
        require(target != null || preserveWorld) { "A map placement needs a world pose" }
        val next = if (preserveWorld) {
            val current = requireNotNull(resolve(location).basis) { "Cannot rebase an unresolved placement" }
            if (target == null) current else current.relativeTo(target.pose)
        } else if (reference != null && target != null) offset else CutsceneBasis()
        return CutscenePlacement(location.dimension, target?.key, next)
    }
}
