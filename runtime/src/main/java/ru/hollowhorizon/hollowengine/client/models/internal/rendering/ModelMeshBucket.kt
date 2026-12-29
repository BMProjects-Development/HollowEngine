package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import net.minecraft.client.renderer.texture.OverlayTexture
import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ClientMesh
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.UUID
import ru.hollowhorizon.hollowengine.client.render.*
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.common.models.poseIndex
import java.util.Collections
import java.util.IdentityHashMap

/** Per-view draw parameters for model meshes executed inside [RenderPasses.OPAQUE]. */
data class ModelRenderParams(
    val overlay: Int = OverlayTexture.NO_OVERLAY,
    val opacity: Float = 1f,
    val wireframe: Boolean = false,
    val allowInstancing: Boolean = false,
) {
    companion object {
        val DEFAULT = ModelRenderParams()
    }
}

val MODEL_RENDER_PARAMS_KEY = RenderViewKey<ModelRenderParams>("hollowengine:model_render_params")
internal val MODEL_QUEUE = RenderViewKey<ModelDrawQueue>("hollowengine:model_queue")

/**
 * Unified [RenderBucket] for all asset model meshes, skinned/morphed primitives, and geometry modifiers
 * (e.g. mesh extrusions) executed during [RenderPasses.OPAQUE].
 */
class ModelMeshBucket : RenderBucket {
    private data class StaticGroupKey(val mount: ClientModelMount, val geometry: StaticGeometry)

    private class StaticGroup(
        val mount: ClientModelMount,
        val geometry: StaticGeometry,
        val sceneToView: Matrix4f,
        val light: Int,
    ) {
        val meshes = arrayOfNulls<MeshSurface>(geometry.slots.size)
    }

    private class MountedDraw(
        val mount: ClientModelMount,
        val surface: MeshSurface,
        val sceneToView: Matrix4f,
        val light: Int,
    )

    internal class StandaloneDraw(
        val surface: MeshSurface,
        val sceneToView: Matrix4f,
        val light: Int,
    )

    private class LazyStandaloneDraw(
        val resolve: () -> MeshSurface?,
        val sceneToView: Matrix4f,
        val light: Int,
    )

    private class InstanceDraw(val owner: SceneObject, val id: UUID, val mesh: Mesh, val stream: (Matrix4fc) -> MeshInstanceStream) {
        var shadowStream: MeshInstanceStream? = null
    }
    private val instances = ArrayList<InstanceDraw>()

    internal fun submitInstances(owner: SceneObject, id: UUID, mesh: Mesh, stream: (Matrix4fc) -> MeshInstanceStream) {
        instances += InstanceDraw(owner, id, mesh, stream)
    }

    private val preparations = ArrayList<() -> Unit>()
    private val mountedDraws = ArrayList<MountedDraw>()
    private val standaloneDraws = ArrayList<StandaloneDraw>()
    internal val standalone: List<StandaloneDraw> get() = standaloneDraws
    private val lazyDraws = ArrayList<LazyStandaloneDraw>()
    private val frustum = ModelFrustum()
    private val localQueue = ModelDrawQueue()
    private val visibleMounts = Collections.newSetFromMap(IdentityHashMap<ClientModelMount, Boolean>())

    override val passes: Set<RenderPass> = PASSES

    override val isEmpty: Boolean
        get() = instances.isEmpty() && preparations.isEmpty() && mountedDraws.isEmpty() && standaloneDraws.isEmpty() && lazyDraws.isEmpty()

    /** Registers a pre-draw step executed before visibility and geometry submission (e.g. mesh extrusion build). */
    fun addPreparation(action: () -> Unit) {
        preparations += action
    }

    /** Submits a [MeshSurface] belonging to a mounted [ClientModelMount]; static vs dynamic routing happens in [flush]. */
    fun submitMounted(mount: ClientModelMount, surface: MeshSurface, sceneToView: Matrix4fc, light: Int) {
        mountedDraws += MountedDraw(mount, surface, Matrix4f(sceneToView), light)
    }

    /** Submits a standalone [MeshSurface] drawn via [PipelineRenderer]. */
    fun submitStandalone(surface: MeshSurface, sceneToView: Matrix4fc, light: Int) {
        standaloneDraws += StandaloneDraw(surface, Matrix4f(sceneToView), light)
    }

    /** Submits a standalone [MeshSurface] whose geometry is built during [addPreparation] (e.g. extrusion). */
    fun submitLazyStandalone(sceneToView: Matrix4fc, light: Int, resolve: () -> MeshSurface?) {
        lazyDraws += LazyStandaloneDraw(resolve, Matrix4f(sceneToView), light)
    }

