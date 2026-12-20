package ru.hollowhorizon.hollowengine.common.ui.scene

import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelRaycast
import java.util.UUID

internal fun ScreenProjection.accepts(owner: UUID, viewer: UUID): Boolean = audience.accepts(owner, viewer)

internal fun SurfaceAudience.accepts(owner: UUID?, viewer: UUID?): Boolean = when (this) {
    SurfaceAudience.Owner -> owner != null && owner == viewer
    is SurfaceAudience.Viewers -> viewer != null && viewer in players
    SurfaceAudience.Spatial -> true
}

internal fun ViewInfluence.weight(distance: Double): Float {
    if (!distance.isFinite()) return 0f
    val end = maxDistance ?: return 1f
    if (!end.isFinite() || distance > end) return 0f
    val start = fadeStart?.coerceAtLeast(0f) ?: return 1f
    if (!start.isFinite() || start >= end || distance <= start) return 1f
    return ((end - distance) / (end - start)).toFloat().coerceIn(0f, 1f)
}

internal fun ViewInfluence.visibility(viewer: Entity, eye: Vec3, target: Vec3, inView: () -> Boolean): Float {
    val distance = eye.distanceTo(target)
    val weight = weight(distance)
    if (weight <= 0f || requireInView && !inView()) return 0f
    if (requireLineOfSight && distance > 0.0 &&
        UiPanelRaycast(viewer, eye, target.subtract(eye).normalize()).isOccluded(distance)
    ) return 0f
    return weight
}

/** Translate relative to the camera before narrowing the scene origin to floats. */
internal fun SceneObject.relativePlacement(origin: Vec3): Matrix4f =
    SceneWorldSpace(Vector3d(origin.x, origin.y, origin.z)).matrixFrom(scene.context.worldSpace())
        .mul(worldTransform).asMatrix4f()

internal fun SceneObject.worldPoint(): Vec3 {
    val origin = scene.context.worldSpace().position
    val matrix = relativePlacement(Vec3(origin.x, origin.y, origin.z))
    return Vec3(origin.x + matrix.m30(), origin.y + matrix.m31(), origin.z + matrix.m32())
}

internal fun UiMarker.resolveTarget(): SceneObject? {
    val node = if (refAddress("target") == null) sceneObject else target
    return node?.takeIf { it.isActive && it.isVisible && it.scene.context.side == scene.context.side &&
        (it.scene === scene || it.scene.extensionOrNull<Entity>()?.level() === scene.extensionOrNull<Entity>()?.level()) }
}

internal fun SurfaceResolution.valid() = width > 0 && height > 0

internal fun SurfaceResolution.panelHeight(widthInBlocks: Float): Float =
    if (valid() && widthInBlocks.isFinite() && widthInBlocks > 0) widthInBlocks * height / width else 0f
