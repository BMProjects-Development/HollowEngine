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
import ru.hollowhorizon.hollowengine.client.render.RenderView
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

    internal val deformationBounds by lazy(LazyThreadSafetyMode.NONE) {
        primitive.deformationBounds?.evaluate(weights, joints)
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

    private class OpaqueRun(val ordered: Boolean = false, val key: StaticBatchKey? = null) {
        val groups = linkedMapOf<StaticBatchKey, MutableList<StaticInstance>>()
        val standalone = arrayListOf<ModelDraw>()
    }

    private val opaque = arrayListOf(arrayListOf(OpaqueRun()))
    private var layered = false

    /** A surface without depth testing or writes must stay between the draws that surround it. */
    private fun opaqueRun(pass: Int, material: PbrMaterial, key: StaticBatchKey? = null): OpaqueRun {
        while (opaque.size <= pass) opaque.add(arrayListOf())
        val runs = opaque[pass]
        val ordered = !localShadow && (!material.depthTest || !material.depthWrite)
        val last = runs.lastOrNull()
        if (last != null && last.ordered == ordered && (!ordered || last.key == key)) return last
        return OpaqueRun(ordered, key).also { runs.add(it) }
    }

    private inline fun opaqueGroup(key: StaticBatchKey, create: () -> MutableList<StaticInstance>) =
        opaqueRun(key.pass, key.material, key).groups.getOrPut(key, create)

    private val layers = arrayListOf<Layer>()
    private val poses = IdentityHashMap<MeshSurface, MeshPose>()
    private val deformations = DeformationBatch()
    private val streams = ArrayList<MeshInstanceStream>()
    private val retained = mutableSetOf<KeptSlots>()
    private val node = Matrix4f()
    private val transform = Matrix4f()
    val hasDraws get() = opaque.any { runs -> runs.any { it.groups.isNotEmpty() || it.standalone.isNotEmpty() } } || layers.isNotEmpty()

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

    fun anyOpaqueMaterial(accept: (PbrMaterial) -> Boolean): Boolean {
        for (runs in opaque) for (run in runs) {
            if (run.groups.keys.any { accept(it.material) } || run.standalone.any { accept(it.material) }) return true
        }
        return layered && layers.any { !it.material.isTranslucent && accept(it.material) }
    }

    fun submit(instance: StaticInstance, slots: KeptSlots) {
        if (retained.add(slots)) slots.readers++
        if (!localShadow && instance.material.isTranslucent) {
            for (slot in instance.part.slots) if (instance.isDrawn(slot)) submitSlot(instance, slot)
        } else submitSlot(instance, null)
    }

    private fun submitSlot(
        instance: StaticInstance, selected: StaticSlot?, pass: Int = 0,
        ordered: Boolean = !localShadow && instance.material.isTranslucent,
    ) {
        if (pass > 0) layered = true
        val key = StaticBatchKey(instance.part, instance.material, selected, pass = pass)
        if (ordered) submitLayer(key, instance)
        else opaqueGroup(key) { ArrayList() }.add(instance)
    }

    private fun submitLayer(key: StaticBatchKey, instance: StaticInstance) {
        val slot = checkNotNull(key.slot)
        node.set(instance.slotMatrices, instance.matrixOffset(slot))
        instance.modelView.mul(node, transform)
        val depth = modelDepth(transform, slot.primitive.localBounds?.center ?: Vec3f.ZERO)
        layers += Instanced(depth, key, instance)
    }

    private inline fun MeshSurface.withInstanceSlot(submit: (StaticPart, StaticSlot) -> Unit) {
        val source = sharedSlot
        if (source == null) {
            val part = primitive.instancePart
            submit(part, part.slots.single())
            return
        }
        val geometry = checkNotNull(source.model.staticGeometry)
        val slot = checkNotNull(geometry.slotOf(source.nodeIndex, primitive))
        submit(geometry.parts[slot.partIndex], slot)
    }

    internal fun submitInstances(
        surface: MeshSurface, stream: MeshInstanceStream, params: ModelRenderParams, renderView: RenderView, cull: Boolean,
        currentView: Matrix4fc = RenderSystem.getModelViewMatrix(), info: InstancingEntityInfo = instancingEntityInfo,
    ) = surface.withInstanceSlot { part, slot ->
        val view = Matrix4f(currentView).mul(stream.placement)
        val normal = normalMatrixOf(stream.placement)
        val viewNormal = normalMatrixOf(currentView)
        val pose = if (surface.primitive.isDynamic) poses.getOrPut(surface) { MeshPose(surface) } else null
        val drawn = booleanArrayOf(true)
        val clip = if (cull) renderView.projection else null
        surface.submitPasses(renderView, params, stream.placement, pose, part, slot, stream) { pass, material, ordered ->
            val key = StaticBatchKey(part, material, slot, pose, pass)
            submitStream(key, stream, params, clip, ordered, view, normal, viewNormal, drawn, info)
        }
    }

    private fun submitStream(
        key: StaticBatchKey, stream: MeshInstanceStream, params: ModelRenderParams, clip: Matrix4fc?, ordered: Boolean,
        view: Matrix4f, normal: Matrix3f, viewNormal: Matrix3f, drawn: BooleanArray, info: InstancingEntityInfo,
    ) {
        val slot = checkNotNull(key.slot)
        val material = key.material
        val primitive = slot.primitive
        val bounds = if (clip == null || primitive.isDynamic || material.hasVertexOffset) null else primitive.localBounds
        val projected = if (bounds == null) null else Matrix4f(clip).mul(view)
        var group: MutableList<StaticInstance>? = null
        var reading = false
        for (index in 0 until stream.count) {
            if (bounds != null && projected != null) {
                transform.set(projected).mul(node.set(stream.transforms, index * StaticInstance.MATRIX_FLOATS))
                val a = bounds.min
                val b = bounds.max
                if (!transform.testAab(a.x, a.y, a.z, b.x, b.y, b.z)) continue
            }
            if (!reading) {
                if (key.pass > 0) layered = true
                stream.readers++
                streams += stream
                if (!ordered) group = opaqueGroup(key) { if (clip == null) ArrayList(stream.count) else ArrayList() }
                reading = true
            }
            val instance = StaticInstance(key.part, material, view, normal, viewNormal, stream.transforms, drawn,
                params.overlay, material.packedLight(stream.lights[index]), info, slot.local, stream, index)
            if (group == null) submitLayer(key, instance) else group.add(instance)
        }
    }

    fun submit(
        surface: MeshSurface, sceneToView: Matrix4fc, light: Int, params: ModelRenderParams, view: RenderView,
        boundsVisible: Boolean, currentView: Matrix4fc = RenderSystem.getModelViewMatrix(), info: InstancingEntityInfo = instancingEntityInfo,
    ) {
        if ((view.isShadow || !boundsVisible) && !surface.hasPassFor(view, boundsVisible)) return
        val model = surface.matrix.copyTo(node)
        val modelView = Matrix4f(currentView).mul(sceneToView)
        val modelNormal = normalMatrixOf(sceneToView)
        if (!surface.primitive.isDynamic && (surface.sharedSlot != null || surface.geometry != null)) {
            val matrix = FloatArray(StaticInstance.MATRIX_FLOATS)
            model.get(matrix)
            val viewNormal = normalMatrixOf(currentView)
            val drawn = booleanArrayOf(true)
            surface.withInstanceSlot { part, slot ->
                surface.submitPasses(view, params, sceneToView, null, part, slot, boundsVisible = boundsVisible) { pass, material, ordered ->
                    submitSlot(StaticInstance(
                        part, material, modelView, modelNormal, viewNormal,
                        matrix, drawn, params.overlay, material.packedLight(light), info, slot.local,
                    ), slot, pass, ordered)
                }
            }
            return
        }
        modelView.mul(model)
        modelNormal.mul(normalMatrixOf(model))
        val normal = if (!localShadow && (IrisHelper.isShadowRendering() || shouldOverrideShaders())) {
            normalMatrixOf(currentView).mul(modelNormal)
        } else modelNormal
        val pose = if (surface.primitive.isDynamic) poses.getOrPut(surface) { MeshPose(surface) } else null
        surface.submitPasses(view, params, sceneToView, pose, boundsVisible = boundsVisible) { pass, material, ordered ->
            if (pass > 0) layered = true
            val draw = ModelDraw(surface.primitive, material, modelView, normal, light, params.overlay, info, pose)
            if (ordered) layers += Single(draw) else opaqueRun(pass, material).standalone += draw
        }
    }

    fun flush() {
        if (!hasDraws) {
            if (!localShadow) clearPoses()
            return
        }
        try {
            if (localShadow) {
                forEachBatch(::drawInstances, ::drawStandalone)
                return
            }
            val view = WorldViews.current
            val emits = if (view.inLevel && view.batches === this && !shouldOverrideShaders() && !IrisHelper.isShadowRendering())
                ShaderVariants.vanillaEmission else null
            withLayerState(layered) {
                if (emits != null && (anyOpaqueMaterial(emits) || layers.any { emits(it.material) })) {
                    VfxGlow.collectModels(::drawBatches)
                } else drawBatches()
            }
        } finally {
            releaseDraws()
            if (!localShadow) clearPoses()
        }
    }

    private fun drawBatches() = withModelRenderState {
        forEachBatch(::drawInstances, ::drawStandalone)
    }

    /** Visit runs in submission order for the backend. The instance lists are borrowed until the callback returns. */
    internal fun forEachBatch(
        drawInstances: (List<Pair<StaticBatchKey, List<StaticInstance>>>, Boolean) -> Unit,
        drawStandalone: (List<ModelDraw>) -> Unit,
    ) {
        for (runs in opaque) for (run in runs) {
            if (run.groups.isNotEmpty()) drawInstances(run.groups.toList(), false)
            if (run.standalone.isNotEmpty()) drawStandalone(run.standalone)
        }
        if (layers.isEmpty()) return
        val groups = arrayListOf<Pair<StaticBatchKey, List<StaticInstance>>>()
        fun drawStatic() {
            if (groups.isEmpty()) return
            drawInstances(groups, groups.first().first.material.isTranslucent)
            groups.clear()
        }
        drawBackToFront(layers, Layer::depth, Layer::key) { key, run ->
            if (key == null) {
                drawStatic()
                drawStandalone(run.map { (it as Single).draw })
            } else {
                if (groups.isNotEmpty() && groups.last().first.material.isTranslucent != key.material.isTranslucent) drawStatic()
                groups += key to run.map { (it as Instanced).instance }
            }
        }
        drawStatic()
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

    private fun drawStandalone(draws: List<ModelDraw>) {
        if (draws.isEmpty()) return
        var start = 0
        while (start < draws.size) {
            val first = draws[start].material
            val translucent = !localShadow && first.isTranslucent
            val state = if (translucent) translucentShaderState() else opaqueShaderState()
            val shader = ShaderVariants.model(first, localShadow)?.single?.shader ?: when {
                localShadow -> LocalShadowBackend.fallbackShader(translucent)
                translucent && shouldOverrideShaders() && !IrisHelper.isShadowRendering() ->
                    GameRenderer.getRendertypeEntityTranslucentShader() ?: SHADER
                else -> SHADER
            }
            var end = start
            while (end < draws.size) {
                val draw = draws[end]
                if (draw.material.surface.graph != first.surface.graph ||
                    !localShadow && draw.material.isTranslucent != translucent || !deformations.include(draw.pose)) break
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
        val runs = opaque.first()
        runs.first().groups.clear()
        runs.first().standalone.clear()
        if (runs.size > 1) runs.subList(1, runs.size).clear()
        if (opaque.size > 1) opaque.subList(1, opaque.size).clear()
        layered = false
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
