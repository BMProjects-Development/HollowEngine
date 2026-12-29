package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.renderer.GameRenderer
import org.joml.Matrix3f
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.models.internal.*
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderVariants
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxGlow
import ru.hollowhorizon.hollowengine.client.utils.InstancingEntityInfo
import ru.hollowhorizon.hollowengine.client.utils.instancingBackend
import ru.hollowhorizon.hollowengine.client.utils.instancingEntityInfo
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.utils.shouldOverrideShaders
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.fabric.internal.IrisHelper
import java.util.IdentityHashMap

/** The entity frame may be gone by the time the view flushes translucent geometry. */
class MeshPose internal constructor(surface: MeshSurface) {
    val primitive = surface.primitive
    val weights = surface.morphWeights.let { if (it.isEmpty()) it else it.copyOf() }

    // SkinPose transposes the joint matrices for the GPU. Preserve their row order in the snapshot.
    val joints = if (!primitive.hasSkinning) null else {
        val matrices = surface.skinMatrices()
        val data = FloatArray(matrices.size * 16)
        var i = 0
        for (m in matrices) {
            data[i++] = m.m00; data[i++] = m.m01; data[i++] = m.m02; data[i++] = m.m03
            data[i++] = m.m10; data[i++] = m.m11; data[i++] = m.m12; data[i++] = m.m13
            data[i++] = m.m20; data[i++] = m.m21; data[i++] = m.m22; data[i++] = m.m23
            data[i++] = m.m30; data[i++] = m.m31; data[i++] = m.m32; data[i++] = m.m33
        }
        data
    }
}

internal class ModelDraw(
    val primitive: Primitive,
    val material: PbrMaterial,
    val modelView: Matrix4f,
    val normal: Matrix3f,
    val light: Int,
    val overlay: Int,
    val entity: InstancingEntityInfo,
    val pose: MeshPose?,
)

/** Positive depth along the camera's forward axis, measured at the primitive's local bounds center. */
internal fun modelDepth(transform: Matrix4fc, center: Vec3f): Float =
    -(transform.m02() * center.x + transform.m12() * center.y + transform.m22() * center.z + transform.m32())

/** Preserve depth order across both backends. Equal keys can batch only within a contiguous run. */
internal inline fun <T, K> drawBackToFront(
    items: MutableList<T>, crossinline depth: (T) -> Float, key: (T) -> K, draw: (K, List<T>) -> Unit,
) {
    items.sortByDescending { depth(it) }
    var start = 0
    while (start < items.size) {
        val group = key(items[start])
        var end = start + 1
        while (end < items.size && key(items[end]) == group) end++
        draw(group, items.subList(start, end))
        start = end
    }
}

/** Per-view queue. A preview uses the same ordering and flushes before its render target is released. */
internal class ModelDrawQueue(internal val localShadow: Boolean = false) {
    private sealed interface Layer {
        val depth: Float
        val material: PbrMaterial
        val key: StaticBatchKey?
    }

    private class Instanced(
        override val depth: Float, override val key: StaticBatchKey, val instance: StaticInstance,
    ) : Layer {
        override val material get() = key.material
    }

    private class Single(val draw: ModelDraw) : Layer {
        override val material get() = draw.material
        override val depth = modelDepth(draw.modelView, draw.primitive.localBounds?.center ?: Vec3f.ZERO)
        override val key: StaticBatchKey? get() = null
    }

    private val opaque = linkedMapOf<StaticBatchKey, MutableList<StaticInstance>>()
    private val standalone = arrayListOf<ModelDraw>()
    private val layers = arrayListOf<Layer>()
    private val poses = IdentityHashMap<MeshSurface, MeshPose>()
    private val deformations = DeformationBatch()
    private val streams = ArrayList<MeshInstanceStream>()
    private val retained = mutableSetOf<KeptSlots>()
    private val node = Matrix4f()
    private val transform = Matrix4f()
    val hasDraws get() = opaque.isNotEmpty() || standalone.isNotEmpty() || layers.isNotEmpty()

    fun readsDepth(): Boolean {
        var previous: String? = null
        fun reads(material: PbrMaterial): Boolean {
            val graph = material.surface.graph
            if (previous == graph) return false
            previous = graph
            return ShaderMaterials.inspect(graph)?.inputs?.contains(ShaderInput.SCENE_DEPTH) == true
        }
        return anyOpaqueMaterial(::reads) || layers.any { reads(it.material) }
    }

    fun anyOpaqueMaterial(accept: (PbrMaterial) -> Boolean): Boolean =
        opaque.keys.any { accept(it.material) } || standalone.any { accept(it.material) }

