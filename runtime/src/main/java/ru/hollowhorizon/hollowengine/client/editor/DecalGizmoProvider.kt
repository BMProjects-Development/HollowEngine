package ru.hollowhorizon.hollowengine.client.editor

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.decals.DecalExtents
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.decals.DecalGuidePart
import ru.hollowhorizon.hollowengine.client.decals.DecalShapes
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.edited
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*

/**
 * Built-in [ComponentGizmoProvider] for [Decal]: renders the projection volume, source face,
 * and direction guides, plus interactive handles for width, length, and projection reach.
 */
internal object DecalGizmoProvider : ComponentGizmoProvider<Decal> {
    override fun build(
        gizmo: GizmoBuilder,
        host: SceneGizmoHost,
        node: SceneObject,
        componentId: UUID,
        component: Decal,
    ) {
        val nodeMatrix = MutableMat4f().set(host.sceneToWorld).mul(host.poseOf(node).worldTransform)
        val placement = nodeMatrix.asMatrix4f()
        val ground = if (host.sceneToWorld === Mat4f.IDENTITY) DecalGround.floor() else DecalGround.world(Vec3.ZERO)
        val extent = DecalExtents.of(node, component, placement, ground)
        if (!extent.isValid) return
        val shape = Matrix4f(placement).mul(DecalShapes.unitCube(extent))

        DecalShapes.guide(shape) { start, end, kind ->
            gizmo.segment(
                Vec3(start.x.toDouble(), start.y.toDouble(), start.z.toDouble()),
                Vec3(end.x.toDouble(), end.y.toDouble(), end.z.toDouble()),
                colorOf(kind),
                if (kind == DecalGuidePart.VOLUME) 1.2f else 1.8f,
            )
        }

        fun worldPoint(x: Float, y: Float, z: Float): Vec3 {
            val out = nodeMatrix.transform(Vec3f(x, y, z), 1f, MutableVec3f())
            return Vec3(out.x.toDouble(), out.y.toDouble(), out.z.toDouble())
        }

        fun worldDir(x: Float, y: Float, z: Float): Vec3 {
            val out = nodeMatrix.transform(Vec3f(x, y, z), 0f, MutableVec3f())
            return Vec3(out.x.toDouble(), out.y.toDouble(), out.z.toDouble())
        }

        fun decalHandle(
            handleId: String,
            origin: Vec3f,
            axis: Vec3f,
            color: Color,
            readout: (Float) -> Float,
            mutate: (Float) -> Decal,
        ) {
            gizmo.axisHandle(
                id = "decal:$componentId:$handleId",
                origin = worldPoint(origin.x, origin.y, origin.z),
                axis = worldDir(axis.x, axis.y, axis.z),
                color = color,
                onBegin = host::beginEdit,
                onDrag = { delta ->
                    host.editComponent(node, componentId, mutate(delta), mergeKey = "decal:$componentId:$handleId")
                },
                onCancel = {
                    host.restoreEdit {
                        host.editComponent(node, componentId, component, mergeKey = "decal:$componentId:$handleId")
                    }
                },
                onEnd = host::endEdit,
                readout = { delta -> formatGizmoNumber(readout(delta).toDouble()) },
            )
        }

        decalHandle(
            handleId = "width",
            origin = Vec3f(extent.width * 0.5f, 0f, 0f),
            axis = Vec3f.X_AXIS,
            color = GizmoColors.AXIS_X,
            readout = { (extent.width + it * 2f).coerceAtLeast(MIN_EXTENT) },
        ) { delta ->
            component.edited { width = (extent.width + delta * 2f).coerceAtLeast(MIN_EXTENT) }
        }

        decalHandle(
            handleId = "length",
            origin = Vec3f(0f, 0f, extent.length * 0.5f),
            axis = Vec3f.Z_AXIS,
            color = GizmoColors.AXIS_Z,
            readout = { (extent.length + it * 2f).coerceAtLeast(MIN_EXTENT) },
        ) { delta ->
            component.edited { length = (extent.length + delta * 2f).coerceAtLeast(MIN_EXTENT) }
        }

        val reachValue = component.reach ?: extent.reach
        decalHandle(
            handleId = "reach",
            origin = Vec3f(0f, -reachValue, 0f),
            axis = Vec3f(0f, -1f, 0f),
            color = GizmoColors.AXIS_Y,
            readout = { (reachValue + it).coerceAtLeast(MIN_EXTENT) },
        ) { delta ->
            component.edited { reach = (reachValue + delta).coerceAtLeast(MIN_EXTENT) }
        }
    }

    private fun colorOf(kind: DecalGuidePart): Color = when (kind) {
        DecalGuidePart.VOLUME -> VolumeColor
        DecalGuidePart.SOURCE -> SourceColor
        DecalGuidePart.DIRECTION -> DirectionColor
    }

    private const val MIN_EXTENT = 0.05f
    private val VolumeColor = Color(1f, 0.64f, 0.2f, 0.8f)
    private val SourceColor = Color(1f, 0.88f, 0.54f, 1f)
    private val DirectionColor = Color(0.5f, 0.83f, 1f, 1f)
}