    override fun flush(pass: RenderPass, frame: RenderFrame, view: RenderView) {
        if (pass != RenderPasses.OPAQUE || isEmpty) return
        val params = view[MODEL_RENDER_PARAMS_KEY] ?: ModelRenderParams.DEFAULT

        val queue = view[MODEL_QUEUE] ?: if (params.allowInstancing && InstanceBatchManager.canBatch()) InstanceBatchManager.queue else localQueue
        for (action in preparations) action()
        if (queue.localShadow) preparations.clear()

        val cull = frame.worldGeometry && !view.isPreview && (!view.isShadow || queue.localShadow)
        if (cull) {
            frustum.set(view.projection, view.modelView)
            visibleMounts.clear()
            for (draw in mountedDraws) {
                if (draw.mount !in visibleMounts && draw.surface.isVisible && frustum.visible(draw.surface, draw.sceneToView)) {
                    visibleMounts.add(draw.mount)
                }
            }
        }

        val staticGroups = LinkedHashMap<StaticGroupKey, StaticGroup>()
        val resolved = ArrayList<StandaloneDraw>(standaloneDraws.size + lazyDraws.size)

        for (draw in mountedDraws) {
            if (cull && draw.mount !in visibleMounts) continue
            val surface = draw.surface
            if (!surface.primitive.isDynamic) {
                val geometry = draw.mount.model.staticGeometry
                val slot = geometry?.slotOf(surface.owner.poseIndex, surface.primitive)
                if (geometry != null && slot != null) {
                    val group = staticGroups.getOrPut(StaticGroupKey(draw.mount, geometry)) {
                        StaticGroup(draw.mount, geometry, draw.sceneToView, draw.light)
                    }
                    group.meshes[slot.index] = surface
                    continue
                }
            }
            if (surface.isVisible && (!view.isShadow || surface.material.castShadow)) resolved += StandaloneDraw(surface, draw.sceneToView, draw.light)
        }

        for (draw in instances) {
            val mesh = draw.mesh
            if (draw.owner.component(draw.id) !== mesh) continue
            val surface = if (mesh is ClientMesh) mesh.renderSurface() else mesh.geometry?.let { geometry ->
                val primitive = ProceduralWorldMeshes.primitive(geometry)
                MeshSurface(primitive, draw.owner, primitive.material, ::emptyMap, draw.id)
            }
            if (surface == null || !surface.isInstanceVisible || view.isShadow && !surface.material.castShadow) continue
            val stream = draw.shadowStream ?: draw.stream(view.modelView).also {
                surface.applyStretch(it)
                if (queue.localShadow) draw.shadowStream = it
            }
            queue.submitInstances(surface, stream, params, if (queue.localShadow) view.projection else null)
        }
        for (group in staticGroups.values) {
            submitStatic(
                geometry = group.geometry,
                meshes = group.meshes,
                kept = group.mount.staticSubmissions(group.geometry),
                poseVersion = group.mount.poseVersion,
                appearanceVersion = group.mount.appearanceVersion,
                sceneToView = group.sceneToView,
                light = group.light,
                overlay = params.overlay,
                opacity = params.opacity,
                wireframe = params.wireframe,
                queue = queue,
                shadow = view.isShadow,
            )
        }

        for (draw in standaloneDraws) {
            if (draw.surface.isVisible && (!view.isShadow || draw.surface.material.castShadow) && (!cull || frustum.visible(draw.surface, draw.sceneToView))) resolved += draw
        }
        for (lazy in lazyDraws) {
            val surface = lazy.resolve() ?: continue
            if (surface.isVisible && (!view.isShadow || surface.material.castShadow) && (!cull || frustum.visible(surface, lazy.sceneToView))) {
                resolved += StandaloneDraw(surface, lazy.sceneToView, lazy.light)
            }
        }
        for (draw in resolved) queue.submit(draw.surface, draw.sceneToView, draw.light, params)
        if (queue === localQueue) queue.flush()
    }

    override fun clear() {
        localQueue.clear()
        visibleMounts.clear()
        instances.clear()
        preparations.clear()
        mountedDraws.clear()
        standaloneDraws.clear()
        lazyDraws.clear()
    }

    private companion object {
        val PASSES: Set<RenderPass> = setOf(RenderPasses.OPAQUE)
    }
}

val MODEL_MESH_BUCKET = RenderBucketKey("hollowengine:model_meshes", ::ModelMeshBucket)

fun RenderFrame.modelMeshes(): ModelMeshBucket = bucket(MODEL_MESH_BUCKET)

fun RenderFrame.modelMeshesOrNull(): ModelMeshBucket? = bucketOrNull(MODEL_MESH_BUCKET)
