package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import com.mojang.blaze3d.systems.RenderSystem
import org.lwjgl.opengl.GL33
import org.joml.Matrix3f
import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.packedLight
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.render.RenderView
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.utils.InstancingEntityInfo
import ru.hollowhorizon.hollowengine.client.utils.instancingBackend
import ru.hollowhorizon.hollowengine.client.utils.instancingEntityInfo
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f

/** What one instanced call draws: a part of a model's geometry in one material. */
data class StaticBatchKey(
    val part: StaticPart,
    val material: PbrMaterial,
    val slot: StaticSlot? = null,
    internal val pose: MeshPose? = null,
    internal val pass: Int = 0,
) {
    val slotCount: Int get() = if (slot == null) part.slots.size else 1
}

/**
 * One instance of a [StaticPart], captured while its model was drawn.
 *
 * [slotMatrices] hold the node matrix of each slot of the part, 16 floats each in column order, and [drawn] says
 * which slots this call draws: a hidden node, or one dressed in another material, is left to zero.
 */
class StaticInstance(
    val part: StaticPart,
    val material: PbrMaterial,
    val modelView: Matrix4f,
    val modelNormal: Matrix3f,
    val viewNormal: Matrix3f,
    val slotMatrices: FloatArray,
    val drawn: BooleanArray,
    val overlay: Int,
    val light: Int,
    val entityInfo: InstancingEntityInfo,
    private val firstSlot: Int = 0,
    internal val stream: MeshInstanceStream? = null,
    internal val index: Int = 0,
) {
    internal fun color(channel: Int): Float {
        val tint = material.color
        val base = when (channel) {
            0 -> tint.r
            1 -> tint.g
            2 -> tint.b
            else -> tint.a
        }
        return base * (stream?.colors?.get(index * 4 + channel) ?: 1f)
    }

    internal fun bindColor(location: Int) {
        GL33.glVertexAttrib4f(location, color(0), color(1), color(2), color(3))
    }

    internal fun isDrawn(slot: StaticSlot) = drawn[slot.local - firstSlot]
    internal fun matrixOffset(slot: StaticSlot?) = (index + (slot?.local ?: 0) - firstSlot) * MATRIX_FLOATS

    /** The normal matrix the slots' own normal matrices go under, for a shader laid out as [layout] says. */
    fun baseNormal(layout: InstancedShaderLayoutMode, into: Matrix3f): Matrix3f =
        composeBaseNormal(modelNormal, viewNormal, layout, into)

    /** The model-view and normal matrices of the slot at [local], for a shader laid out as [layout] says. */
    fun slotTransform(local: Int, layout: InstancedShaderLayoutMode, into: SlotTransform = SlotTransform()): SlotTransform =
        composeSlotTransform(modelView, modelNormal, viewNormal, slotMatrices, index + local - firstSlot, layout, into)

    companion object {
        const val MATRIX_FLOATS = 16
    }
}

/**
 * Puts the slot at [local] of [slotMatrices] under [modelView]. The normal matrix stays in the space of the model
 * for [InstancedShaderLayoutMode.FIXED] and is carried into the view for [InstancedShaderLayoutMode.RUNTIME].
 */
internal fun composeSlotTransform(
    modelView: Matrix4f,
    modelNormal: Matrix3f,
    viewNormal: Matrix3f,
    slotMatrices: FloatArray,
    local: Int,
    layout: InstancedShaderLayoutMode,
    into: SlotTransform,
): SlotTransform {
    into.slot.set(slotMatrices, local * StaticInstance.MATRIX_FLOATS)
    into.modelView.set(modelView).mul(into.slot)
    normalMatrixOf(into.slot, into.slotNormal)
    composeBaseNormal(modelNormal, viewNormal, layout, into.normal).mul(into.slotNormal)
    return into
}

private fun composeBaseNormal(modelNormal: Matrix3f, viewNormal: Matrix3f, layout: InstancedShaderLayoutMode, into: Matrix3f): Matrix3f =
    when (layout) {
        InstancedShaderLayoutMode.FIXED -> into.set(modelNormal)
        InstancedShaderLayoutMode.RUNTIME -> into.set(viewNormal).mul(modelNormal)
    }

/** Scratch matrices for [StaticInstance.slotTransform]. */
class SlotTransform {
    val modelView = Matrix4f()
    val normal = Matrix3f()
    internal val slot = Matrix4f()
    internal val slotNormal = Matrix3f()
}

/** How the shader takes the normal matrix: in the space of the model, or of the view as shader packs do. */
enum class InstancedShaderLayoutMode {
    FIXED,
    RUNTIME,
}

object InstanceBatchManager {
    internal val queue get() = WorldViews.current.batches

    fun canBatch(): Boolean = instancingBackend.canBatch()
    fun flush() = queue.flush()
    fun clear() = queue.clear()
}

class StaticSubmissions(geometry: StaticGeometry) {
    internal val byPart = Array(geometry.parts.size) { PartSubmissions(geometry.parts[it].slots.size) }
    internal val individualSlots = ArrayList<Int>()
    internal var poseVersion = Int.MIN_VALUE
    internal var appearanceVersion = Int.MIN_VALUE
    internal var catalog: Any? = null
    internal var externalMaterials = false
}

