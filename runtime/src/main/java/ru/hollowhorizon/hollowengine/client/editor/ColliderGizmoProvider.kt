package ru.hollowhorizon.hollowengine.client.editor

import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.edited
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*

/**
 * Built-in [ComponentGizmoProvider] for [Collider]: renders the collider's oriented wireframe
 * frame and provides symmetric `+X`, `+Y`, `+Z` size handles.
 */
internal object ColliderGizmoProvider : ComponentGizmoProvider<Collider> {
    override fun build(
        gizmo: GizmoBuilder,
        host: SceneGizmoHost,
        node: SceneObject,
        componentId: UUID,
        component: Collider,
    ) {
        val colliderBase = MutableMat4f()
            .set(host.sceneToWorld)
            .mul(host.poseOf(node).worldTransform)
            .translate(component.offset)
            .rotate(component.orientation)
        val half = Vec3f(component.size.x * 0.5f, component.size.y * 0.5f, component.size.z * 0.5f)
        gizmo.box(colliderBase, half, FrameColor, width = 1.4f)

        fun worldPoint(local: Vec3f): Vec3 {
            val out = colliderBase.transform(local, 1f, MutableVec3f())
            return Vec3(out.x.toDouble(), out.y.toDouble(), out.z.toDouble())
        }

        fun worldDir(axis: Vec3f): Vec3 {
            val out = colliderBase.transform(axis, 0f, MutableVec3f())
            return Vec3(out.x.toDouble(), out.y.toDouble(), out.z.toDouble())
        }

        fun sizeHandle(
            handleId: String,
            origin: Vec3f,
            axis: Vec3f,
            color: UiColor,
            readout: (Float) -> Float,
            mutate: (Float) -> Collider,
        ) {
            gizmo.axisHandle(
                id = "collider:$componentId:$handleId",
                origin = worldPoint(origin),
                axis = worldDir(axis),
                color = color,
                onBegin = host::beginEdit,
                onDrag = { delta ->
                    host.editComponent(node, componentId, mutate(delta), mergeKey = "collider:$componentId:$handleId")
                },
                onCancel = {
                    host.restoreEdit {
                        host.editComponent(node, componentId, component, mergeKey = "collider:$componentId:$handleId")
                    }
                },
                onEnd = host::endEdit,
                readout = { delta -> formatGizmoNumber(readout(delta).toDouble()) },
            )
        }

        sizeHandle(
            handleId = "size-x",
            origin = Vec3f(half.x, 0f, 0f),
            axis = Vec3f.X_AXIS,
            color = GizmoColors.AXIS_X,
            readout = { (component.size.x + it * 2f).coerceAtLeast(MIN_SIZE) },
        ) { delta ->
            val next = (component.size.x + delta * 2f).coerceAtLeast(MIN_SIZE)
            component.edited { size = Vec3f(next, size.y, size.z) }
        }

        sizeHandle(
            handleId = "size-y",
            origin = Vec3f(0f, half.y, 0f),
            axis = Vec3f.Y_AXIS,
            color = GizmoColors.AXIS_Y,
            readout = { (component.size.y + it * 2f).coerceAtLeast(MIN_SIZE) },
        ) { delta ->
            val next = (component.size.y + delta * 2f).coerceAtLeast(MIN_SIZE)
            component.edited { size = Vec3f(size.x, next, size.z) }
        }

        sizeHandle(
            handleId = "size-z",
            origin = Vec3f(0f, 0f, half.z),
            axis = Vec3f.Z_AXIS,
            color = GizmoColors.AXIS_Z,
            readout = { (component.size.z + it * 2f).coerceAtLeast(MIN_SIZE) },
        ) { delta ->
            val next = (component.size.z + delta * 2f).coerceAtLeast(MIN_SIZE)
            component.edited { size = Vec3f(size.x, size.y, next) }
        }
    }

    private const val MIN_SIZE = 0.02f
    private val FrameColor = UiColor(0.45f, 0.85f, 1f, 0.85f)
}