    fun submit(instance: StaticInstance, slots: KeptSlots) {
        if (retained.add(slots)) slots.readers++
        if (!localShadow && instance.material.isTranslucent) {
            for (slot in instance.part.slots) if (instance.isDrawn(slot)) submitSlot(instance, slot)
        } else submitSlot(instance, null)
    }

    private fun submitSlot(instance: StaticInstance, selected: StaticSlot?) {
        val key = StaticBatchKey(instance.part, instance.material, selected)
        if (localShadow || !instance.material.isTranslucent) {
            opaque.getOrPut(key) { ArrayList() }.add(instance)
            return
        }
        submitLayer(key, instance)
    }

    private fun submitLayer(key: StaticBatchKey, instance: StaticInstance) {
        val slot = checkNotNull(key.slot)
        node.set(instance.slotMatrices, instance.matrixOffset(slot))
        instance.modelView.mul(node, transform)
        val depth = modelDepth(transform, slot.primitive.localBounds?.center ?: Vec3f.ZERO)
        layers += Instanced(depth, key, instance)
    }

    internal fun submitInstances(
        surface: MeshSurface, stream: MeshInstanceStream, params: ModelRenderParams, clip: Matrix4fc? = null,
    ) {
        val material = surface.material.forDraw(params.opacity, params.wireframe)
        val current = RenderSystem.getModelViewMatrix()
        val view = Matrix4f(current).mul(stream.placement)
        val normal = normalMatrixOf(stream.placement)
        val viewNormal = normalMatrixOf(current)
        val source = surface.sharedSlot
        val part: StaticPart
        val slot: StaticSlot
        if (source != null) {
            val geometry = checkNotNull(source.model.staticGeometry)
            slot = checkNotNull(geometry.slotOf(source.nodeIndex, surface.primitive))
            part = geometry.parts[slot.partIndex]
        } else {
            part = surface.primitive.standaloneRenderer().instancePart
            slot = part.slots.single()
        }
        val pose = if (surface.primitive.isDynamic) poses.getOrPut(surface) { MeshPose(surface) } else null
        val drawn = booleanArrayOf(true)
        val info = instancingEntityInfo
        val key = StaticBatchKey(part, material, slot, pose)
        val bounds = if (clip == null || surface.primitive.isDynamic || material.surface.graph in ShaderMaterials.displaced) null
            else surface.primitive.localBounds
        val projected = if (bounds == null) null else Matrix4f(clip).mul(view)
        var group: MutableList<StaticInstance>? = null
        val ordered = !localShadow && material.isTranslucent
        var reading = false
        for (index in 0 until stream.count) {
            if (bounds != null && projected != null) {
                transform.set(projected).mul(node.set(stream.transforms, index * StaticInstance.MATRIX_FLOATS))
                val a = bounds.min
                val b = bounds.max
                if (!transform.testAab(a.x, a.y, a.z, b.x, b.y, b.z)) continue
            }
            if (!reading) {
                stream.readers++
                streams += stream
                if (!ordered) group = opaque.getOrPut(key) { if (clip == null) ArrayList(stream.count) else ArrayList() }
                reading = true
            }
            val instance = StaticInstance(part, material, view, normal, viewNormal, stream.transforms, drawn,
                params.overlay, material.packedLight(stream.lights[index]), info, slot.local, stream, index)
            if (group == null) submitLayer(key, instance) else group.add(instance)
        }
    }

    fun submit(surface: MeshSurface, sceneToView: Matrix4fc, light: Int, params: ModelRenderParams) {
        val material = surface.material.forDraw(params.opacity, params.wireframe)
        val currentView = RenderSystem.getModelViewMatrix()
        val model = surface.matrix.copyTo(node)
        val modelView = Matrix4f(currentView).mul(sceneToView)
        val modelNormal = normalMatrixOf(sceneToView)
        surface.sharedSlot?.let { source ->
            val geometry = checkNotNull(source.model.staticGeometry)
            val slot = checkNotNull(geometry.slotOf(source.nodeIndex, surface.primitive))
            val matrix = FloatArray(StaticInstance.MATRIX_FLOATS)
            model.get(matrix)
            submitSlot(StaticInstance(
                geometry.parts[slot.partIndex], material, modelView, modelNormal, normalMatrixOf(currentView),
                matrix, booleanArrayOf(true), params.overlay, material.packedLight(light), instancingEntityInfo, slot.local,
            ), slot)
            return
        }
        modelView.mul(model)
        modelNormal.mul(normalMatrixOf(model))
        val normal = if (!localShadow && (IrisHelper.isShadowRendering() || shouldOverrideShaders())) {
            normalMatrixOf(currentView).mul(modelNormal)
        } else modelNormal
        val pose = if (surface.primitive.isDynamic) poses.getOrPut(surface) { MeshPose(surface) } else null
        val draw = ModelDraw(surface.primitive, material, modelView, normal, light, params.overlay, instancingEntityInfo, pose)
        if (!localShadow && material.isTranslucent) layers += Single(draw) else standalone += draw
    }