internal class KeptSlots(var material: PbrMaterial, slotCount: Int) {
    var readers = 0
    val drawn = BooleanArray(slotCount)
    val matrices = FloatArray(slotCount * StaticInstance.MATRIX_FLOATS)
}

/** Reuse matrix storage across material animation. A queued view keeps its snapshot until flush. */
internal class PartSubmissions(slotCount: Int) {
    val groups = ArrayList<KeptSlots>(1)
    private val owners = arrayOfNulls<KeptSlots>(slotCount)
    private val additional = HashMap<PbrMaterial, KeptSlots>()
    private var used = 0

    private fun acquire(material: PbrMaterial): KeptSlots {
        val index = used++
        val old = groups.getOrNull(index)
        if (old != null && old.readers == 0) {
            old.material = material
            return old
        }
        val next = KeptSlots(material, owners.size)
        if (old == null) groups.add(next) else groups[index] = next
        return next
    }

    private fun group(material: PbrMaterial): KeptSlots {
        if (used == 0) return acquire(material)
        val first = groups[0]
        if (first.material == material) return first
        return additional.getOrPut(material) { acquire(material) }
    }

    inline fun update(poseChanged: Boolean, materialAt: (Int) -> PbrMaterial?, matrixAt: (Int) -> Mat4f) {
        used = 0
        for (index in owners.indices) {
            val old = owners[index]
            val next = materialAt(index)?.let { group(it) }
            if (old === next && !poseChanged) continue
            val offset = index * StaticInstance.MATRIX_FLOATS
            if (old !== next && old != null && old.readers == 0) {
                old.drawn[index] = false
                old.matrices.fill(0f, offset, offset + StaticInstance.MATRIX_FLOATS)
            }
            if (next != null) {
                next.drawn[index] = true
                matrixAt(index).putColumns(next.matrices, offset)
            }
            owners[index] = next
        }
        additional.clear()
        while (groups.size > used) groups.removeAt(groups.lastIndex)
    }
}

internal fun submitStatic(
    geometry: StaticGeometry,
    meshes: Array<MeshSurface?>,
    kept: StaticSubmissions,
    poseVersion: Int,
    appearanceVersion: Int,
    sceneToView: Matrix4fc,
    light: Int,
    params: ModelRenderParams,
    queue: ModelDrawQueue,
    view: RenderView,
    frustum: ModelFrustum?,
) {
    val renderModelView = RenderSystem.getModelViewMatrix()
    val modelView = Matrix4f(renderModelView).mul(sceneToView)
    val modelNormal = normalMatrixOf(sceneToView)
    val viewNormal = normalMatrixOf(renderModelView)
    val entityInfo = instancingEntityInfo
    fun hand(part: StaticPart, slots: KeptSlots) {
        if (view.isShadow && !slots.material.castShadow) return
        if (frustum != null && !frustum.anyVisible(part, slots, sceneToView)) return
        val material = slots.material.forDraw(params.opacity, params.wireframe)
        val instance = StaticInstance(
            part, material, modelView, modelNormal, viewNormal, slots.matrices, slots.drawn,
            params.overlay, material.packedLight(light), entityInfo,
        )
        queue.submit(instance, slots)
    }

    val catalog = ShaderMaterials.programVersion
    val moved = kept.poseVersion != poseVersion
    val refresh = moved || kept.externalMaterials || kept.catalog !== catalog || kept.appearanceVersion != appearanceVersion
    if (refresh) {
        kept.externalMaterials = false
        kept.individualSlots.clear()
    }
    geometry.parts.forEachIndexed { index, part ->
        val batches = kept.byPart[index]
        if (refresh) batches.update(moved, materialAt = { local ->
            val mesh = meshes[part.slots[local].index]
            if (mesh == null || !mesh.isVisible) return@update null
            if (mesh.externalMaterial) kept.externalMaterials = true
            val base = mesh.material
            if (mesh.layerCount != 0 || base.hasVolume) {
                kept.individualSlots.add(part.slots[local].index)
                return@update null
            }
            base.takeIf { it.hasSurface }
        }, matrixAt = { local -> checkNotNull(meshes[part.slots[local].index]).matrix })
        for (i in batches.groups.indices) hand(part, batches.groups[i])
    }
    for (slot in kept.individualSlots) {
        val mesh = meshes[slot] ?: continue
        queue.submit(mesh, sceneToView, light, params, view, frustum?.boundsVisible(mesh, sceneToView) != false)
    }
    kept.catalog = catalog
    kept.poseVersion = poseVersion
    kept.appearanceVersion = appearanceVersion
}

private fun Mat4f.putColumns(into: FloatArray, at: Int) {
    into[at] = m00; into[at + 1] = m10; into[at + 2] = m20; into[at + 3] = m30
    into[at + 4] = m01; into[at + 5] = m11; into[at + 6] = m21; into[at + 7] = m31
    into[at + 8] = m02; into[at + 9] = m12; into[at + 10] = m22; into[at + 11] = m32
    into[at + 12] = m03; into[at + 13] = m13; into[at + 14] = m23; into[at + 15] = m33
}
