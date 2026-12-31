package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector4f
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.render.RenderView
import ru.hollowhorizon.hollowengine.client.render.volumetric.VolumeMeshes
import ru.hollowhorizon.hollowengine.client.shadergraph.ModelProperties
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.common.utils.Color

/** Once a surface needs depth sorting, all later surfaces on that primitive must follow it. */
internal inline fun MeshSurface.forEachPass(
    shadow: Boolean, opacity: Float, wireframe: Boolean,
    submit: (pass: Int, material: PbrMaterial, ordered: Boolean, displacement: PbrMaterial?) -> Unit,
) {
    var ordered = false
    var baseOffset: PbrMaterial? = null
    for (pass in 0..layerCount) {
        val source = materialAt(pass) ?: continue
        if (shadow && (!source.hasSurface || !source.castShadow)) continue
        if (!source.hasSurface && !source.hasVolume) continue
        val material = source.forDraw(opacity, wireframe)
        if (!shadow && material.hasSurface && material.isTranslucent) ordered = true
        if (pass == 0 && material.hasVertexOffset) baseOffset = material
        submit(pass, material, ordered, if (material.hasVertexOffset) material else baseOffset)
    }
}

private data class ParticleVolume(val group: Any, val emitter: Any, val index: Int)

internal fun PbrMaterial.drawsSurface(shadow: Boolean, boundsVisible: Boolean): Boolean =
    hasSurface && (!shadow || castShadow) && (boundsVisible || hasVertexOffset)

/** Avoid building a particle stream or a skin pose for a pass that cannot draw. */
internal fun MeshSurface.hasPassFor(view: RenderView, boundsVisible: Boolean = true): Boolean {
    for (pass in 0..layerCount) {
        val source = materialAt(pass) ?: continue
        if (source.drawsSurface(view.isShadow, boundsVisible)) return true
        if (source.hasVolume && VolumeMeshes.accepts(view)) return true
    }
    return false
}

/** The placement is camera relative. Keep the view matrix out of the volume's world transform. */
internal inline fun MeshSurface.submitPasses(
    view: RenderView, params: ModelRenderParams, placement: Matrix4fc, pose: MeshPose?,
    part: StaticPart? = null, slot: StaticSlot? = null, stream: MeshInstanceStream? = null,
    boundsVisible: Boolean = true,
    drawSurface: (pass: Int, material: PbrMaterial, ordered: Boolean) -> Unit,
) {
    forEachPass(view.isShadow, params.opacity, params.wireframe) { pass, material, ordered, offset ->
        if (material.hasVolume && VolumeMeshes.accepts(view)) {
            submitVolume(view, pass, material, offset, pose, part, slot, placement, stream)
        }
        if (material.drawsSurface(view.isShadow, boundsVisible)) drawSurface(pass, material, ordered)
    }
}

private fun MeshSurface.submitVolume(
    view: RenderView, pass: Int, material: PbrMaterial, displacement: PbrMaterial?, pose: MeshPose?,
    part: StaticPart?, slot: StaticSlot?, placement: Matrix4fc, stream: MeshInstanceStream? = null,
) {
    val group = volumeGroup(pass)
    if (stream == null) {
        val transform = Matrix4f(placement).mul(matrix.copyTo(Matrix4f()))
        VolumeMeshes.submit(view, material, group, primitive, pose, part, slot, transform, geometry, displacement)
        return
    }
    val local = Matrix4f()
    val shape = geometry
    for (index in 0 until stream.count) {
        val transform = Matrix4f(placement).mul(local.set(stream.transforms, index * StaticInstance.MATRIX_FLOATS))
        val key = ParticleVolume(group, stream.emitter ?: stream, index)
        val sampled = material.tinted(stream.colors, index * 4)
        val offset = if (displacement === material) sampled else displacement?.tinted(stream.colors, index * 4)
        val uv = if (stream.hasWindow(index)) {
            val at = index * 4
            Vector4f(stream.uv[at], stream.uv[at + 1], stream.uv[at + 2], stream.uv[at + 3])
        } else null
        VolumeMeshes.submit(view, sampled, key, primitive, pose, part, slot, transform, shape, offset, uv)
    }
}

private fun PbrMaterial.tinted(colors: FloatArray, at: Int): PbrMaterial {
    val tint = color.tintedBy(Color(colors[at], colors[at + 1], colors[at + 2], colors[at + 3]))
    if (color == tint) return this
    return copy(color = tint, surface = surface.copy(colors = surface.colors + (ModelProperties.TINT to tint)))
}