    fun flush() {
        if (!hasDraws) return
        try {
            if (localShadow) {
                drawOpaque()
                return
            }
            val view = WorldViews.current
            val emits = if (view.inLevel && view.batches === this && !shouldOverrideShaders() && !IrisHelper.isShadowRendering())
                ShaderVariants.vanillaEmission else null
            if (emits != null && (anyOpaqueMaterial(emits) || layers.any { emits(it.material) })) {
                VfxGlow.collectModels(::drawBatches)
            } else drawBatches()
        } finally {
            releaseDraws()
            if (!localShadow) clearPoses()
        }
    }

    private fun drawOpaque() {
        if (opaque.isNotEmpty()) drawInstances(opaque.toList(), false)
        drawStandalone(standalone, translucent = false)
    }

    private fun drawBatches() {
        withModelRenderState {
            drawOpaque()
            if (layers.isEmpty()) return@withModelRenderState
            val groups = arrayListOf<Pair<StaticBatchKey, List<StaticInstance>>>()
            fun drawStatic() {
                if (groups.isEmpty()) return
                drawInstances(groups, true)
                groups.clear()
            }
            drawBackToFront(layers, Layer::depth, Layer::key) { key, run ->
                if (key == null) {
                    drawStatic()
                    drawStandalone(run.map { (it as Single).draw }, translucent = true)
                } else {
                    groups += key to run.map { (it as Instanced).instance }
                }
            }
            drawStatic()
        }
    }

    private fun drawInstances(groups: List<Pair<StaticBatchKey, List<StaticInstance>>>, translucent: Boolean) {
        var start = 0
        while (start < groups.size) {
            var end = start
            while (end < groups.size && deformations.include(groups[end].first.pose)) end++
            deformations.prepare()
            val backend = if (localShadow) LocalShadowBackend else instancingBackend
            backend.draw(groups.subList(start, end), translucent)
            start = end
        }
    }

    private fun drawStandalone(draws: List<ModelDraw>, translucent: Boolean) {
        if (draws.isEmpty()) return
        val state = if (translucent) translucentShaderState() else opaqueShaderState()
        var start = 0
        while (start < draws.size) {
            val first = draws[start].material
            val shader = ShaderVariants.model(first, localShadow)?.single?.shader ?: when {
                localShadow -> LocalShadowBackend.fallbackShader(translucent)
                translucent && shouldOverrideShaders() && !IrisHelper.isShadowRendering() ->
                    GameRenderer.getRendertypeEntityTranslucentShader() ?: SHADER
                else -> SHADER
            }
            var end = start
            while (end < draws.size) {
                val draw = draws[end]
                if (draw.material.surface.graph != first.surface.graph || !deformations.include(draw.pose)) break
                end++
            }
            deformations.prepare()
            drawWithShader(shader, state) {
                for (i in start until end) {
                    val draw = draws[i]
                    draw.primitive.standaloneRenderer().draw(draw)
                }
            }
            start = end
        }
    }

    private fun releaseDraws() {
        for (stream in streams) stream.readers--
        streams.clear()
        for (slots in retained) slots.readers--
        retained.clear()
        opaque.clear()
        standalone.clear()
        layers.clear()
    }

    /** One skin/morph snapshot survives all six faces and all lights of the same view. */
    private fun clearPoses() {
        poses.clear()
        deformations.clear()
    }

    fun clear() {
        releaseDraws()
        clearPoses()
    }
}

/** A dynamic primitive owns one transform feedback destination shared by all instances of its model. */
internal class DeformationBatch {
    private val pending = IdentityHashMap<Primitive, MeshPose>()
    private val prepared = IdentityHashMap<Primitive, MeshPose>()

    fun include(pose: MeshPose?): Boolean {
        if (pose == null) return true
        val current = pending.putIfAbsent(pose.primitive, pose)
        return current == null || current === pose
    }

    fun consume(deform: (MeshPose) -> Unit) {
        for ((primitive, pose) in pending) {
            if (prepared[primitive] !== pose) {
                deform(pose)
                prepared[primitive] = pose
            }
        }
        pending.clear()
    }

    fun prepare() {
        if (pending.isEmpty()) return
        val active = GlStateManager._getActiveTexture()
        try {
            consume { it.primitive.standaloneRenderer().deform(it) }
        } finally {
            GL33.glBindBuffer(GL33.GL_TEXTURE_BUFFER, 0)
            GL33.glDisable(GL33.GL_RASTERIZER_DISCARD)
            GL33.glActiveTexture(active)
        }
    }

    fun clear() {
        pending.clear()
        prepared.clear()
    }
}
