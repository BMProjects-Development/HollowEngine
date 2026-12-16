package ru.hollowhorizon.hollowengine.client.editor

import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxDrivenValue
import ru.hollowhorizon.hollowengine.client.vfx.VfxSpace
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.edited
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.*
import kotlin.math.*

/** Optional timeline-drive lookup implemented by timeline-aware [SceneGizmoHost]s. */
internal interface VfxDrivenLookup {
    fun driven(node: SceneObject, componentId: UUID, fieldPath: String): VfxDrivenValue?
}

/**
 * Built-in [ComponentGizmoProvider] for [VfxEmitterSpec]: draws the emission shape wireframe
 * and adds interactive handles for radius, cone angle, box extents, and line endpoint.
 */
internal object VfxEmitterGizmoProvider : ComponentGizmoProvider<VfxEmitterSpec> {
    override fun build(
        gizmo: GizmoBuilder,
        host: SceneGizmoHost,
        node: SceneObject,
        componentId: UUID,
        component: VfxEmitterSpec,
    ) {
        val nodeMatrix = MutableMat4f()
        VfxSpace.extractScenePose(host.poseOf(node), component, nodeMatrix, host.sceneToWorld)
        val driven = host as? VfxDrivenLookup

        fun current(fieldPath: String, channel: Int, value: VfxValue, fallback: Float): Float {
            val keyed = driven?.driven(node, componentId, fieldPath)?.takeIf { it.drives(channel) }
            return keyed?.value(channel) ?: value.constantOr(fallback)
        }

        fun editable(value: VfxValue): Boolean = value is VfxValue.Const

        fun worldPoint(x: Float, y: Float, z: Float): Vec3 {
            val out = nodeMatrix.transform(Vec3f(x, y, z), 1f, MutableVec3f())
            return Vec3(out.x.toDouble(), out.y.toDouble(), out.z.toDouble())
        }

        fun worldDir(x: Float, y: Float, z: Float): Vec3 {
            val out = nodeMatrix.transform(Vec3f(x, y, z), 0f, MutableVec3f())
            return Vec3(out.x.toDouble(), out.y.toDouble(), out.z.toDouble())
        }

        fun circleInPlane(radius: Float, plane: Int, height: Float, color: UiColor) {
            val center = when (plane) {
                PLANE_XZ -> worldPoint(0f, height, 0f)
                PLANE_XY -> worldPoint(0f, 0f, height)
                else -> worldPoint(height, 0f, 0f)
            }
            val (u, v) = when (plane) {
                PLANE_XZ -> worldDir(1f, 0f, 0f) to worldDir(0f, 0f, 1f)
                PLANE_XY -> worldDir(1f, 0f, 0f) to worldDir(0f, 1f, 0f)
                else -> worldDir(0f, 1f, 0f) to worldDir(0f, 0f, 1f)
            }
            gizmo.circle(center, u, v, radius.toDouble(), color)
        }

        fun editShapeHandle(
            handleId: String,
            localPos: Vec3f,
            localAxis: Vec3f,
            color: UiColor,
            readout: (Float) -> Float,
            mutate: (VfxEmitterSpec, Float) -> VfxShape,
        ) {
            gizmo.axisHandle(
                id = "vfx:$componentId:$handleId",
                origin = worldPoint(localPos.x, localPos.y, localPos.z),
                axis = worldDir(localAxis.x, localAxis.y, localAxis.z),
                color = color,
                onBegin = host::beginEdit,
                onDrag = { delta ->
                    val next = component.edited { shape = mutate(component, delta) }
                    host.editComponent(node, componentId, next, mergeKey = "vfx-shape:$componentId:$handleId")
                },
                onCancel = {
                    host.restoreEdit {
                        host.editComponent(node, componentId, component, mergeKey = "vfx-shape:$componentId:$handleId")
                    }
                },
                onEnd = host::endEdit,
                readout = { delta -> formatGizmoNumber(readout(delta).toDouble()) },
            )
        }

        val shape = component.shape
        val radius = current("shape.radius", 0, shape.radius, 0.5f)
        val thickness = current("shape.thickness", 0, shape.thickness, 1f)
        val radiusEditable = editable(shape.radius)

        fun radiusHandle() {
            if (!radiusEditable) return
            editShapeHandle(
                handleId = "radius",
                localPos = Vec3f(radius, 0f, 0f),
                localAxis = Vec3f.X_AXIS,
                color = HandleColor,
                readout = { (radius + it).coerceAtLeast(0f) },
            ) { currentSpec, delta ->
                currentSpec.shape.copy(radius = VfxValue.Const((radius + delta).coerceAtLeast(0f)))
            }
        }

        when (shape.kind) {
            VfxShapeKind.POINT, VfxShapeKind.MODEL -> {
                val size = 0.08f
                gizmo.segment(worldPoint(-size, 0f, 0f), worldPoint(size, 0f, 0f), ShapeColor)
                gizmo.segment(worldPoint(0f, -size, 0f), worldPoint(0f, size, 0f), ShapeColor)
                gizmo.segment(worldPoint(0f, 0f, -size), worldPoint(0f, 0f, size), ShapeColor)
            }

            VfxShapeKind.SPHERE -> {
                circleInPlane(radius, PLANE_XZ, 0f, ShapeColor)
                circleInPlane(radius, PLANE_XY, 0f, ShapeColor)
                circleInPlane(radius, PLANE_YZ, 0f, ShapeColor)
                if (thickness < 1f) circleInPlane(radius * (1f - thickness), PLANE_XZ, 0f, ShapeFaint)
                radiusHandle()
            }

            VfxShapeKind.DISC -> {
                circleInPlane(radius, PLANE_XZ, 0f, ShapeColor)
                if (thickness < 1f) circleInPlane(radius * (1f - thickness), PLANE_XZ, 0f, ShapeFaint)
                radiusHandle()
            }

            VfxShapeKind.CONE -> {
                val angle = current("shape.angle", 0, shape.angle, 25f).coerceIn(0f, 89f)
                val top = radius + tan(Math.toRadians(angle.toDouble())).toFloat() * CONE_PREVIEW_HEIGHT
                circleInPlane(radius, PLANE_XZ, 0f, ShapeColor)
                circleInPlane(top, PLANE_XZ, CONE_PREVIEW_HEIGHT, ShapeFaint)
                for (index in 0 until 4) {
                    val around = index * (PI / 2.0)
                    val c = cos(around).toFloat()
                    val s = sin(around).toFloat()
                    gizmo.segment(
                        worldPoint(c * radius, 0f, s * radius),
                        worldPoint(c * top, CONE_PREVIEW_HEIGHT, s * top),
                        ShapeFaint,
                    )
                }
                radiusHandle()
                if (editable(shape.angle)) {
                    fun degreesFor(delta: Float): Float {
                        val spread = ((top + delta - radius) / CONE_PREVIEW_HEIGHT).coerceAtLeast(0f)
                        return Math.toDegrees(atan(spread).toDouble()).toFloat().coerceIn(0f, 89f)
                    }
                    editShapeHandle(
                        handleId = "angle",
                        localPos = Vec3f(top, CONE_PREVIEW_HEIGHT, 0f),
                        localAxis = Vec3f.X_AXIS,
                        color = AngleColor,
                        readout = ::degreesFor,
                    ) { currentSpec, delta ->
                        currentSpec.shape.copy(angle = VfxValue.Const(degreesFor(delta)))
                    }
                }
            }

            VfxShapeKind.BOX -> {
                val extents = shape.extents
                val x = current("shape.extents", 0, extents.x, 0.5f)
                val y = current("shape.extents", 1, extents.y, 0.5f)
                val z = current("shape.extents", 2, extents.z, 0.5f)
                gizmo.box(nodeMatrix, Vec3f(x, y, z), ShapeColor)
                if (editable(extents.x)) {
                    editShapeHandle(
                        handleId = "extent-x",
                        localPos = Vec3f(x, 0f, 0f),
                        localAxis = Vec3f.X_AXIS,
                        color = GizmoColors.AXIS_X,
                        readout = { (x + it).coerceAtLeast(0f) },
                    ) { currentSpec, delta ->
                        currentSpec.shape.copy(
                            extents = currentSpec.shape.extents.copy(
                                x = VfxValue.Const(
                                    (x + delta).coerceAtLeast(
                                        0f
                                    )
                                )
                            )
                        )
                    }
                }
                if (editable(extents.y)) {
                    editShapeHandle(
                        handleId = "extent-y",
                        localPos = Vec3f(0f, y, 0f),
                        localAxis = Vec3f.Y_AXIS,
                        color = GizmoColors.AXIS_Y,
                        readout = { (y + it).coerceAtLeast(0f) },
                    ) { currentSpec, delta ->
                        currentSpec.shape.copy(
                            extents = currentSpec.shape.extents.copy(
                                y = VfxValue.Const(
                                    (y + delta).coerceAtLeast(
                                        0f
                                    )
                                )
                            )
                        )
                    }
                }
                if (editable(extents.z)) {
                    editShapeHandle(
                        handleId = "extent-z",
                        localPos = Vec3f(0f, 0f, z),
                        localAxis = Vec3f.Z_AXIS,
                        color = GizmoColors.AXIS_Z,
                        readout = { (z + it).coerceAtLeast(0f) },
                    ) { currentSpec, delta ->
                        currentSpec.shape.copy(
                            extents = currentSpec.shape.extents.copy(
                                z = VfxValue.Const(
                                    (z + delta).coerceAtLeast(
                                        0f
                                    )
                                )
                            )
                        )
                    }
                }
            }

            VfxShapeKind.LINE -> {
                val extents = shape.extents
                val end = Vec3f(
                    current("shape.extents", 0, extents.x, 0.5f),
                    current("shape.extents", 1, extents.y, 0.5f),
                    current("shape.extents", 2, extents.z, 0.5f),
                )
                gizmo.segment(worldPoint(0f, 0f, 0f), worldPoint(end.x, end.y, end.z), ShapeColor)
                val length = end.length()
                val isLineEditable = editable(extents.x) && editable(extents.y) && editable(extents.z)
                if (isLineEditable && length > 1.0e-4f) {
                    val dir = Vec3f(end.x / length, end.y / length, end.z / length)
                    editShapeHandle(
                        handleId = "line-end",
                        localPos = end,
                        localAxis = dir,
                        color = HandleColor,
                        readout = { (length + it).coerceAtLeast(0f) },
                    ) { currentSpec, delta ->
                        val nextLength = (length + delta).coerceAtLeast(0f)
                        currentSpec.shape.copy(
                            extents = currentSpec.shape.extents.copy(
                                x = VfxValue.Const(dir.x * nextLength),
                                y = VfxValue.Const(dir.y * nextLength),
                                z = VfxValue.Const(dir.z * nextLength),
                            ),
                        )
                    }
                }
            }
        }
    }

    private const val PLANE_XZ = 0
    private const val PLANE_XY = 1
    private const val PLANE_YZ = 2
    private const val CONE_PREVIEW_HEIGHT = 1f

    private val ShapeColor = UiColor(0.98f, 0.78f, 0.35f, 0.9f)
    private val ShapeFaint = UiColor(0.98f, 0.78f, 0.35f, 0.45f)
    private val HandleColor = UiColor(1f, 0.9f, 0.55f, 1f)
    private val AngleColor = UiColor(0.75f, 0.55f, 1f, 1f)
}
