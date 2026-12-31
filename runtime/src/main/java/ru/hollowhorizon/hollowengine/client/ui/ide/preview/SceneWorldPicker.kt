package ru.hollowhorizon.hollowengine.client.ui.ide.preview

import net.minecraft.client.Minecraft
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import net.minecraft.world.phys.shapes.CollisionContext
import org.joml.Vector3d
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.editor.*
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.ui.UiCanvasDrawScope
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.ParticipantPreview
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.SceneViewportState
import ru.hollowhorizon.hollowengine.common.animation.orientation
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.scene.calculateBounds
import java.util.UUID

private fun SceneWorldSpace.local(point: Vec3): Vec3 {
    val offset = Vector3d(point.x, point.y, point.z).sub(position)
    rotation.orientation().transformInverse(offset)
    return Vec3(offset.x / scale.x, offset.y / scale.y, offset.z / scale.z)
}

internal sealed class WorldPick(val space: SceneWorldSpace) {
    class Actor(space: SceneWorldSpace, val id: UUID, val bounds: AABB) : WorldPick(space)
    class Surface(space: SceneWorldSpace, val point: Vec3) : WorldPick(space)

    fun applyTo(document: EmbeddedSceneDocument<*>) = when (this) {
        is Actor -> document.pickParticipant(id)
        is Surface -> document.pickSurface(point)
    }

    fun draw(scope: UiCanvasDrawScope, session: GizmoSession) {
        fun line(points: List<Pt>) = GizmoRenderer.strokeLine(scope, points, GizmoColors.BOUNDS_HOVER, 1.5f)
        when (this) {
            is Actor -> session.geometry.buildBoundsEdges(bounds, space::local).forEach(::line)
            is Surface -> {
                val p = session.projector.project(space.local(point))
                if (!p.onScreen) return
                line(listOf(Pt(p.x - 5f, p.y), Pt(p.x + 5f, p.y)))
                line(listOf(Pt(p.x, p.y - 5f), Pt(p.x, p.y + 5f)))
            }
        }
    }
}

/** Both spaces share a ray parameter, even when the stage is rotated or scaled. */
internal class WorldPickRay(
    private val space: SceneWorldSpace, private val from: Vec3, to: Vec3, surface: Vec3?, includeSurface: Boolean,
) {
    private val end = surface ?: to
    private val localFrom = space.local(from)
    private val localEnd = space.local(end)
    private var fractionSquared = 1.0
    var closest: WorldPick? = if (includeSurface && surface != null) WorldPick.Surface(space, surface) else null
        private set

    fun body(id: UUID, bounds: AABB) = test(id, bounds, space, from, end)

    fun preview(id: UUID, bounds: AABB) = test(id, bounds, SceneWorldSpace.IDENTITY, localFrom, localEnd)

    private fun test(id: UUID, bounds: AABB, basis: SceneWorldSpace, start: Vec3, limit: Vec3) {
        val hit = bounds.clip(start, limit).orElse(null) ?: return
        val distance = start.distanceToSqr(hit) / start.distanceToSqr(limit)
        if (distance < fractionSquared) {
            fractionSquared = distance
            closest = WorldPick.Actor(basis, id, bounds)
        }
    }
}

internal fun SceneViewportState.pickWorldTarget(
    rect: UiRect, x: Float, y: Float, space: SceneWorldSpace, includeSurface: Boolean,
    actors: Map<UUID, ParticipantPreview>, hidden: Set<UUID>,
): WorldPick? {
    val client = Minecraft.getInstance()
    val level = client.level ?: return null
    val basis = cameraBasis()
    val direction = Vector3f(basis.forward).add(pointerOffset(rect, x, y))
    return space.traceRay(basis.eye, direction, client.previewFarPlane.toDouble()) { from, to ->
        val block = level.clip(ClipContext(from, to, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, CollisionContext.empty()))
        val surface = block.location.takeIf { block.type == HitResult.Type.BLOCK && !block.isInside }
        val ray = WorldPickRay(space, from, to, surface, includeSurface)
        val partialTick = TickHandler.partialTick
        for (entity in level.entitiesForRendering()) {
            if (entity !is NpcEntity && entity !is WorldObjectEntity || !entity.isAlive) continue
            if (entity.uuid in hidden || actors[entity.uuid]?.visible == true) continue
            val bounds = when (entity) {
                is WorldObjectEntity -> WorldObjectEditing.bounds(entity, partialTick)
                else -> entity.boundingBox.move(entity.getPosition(partialTick).subtract(entity.position()))
            }
            ray.body(entity.uuid, bounds.inflate(entity.pickRadius.toDouble()))
        }
        for ((id, actor) in actors) {
            if (id in hidden || !actor.visible || actor.root.isRemoved) continue
            ray.preview(id, actor.root.calculateBounds()?.toAABB() ?: continue)
        }
        ray.closest
    }
}
