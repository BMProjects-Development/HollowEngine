package ru.hollowhorizon.hollowengine.client.vfx.render

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.MeshData
import com.mojang.blaze3d.vertex.VertexBuffer
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceProvider
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.render.SceneTextureCopy
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphsChangedEvent
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.shadergraph.postInputs
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaders.surface
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.vfx.VfxMaterialSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxLighting
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend

/**
 * The blend, depth and culling state a batch of surfaces is drawn with.
 */
internal object VfxMaterialStates {
    fun apply(key: VfxBatchKey, premultiplied: Boolean) {
        applyBlend(key.blend, premultiplied)
        if (key.cull) RenderSystem.enableCull() else RenderSystem.disableCull()
        if (key.depthTest) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
        RenderSystem.depthMask(key.depthWrite)
    }

    /** What a surface draws its glow with: added up, tested against the frame depth, never written to it. */
    fun applyGlow(key: VfxBatchKey) {
        RenderSystem.enableBlend()
        RenderSystem.blendEquation(GL33.GL_FUNC_ADD)
        RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE)
        if (key.cull) RenderSystem.enableCull() else RenderSystem.disableCull()
        if (key.depthTest) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
    }

    /**
     * The program a surface draws its glow with: the engine's, or a shader of the author that
     * declares `GlowPass` and so knows what to write in it; null when there is none.
     */
    fun glowShader(custom: String?, engine: ShaderInstance, surface: VfxSurface): ShaderInstance? {
        custom ?: return engine
        if (VfxShaderDeclarations.of(custom)?.drawsGlow != true) return null
        return VfxShaders.surface(custom, surface)
    }

    fun restore() {
        RenderSystem.depthMask(true)
        RenderSystem.enableDepthTest()
        RenderSystem.enableBlend()
        RenderSystem.blendEquation(GL33.GL_FUNC_ADD)
        RenderSystem.defaultBlendFunc()
        RenderSystem.enableCull()
    }

    fun texture(location: String): Int = (ModelTexture.parse(location) ?: ModelTexture.MISSING).textureId()

    /** Binds what every shader of a surface may sample besides its texture: light and the scene. */
    fun bindCommonSamplers(shader: ShaderInstance, texture: Int) {
        shader.setSampler("Sampler0", texture)
        shader.setSampler("Sampler2", HollowModelManager.lightTexture.id)
        VfxSceneTextures.bind(shader)
    }

    private fun applyBlend(blend: VfxBatchBlend, premultiplied: Boolean) {
        RenderSystem.blendEquation(GL33.GL_FUNC_ADD)
        when (blend) {
            VfxBatchBlend.OPAQUE -> RenderSystem.disableBlend()
            VfxBatchBlend.MIXED -> {
                RenderSystem.enableBlend()
                RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA)
            }

            VfxBatchBlend.BLEND -> {
                RenderSystem.enableBlend()
                RenderSystem.blendFuncSeparate(
                    GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                    GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                )
            }

            VfxBatchBlend.ADDITIVE -> {
                RenderSystem.enableBlend()
                RenderSystem.blendFuncSeparate(
                    GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE,
                    GlStateManager.SourceFactor.ZERO, GlStateManager.DestFactor.ONE,
                )
            }

            VfxBatchBlend.MULTIPLY -> {
                RenderSystem.enableBlend()
                if (premultiplied) {
                    RenderSystem.blendFunc(GlStateManager.SourceFactor.DST_COLOR, GlStateManager.DestFactor.ZERO)
                } else {
                    RenderSystem.blendFunc(
                        GlStateManager.SourceFactor.DST_COLOR, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA
                    )
                }
            }
        }
    }
}

/** Only the standalone blur needs to decide whether to draw the surface again. */
internal fun VfxMaterialSpec.needsGlow(uniforms: VfxUniformValues?): Boolean {
    if (blend == MaterialBlend.MULTIPLY) return false
    val location = shader ?: return glow > 0f
    if (!VfxGraphMaterials.isGraph(location)) return glow > 0f && VfxShaderDeclarations.of(location)?.drawsGlow == true
    return glow > 0f || VfxGraphMaterials.emits(location, uniforms)
}

/**
 * The core shaders effects name in their materials and post effects, loaded on first use.
 */
@ClientOnly
object VfxShaders {
    private val loaded = HashMap<Pair<String, VertexFormat>, ShaderInstance?>()

    fun get(location: String, format: VertexFormat): ShaderInstance? {
        val key = location to format
        if (key !in loaded) loaded[key] = load(location, format)
        return loaded[key]
    }

    /** What [surface] draws with when its material names [location]: a core shader, or a material graph. */
    fun surface(location: String, surface: VfxSurface): ShaderInstance? =
        if (VfxGraphMaterials.isGraph(location)) VfxGraphMaterials.program(location, surface) else get(location, surface.format)

    /** What a post effect naming [location] draws the frame with: a core shader, or a post effect graph. */
    fun post(location: String, hasDepth: Boolean): ShaderInstance? {
        if (!VfxGraphMaterials.isGraph(location)) return get(location, DefaultVertexFormat.POSITION_TEX)
        if (!ShaderMaterials.isGraph(location, ShaderTarget.POST)) return null
        val inputs = ShaderMaterials.code(location)?.inputs ?: return null
        val unavailable = inputs - postInputs(inputs, color = true, depth = hasDepth, node = true)
        if (unavailable.isNotEmpty()) {
            ShaderMaterials.warn(location, "Unavailable inputs: ${unavailable.joinToString()}")
            return null
        }
        return ShaderMaterials.postProgram(location)
    }

