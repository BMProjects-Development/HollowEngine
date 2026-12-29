package ru.hollowhorizon.hollowengine.client.editor

import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.render.lighting.ProjectorLens
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.sqrt

/** The four corner rays hit the range sphere at the last depth that fits the entire image. */
internal object ProjectorGizmoProvider : ComponentGizmoProvider<SpotLight> {
    override fun build(
        gizmo: GizmoBuilder, host: SceneGizmoHost, node: SceneObject, componentId: UUID, component: SpotLight,
    ) {
        val image = component.projection ?: return
        val range = component.effectiveRange.toDouble().takeIf { it > 0.0 } ?: return
        val pose = host.poseOf(node)
        val lens = ProjectorLens.resolve(pose, image) ?: return
        val aspect = lens.aspect.toDouble()
        val slope = lens.slopeY.toDouble()
        val depth = range / hypot(1.0, hypot(slope, slope * aspect))
        val height = slope * depth
        val width = height * aspect
        val transform = host.sceneToWorld
        val turn = (transform.getRotation() * pose.parentRotation * pose.localTransform.rotation).normed()
        fun Vec3f.point() = Vec3(x.toDouble(), y.toDouble(), z.toDouble())
        val origin = transform.transform(pose.worldTransform.getTranslation(), 1f, MutableVec3f()).point()
        val right = Vec3f.X_AXIS.rotateBy(turn).point()
        val up = Vec3f.Y_AXIS.rotateBy(turn).point()
        val forward = Vec3f.Z_AXIS.rotateBy(turn).point().scale(-1.0)
        val end = origin.add(forward.scale(range))
        val center = origin.add(forward.scale(depth))
        fun corner(x: Double, y: Double) = center.add(right.scale(x)).add(up.scale(y))
        val frame = listOf(corner(-width, height), corner(width, height), corner(width, -height), corner(-width, -height))
        for (corner in frame) gizmo.segment(origin, corner, GizmoColors.BOUNDS)
        gizmo.polyline(frame, GizmoColors.BOUNDS_ACTIVE, closed = true)
        gizmo.segment(origin, end, GizmoColors.AXIS_Z)

        fun handle(
            name: String, position: Vec3, axis: Vec3, color: Color, value: (Float) -> Float, change: SpotLight.(Float) -> Unit,
        ) {
            val id = "projector:$componentId:$name"
            gizmo.axisHandle(
                id, position, axis, color, onBegin = host::beginEdit, onEnd = host::endEdit,
                readout = { formatGizmoNumber(value(it).toDouble()) },
                onDrag = { delta -> host.editComponent(node, componentId, component.edited { change(value(delta)) }, id) },
                onCancel = { host.restoreEdit { host.editComponent(node, componentId, component, id) } },
            )
        }
        handle("range", end, forward, GizmoColors.AXIS_Z, { (range + it).coerceAtLeast(0.0).toFloat() }) {
            useManualRange(it)
        }
        handle("fov", corner(0.0, height), up, GizmoColors.AXIS_Y, { delta ->
            val h = (height + delta).coerceAtLeast(0.0)
            val z = sqrt((range * range - h * h * (1.0 + aspect * aspect)).coerceAtLeast(0.0))
            Math.toDegrees(2.0 * atan2(h, z)).coerceIn(LightProjection.MIN_FOV, LightProjection.MAX_FOV).toFloat()
        }) {
            projection = image.copy(fieldOfView = it)
        }
    }
}
