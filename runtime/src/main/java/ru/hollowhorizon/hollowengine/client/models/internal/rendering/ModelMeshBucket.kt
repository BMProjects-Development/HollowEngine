package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.texture.OverlayTexture
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.models.internal.SHADER
import ru.hollowhorizon.hollowengine.client.models.internal.drawWithShader
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.client.render.*
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.utils.shouldOverrideShaders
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

    private class StandaloneDraw(
        val surface: MeshSurface,
        val sceneToView: Matrix4f,
        val light: Int,
    )

    private class LazyStandaloneDraw(
        val resolve: () -> MeshSurface?,
        val sceneToView: Matrix4f,
        val light: Int,
    )

    private val preparations = ArrayList<() -> Unit>()
    private val mountedDraws = ArrayList<MountedDraw>()
    private val standaloneDraws = ArrayList<StandaloneDraw>()
    private val lazyDraws = ArrayList<LazyStandaloneDraw>()
    private val frustum = ModelFrustum()
    private val visibleMounts = Collections.newSetFromMap(IdentityHashMap<ClientModelMount, Boolean>())

    override val passes: Set<RenderPass> = PASSES

    override val isEmpty: Boolean
        get() = preparations.isEmpty() && mountedDraws.isEmpty() && standaloneDraws.isEmpty() && lazyDraws.isEmpty()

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

        for (action in preparations) action()

        val cull = frame.worldGeometry && !view.isPreview && !view.isShadow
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
            if (surface.isVisible) resolved += StandaloneDraw(surface, draw.sceneToView, draw.light)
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
                allowInstancing = params.allowInstancing,
            )
        }

        for (draw in standaloneDraws) {
            if (draw.surface.isVisible && (!cull || frustum.visible(draw.surface, draw.sceneToView))) resolved += draw
        }
        for (lazy in lazyDraws) {
            val surface = lazy.resolve() ?: continue
            if (surface.isVisible && (!cull || frustum.visible(surface, lazy.sceneToView))) {
                resolved += StandaloneDraw(surface, lazy.sceneToView, lazy.light)
            }
        }
        if (resolved.isNotEmpty()) renderStandalone(resolved, params)
    }

    private fun renderStandalone(draws: List<StandaloneDraw>, params: ModelRenderParams) {
        val activeTexture = GlStateManager._getActiveTexture()
        val currentVAO = GL33.glGetInteger(GL33.GL_VERTEX_ARRAY_BINDING)
        val currentArrayBuffer = GL33.glGetInteger(GL33.GL_ARRAY_BUFFER_BINDING)

        val dynamic = draws.filter { it.surface.primitive.isDynamic }
        if (dynamic.isNotEmpty()) {
            val prevTex = GlStateManager._getActiveTexture()
            GlStateManager._glUseProgram(HollowModelManager.glProgramSkinning)
            GL33.glEnable(GL33.GL_RASTERIZER_DISCARD)
            for (draw in dynamic) draw.surface.primitive.standaloneRenderer().deform(draw.surface)
            GL33.glBindBuffer(GL33.GL_TEXTURE_BUFFER, 0)
            GL33.glDisable(GL33.GL_RASTERIZER_DISCARD)
            GL33.glActiveTexture(prevTex)
        }

        GL33.glVertexAttribI2i(3, params.overlay and FFFF, params.overlay shr 16 and FFFF)

        RenderSystem.activeTexture(GL33.GL_TEXTURE2)
        val texture2 = GlStateManager.TEXTURES[GlStateManager.activeTexture].binding
        RenderSystem.bindTexture(HollowModelManager.lightTexture.id)
        RenderSystem.activeTexture(GL33.GL_TEXTURE1)
        val texture1 = GlStateManager.TEXTURES[GlStateManager.activeTexture].binding
        Minecraft.getInstance().gameRenderer.overlayTexture().setupOverlayColor()
        RenderSystem.bindTexture(RenderSystem.getShaderTexture(1))
        Minecraft.getInstance().gameRenderer.overlayTexture().teardownOverlayColor()
        RenderSystem.activeTexture(GL33.GL_TEXTURE0)
        val texture0 = GlStateManager.TEXTURES[GlStateManager.activeTexture].binding

        val shader = if (params.opacity < 1f && shouldOverrideShaders()) {
            GameRenderer.getRendertypeEntityTranslucentShader() ?: SHADER
        } else SHADER

        drawWithShader(shader) {
            for (draw in draws) {
                draw.surface.primitive.standaloneRenderer().draw(
                    instance = draw.surface,
                    sceneToView = draw.sceneToView,
                    light = draw.light,
                    opacity = params.opacity,
                    wireframe = params.wireframe,
                )
            }
        }

        RenderSystem.activeTexture(GL33.GL_TEXTURE2)
        RenderSystem.bindTexture(texture2)
        RenderSystem.activeTexture(GL33.GL_TEXTURE1)
        RenderSystem.bindTexture(texture1)
        RenderSystem.activeTexture(GL33.GL_TEXTURE0)
        RenderSystem.bindTexture(texture0)
        RenderSystem.activeTexture(activeTexture)

        RenderSystem.glBindVertexArray(currentVAO)
        RenderSystem.glBindBuffer(GL33.GL_ARRAY_BUFFER, currentArrayBuffer)
        GlStateManager._glUseProgram(0)
    }

    override fun clear() {
        visibleMounts.clear()
        preparations.clear()
        mountedDraws.clear()
        standaloneDraws.clear()
        lazyDraws.clear()
    }

    private companion object {
        val PASSES: Set<RenderPass> = setOf(RenderPasses.OPAQUE)
        const val FFFF = '\uffff'.code
    }
}

val MODEL_MESH_BUCKET = RenderBucketKey("hollowengine:model_meshes", ::ModelMeshBucket)

fun RenderFrame.modelMeshes(): ModelMeshBucket = bucket(MODEL_MESH_BUCKET)

fun RenderFrame.modelMeshesOrNull(): ModelMeshBucket? = bucketOrNull(MODEL_MESH_BUCKET)