    @SubscribeEvent
    fun onShaderGraphsChanged(event: ShaderGraphsChangedEvent) {
        val paths = event.paths ?: return
        paths.forEach(VfxShaderDeclarations::invalidate)
        if (paths.none { ShaderMaterials.isGraph(it, ShaderTarget.SURFACE) }) return
        VfxQuadRenderer.invalidate()
        VfxMeshRenderer.invalidate()
    }

    /** Resource packs changed: every shader is read again the next time it is drawn. */
    fun clear() {
        loaded.values.filterNotNull().forEach(ShaderInstance::close)
        loaded.clear()
        VfxGlow.clear()
        VfxShaderDeclarations.clear()
        VfxQuadRenderer.invalidate()
        VfxMeshRenderer.invalidate()
    }

    private fun load(location: String, format: VertexFormat): ShaderInstance? {
        val id = ResourceLocation.tryParse(location) ?: return null
        val alias = "$ALIAS_FOLDER/${id.namespace}/${id.path}"
        val resources = Minecraft.getInstance().resourceManager
        val provider = ResourceProvider { wanted ->
            val path = wanted.path
            val prefix = "shaders/core/$ALIAS_FOLDER/"
            if (wanted.namespace == ResourceLocation.DEFAULT_NAMESPACE && path.startsWith(prefix)) {
                val rest = path.removePrefix(prefix)
                val namespace = rest.substringBefore('/')
                val file = "shaders/core/${rest.substringAfter('/')}"
                resources.getResource(ResourceLocation.fromNamespaceAndPath(namespace, file))
            } else {
                resources.getResource(wanted)
            }
        }
        return try {
            ShaderInstance(provider, alias, format)
        } catch (e: Exception) {
            HollowEngine.LOGGER.warn("Could not load the effect shader {}: {}", location, e.message)
            null
        }
    }

    private const val ALIAS_FOLDER = "hollowengine_vfx"
}

internal fun sceneSamplerMask(names: List<String>, graphSource: Boolean = false): Int {
    var mask = 0
    if ("SceneColor" in names || graphSource && "Source" in names) mask = GL33.GL_COLOR_BUFFER_BIT
    if ("SceneDepth" in names) mask = mask or GL33.GL_DEPTH_BUFFER_BIT
    return mask
}

/** Surface positions come from geometry. Only explicit depth nodes and softness read scene depth. */
internal fun surfaceSceneMask(inputs: Set<ShaderInput>, softness: Float): Int {
    var mask = if (ShaderInput.SCENE_COLOR in inputs) GL33.GL_COLOR_BUFFER_BIT else 0
    if (softness > 0f || ShaderInput.SCENE_DEPTH in inputs) mask = mask or GL33.GL_DEPTH_BUFFER_BIT
    return mask
}

internal fun VfxMaterialSpec.sceneMask(): Int {
    val location = shader
    if (location == null) return surfaceSceneMask(emptySet(), softness)
    if (VfxGraphMaterials.isGraph(location)) return surfaceSceneMask(ShaderMaterials.code(location)?.inputs.orEmpty(), softness)
    return (VfxShaderDeclarations.of(location)?.sceneMask ?: 0) or surfaceSceneMask(emptySet(), softness)
}

/** Scene attachments are shared by all surfaces. Each post reads the result of the previous pass. */
object VfxSceneTextures {
    private val snapshot get() = WorldViews.current.sceneTextures

    internal fun prepare(source: RenderTarget, mask: Int) {
        val available = if (source.depthTextureId > 0) mask else mask and GL33.GL_COLOR_BUFFER_BIT
        snapshot.capture(source, available)
    }

    fun capture(source: RenderTarget) {
        prepare(source, SceneTextureCopy.BOTH)
    }

    fun bind(shader: ShaderInstance) {
        val copy = snapshot
        shader.setSampler("SceneColor", copy.colorTexture)
        shader.setSampler("SceneDepth", copy.depthTexture)
        if (copy.width > 0) shader.safeGetUniform("ScreenSize").set(copy.width.toFloat(), copy.height.toFloat())
    }
}

internal fun VfxView.bindLighting(shader: ShaderInstance, key: VfxBatchKey) {
    val cutoff = key.alphaCutoff ?: key.shader?.takeIf(VfxGraphMaterials::isGraph)?.let { ShaderMaterials.read(it)?.state?.alphaCutoff }
    shader.safeGetUniform("AlphaCutoff").set(cutoff ?: 0.5f, cutoff ?: 0.01f)
    shader.safeGetUniform("HdrTarget").set(if (hdr) 1f else 0f)
    shader.safeGetUniform("WorldLit").set(if (key.lighting == VfxLighting.WORLD) 1f else 0f)
}

/**
 * What the render system sets on every program, but with the matrices and the clock of this view
 * rather than the ones it holds, which in the editor preview are the panel's and the paused world's.
 */
internal fun VfxView.setDefaultUniforms(shader: ShaderInstance, mode: VertexFormat.Mode) {
    shader.setDefaultUniforms(mode, modelView, projection, Minecraft.getInstance().window)
    shader.safeGetUniform("ShaderTime").set(time)
}

/**
 * Draws a finished buffer with [shader] and the matrices of [view], rather than whatever the render
 * system holds, which in the editor preview is the matrices of the panel.
 */
internal fun VfxView.drawImmediate(mesh: MeshData, shader: ShaderInstance, prepare: (ShaderInstance) -> Unit) {
    val buffer = mesh.drawState().format().immediateDrawVertexBuffer
    buffer.bind()
    buffer.upload(mesh)
    setDefaultUniforms(shader, mesh.drawState().mode())
    prepare(shader)
    shader.apply()
    buffer.draw()
    shader.clear()
    VertexBuffer.unbind()
}
