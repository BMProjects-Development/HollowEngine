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
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend

/**
 * The blend, depth and culling state a batch of surfaces is drawn with.
 */
internal class RibbonState(material: MaterialSpec) {
    private val defaults = ShaderMaterials.read(material.graph)?.state
    val cull = material.state.cull ?: defaults?.cull ?: false
    val depthTest = material.state.depthTest ?: defaults?.depthTest ?: true
    val depthWrite = material.state.depthWrite ?: defaults?.depthWrite ?: false
    val blend = material.blend
    val alphaCutoff = material.state.alphaCutoff ?: defaults?.alphaCutoff
    val mode = when (blend) {
        MaterialBlend.BLEND -> 0f
        MaterialBlend.ADDITIVE -> 1f
        MaterialBlend.OPAQUE -> 2f
        MaterialBlend.MULTIPLY -> 3f
    }
}

internal object VfxMaterialStates {
    fun apply(key: RibbonState) {
        applyBlend(key.blend)
        if (key.cull) RenderSystem.enableCull() else RenderSystem.disableCull()
        if (key.depthTest) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
        RenderSystem.depthMask(key.depthWrite)
    }

    /** What a surface draws its glow with: added up, tested against the frame depth, never written to it. */
    fun applyGlow(key: RibbonState) {
        RenderSystem.enableBlend()
        RenderSystem.blendEquation(GL33.GL_FUNC_ADD)
        RenderSystem.blendFunc(GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE)
        if (key.cull) RenderSystem.enableCull() else RenderSystem.disableCull()
        if (key.depthTest) RenderSystem.enableDepthTest() else RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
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

    private fun applyBlend(blend: MaterialBlend) {
        RenderSystem.blendEquation(GL33.GL_FUNC_ADD)
        when (blend) {
            MaterialBlend.OPAQUE -> RenderSystem.disableBlend()

            MaterialBlend.BLEND -> {
                RenderSystem.enableBlend()
                RenderSystem.blendFuncSeparate(
                    GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                    GlStateManager.SourceFactor.ONE, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA,
                )
            }

            MaterialBlend.ADDITIVE -> {
                RenderSystem.enableBlend()
                RenderSystem.blendFuncSeparate(
                    GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE,
                    GlStateManager.SourceFactor.ZERO, GlStateManager.DestFactor.ONE,
                )
            }

            MaterialBlend.MULTIPLY -> {
                RenderSystem.enableBlend()
                RenderSystem.blendFunc(GlStateManager.SourceFactor.DST_COLOR, GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA)
            }
        }
    }
}

/** Only the standalone blur needs to decide whether to draw the surface again. */
internal fun VfxRibbonDraw.needsGlow(): Boolean {
    if (material.blend == MaterialBlend.MULTIPLY) return false
    val location = material.graph
    return if (VfxGraphMaterials.isGraph(location)) VfxGraphMaterials.emits(location, uniforms)
    else VfxShaderDeclarations.of(location)?.drawsGlow == true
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

    /** A ribbon may supply a core shader or a graph. */
    fun ribbon(location: String): ShaderInstance? =
        if (VfxGraphMaterials.isGraph(location)) VfxGraphMaterials.program(location) else get(location, DefaultVertexFormat.PARTICLE)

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
    }

    /** Resource packs changed: every shader is read again the next time it is drawn. */
    fun clear() {
        loaded.values.filterNotNull().forEach(ShaderInstance::close)
        loaded.clear()
        VfxGlow.clear()
        VfxShaderDeclarations.clear()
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

internal fun VfxRibbonDraw.sceneMask(): Int {
    val softness = options.softness
    val location = material.graph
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

internal fun VfxView.bindLighting(shader: ShaderInstance, key: RibbonState) {
    val cutoff = key.alphaCutoff
    shader.safeGetUniform("AlphaCutoff").set(cutoff ?: 0.5f, cutoff ?: 0.01f)
    shader.safeGetUniform("HdrTarget").set(if (hdr) 1f else 0f)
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
