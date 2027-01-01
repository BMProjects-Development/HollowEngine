package ru.hollowhorizon.hollowengine.client.render.volumetric

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector2f
import org.joml.Vector3f
import org.joml.Vector4f
import org.joml.Vector4fc
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshPose
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticPart
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticSlot
import ru.hollowhorizon.hollowengine.client.render.RenderView
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.scalar
import ru.hollowhorizon.hollowengine.client.render.volumetric.geometry.posedBounds
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.common.config.*
import ru.hollowhorizon.hollowengine.common.models.*
import kotlin.math.*

internal class MeshFieldSource(
    val primitive: Primitive, val pose: MeshPose?, val part: StaticPart?, val slot: StaticSlot?,
    val displacement: PbrMaterial?, val uvWindow: Vector4fc?,
)

internal enum class VolumeShape { BOX, SPHERE, CYLINDER, PLANE, FIELD, LIGHT, SEGMENT }

private val FULL_WINDOW: Vector4fc = Vector4f(0f, 0f, 1f, 1f)

/** A part in view space. Parts in the same union retain one contribution at overlapping joints. */
internal class VolumePart(
    val material: PbrMaterial,
    val shape: VolumeShape,
    val matrix: Matrix4f,
    val field: MeshFieldSource? = null,
    val parameters: Vector4f = Vector4f(),
    val startColor: Vector4f = material.color.run { Vector4f(r, g, b, a) },
    val endColor: Vector4f = startColor,
    val path: Vector4f = Vector4f(),
    val ribbonV: Vector2f? = null,
    val beam: Int = -1,
    val uvWindow: Vector4fc = FULL_WINDOW,
) {
    val shell = thickness(material)
    val inverse = Matrix4f(matrix).invertAffine()
    val scale = Vector3f(matrix.getColumn(0, Vector3f()).length(), matrix.getColumn(1, Vector3f()).length(),
        matrix.getColumn(2, Vector3f()).length())
    lateinit var bounds: FroxelBounds
    var baked: BakedVolume? = null
    var lightBox: LightBox? = null
        private set

    fun project(grid: FroxelGrid): Boolean {
        if (!inverse.isFinite || !matrix.isFinite || !shell.isFinite() || shell < 0f) return false
        if ((shape == VolumeShape.PLANE || shape == VolumeShape.CYLINDER && parameters.x == 0f) && shell == 0f) return false
        val lo = Vector3f(-0.5f)
        val hi = Vector3f(0.5f)
        when (shape) {
            VolumeShape.FIELD -> {
                val mesh = checkNotNull(field)
                if (shell == 0f && !mesh.primitive.isClosed) {
                    ShaderMaterials.warn(material.surface.graph, "Interior requires a closed mesh. Use Shell for open surfaces.")
                    return false
                }
                val box = if (mesh.pose != null) mesh.pose.posedBounds() else mesh.primitive.localBounds
                if (box != null) {
                    lo.set(box.min.x, box.min.y, box.min.z)
                    hi.set(box.max.x, box.max.y, box.max.z)
                }
                if (box == null || mesh.displacement != null) {
                    lightBox = LightBox(lo, hi, shell)
                    bounds = grid.coverView()
                    return true
                }
            }
            VolumeShape.PLANE -> { lo.z = 0f; hi.z = 0f }
            VolumeShape.LIGHT -> {
                val r = parameters.x
                lo.set(-r)
                hi.set(r)
                if (parameters.y >= 0f) {
                    hi.z = 0f
                    val radius = r * sqrt(max(0f, 1f - parameters.y * parameters.y))
                    lo.x = -radius; lo.y = -radius
                    hi.x = radius; hi.y = radius
                }
            }
            VolumeShape.SEGMENT -> {
                val r = max(parameters.x, parameters.y)
                lo.set(-r)
                hi.set(r, r, r + parameters.z)
            }
            else -> Unit
        }
        bounds = grid.project(matrix, lo, hi, shell) ?: return false
        if (beam < 0) lightBox = LightBox(lo, hi, shell)
        return true
    }

    private fun thickness(value: PbrMaterial): Float {
        val graph = ShaderMaterials.read(value.surface.graph) ?: return 0f
        if (graph.volumeMode != VolumeMode.SHELL) return 0f
        return when (val input = graph.volumeThickness) {
            is ShaderScalar.Literal -> input.value
            is ShaderScalar.Property -> value.scalar(input.property)
            else -> 0f
        }.takeIf { it > 0f } ?: -1f
    }
}

internal object VolumeMeshes {
    private fun frame(view: RenderView) =
        if (view.isShadow || HollowEngineConfig.volumeQuality == VolumeQuality.OFF) null else WorldViews.current.sceneLights

    fun accepts(view: RenderView) = frame(view) != null

    fun submit(
        view: RenderView, material: PbrMaterial, group: Any, primitive: Primitive, pose: MeshPose?,
        part: StaticPart?, slot: StaticSlot?, transform: Matrix4fc, geometry: MeshGeometry? = null,
        displacement: PbrMaterial? = null, uvWindow: Vector4fc? = null,
    ) {
        val frame = frame(view) ?: return
        val shape = if (displacement != null) VolumeShape.FIELD else when (geometry?.id) {
            BuiltInMeshIds.CUBE -> VolumeShape.BOX
            BuiltInMeshIds.PLANE -> VolumeShape.PLANE
            BuiltInMeshIds.SPHERE -> VolumeShape.SPHERE
            BuiltInMeshIds.CYLINDER -> VolumeShape.CYLINDER
            else -> VolumeShape.FIELD
        }
        val modelView = Matrix4f(if (frame.studio) view.modelView else frame.viewMatrix).mul(transform)
        val window = uvWindow?.let(::Vector4f)
        val field = if (shape == VolumeShape.FIELD) MeshFieldSource(primitive, pose, part, slot, displacement, window) else null
        frame.buffers.volumes.enqueue(group, VolumePart(material, shape, modelView, field,
            parameters = Vector4f(if (geometry?.caps == true) 1f else 0f, 0f, 0f, 0f),
            uvWindow = window ?: FULL_WINDOW))
    }
}
