package ru.hollowhorizon.hollowengine.client.decals

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite
import org.joml.Matrix4f
import org.joml.Vector3f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDecalNode
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxMaterialStates
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaders
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxView
import ru.hollowhorizon.hollowengine.client.vfx.render.drawImmediate
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.decals.DecalBlend
import ru.hollowhorizon.hollowengine.common.decals.DecalProjection
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import java.util.IdentityHashMap
import kotlin.math.cos

/**
 * [tint] holds the sampled RGBA including opacity and particle appearance.
 * [key] identifies the preview attachment as `bone/id`, with an empty bone for a model root.
 */
class DecalDraw(
    val owner: SceneObject,
    val spec: Decal,
    val placement: Matrix4f,
    val light: Int = LightTexture.FULL_BRIGHT,
    val tint: FloatArray? = null,
    val key: String? = null,
    val overlay: Boolean = false,
    val carried: Boolean = true,
) {
    fun asOverlay() = DecalDraw(owner, spec, placement, light, tint, key, overlay = true, carried = carried)
}

/**
 * Draws decals over what the bound framebuffer already shows. Each is the box or the cone it reaches, drawn by its
 * back faces with no depth test, so a camera inside it still sees it; the shader finds the surface under each
 * pixel in a copy of the depth and keeps the pixels that lie inside.
 */
object DecalRenderer {
    private const val SHADER = "hollowengine:decal/decal"

    private val viewport = IntArray(4)

    private class Image(val id: Int?, val length: Float)

    /** Resolving a camera may submit another render. Resolve once per decal before touching this view's GL state. */
    private fun prepareImages(draws: List<DecalDraw>): Map<Decal, Image> {
        val images = IdentityHashMap<Decal, Image>()
        for (draw in draws) {
            if (draw.overlay || (draw.tint?.get(3) ?: 1f) <= 0f) continue
            images.getOrPut(draw.spec) {
                val source = draw.spec.texture
                val location = SceneTextures.resolve(draw.owner, source)
                    ?: if (source is TextureSource.Asset) MissingTextureAtlasSprite.getLocation() else null
                val id = location?.let { Minecraft.getInstance().textureManager.getTexture(it).id }
                Image(id, DecalExtents.length(draw.owner, draw.spec))
            }
        }
        return images
    }

    fun render(draws: List<DecalDraw>, view: VfxView) {
        if (draws.isEmpty()) return
        val images = prepareImages(draws)
        if (images.values.none { it.id != null } && draws.none { it.overlay }) return
        val shader = VfxShaders.get(SHADER, DefaultVertexFormat.POSITION) ?: return
        GL33.glGetIntegerv(GL33.GL_VIEWPORT, viewport)
        val depth = WorldViews.current.decalDepth
        if (!depth.scene.captureBound(viewport, GL33.GL_DEPTH_BUFFER_BIT)) return
        val inWorld = view.decalGround is DecalGround.World
        if (inWorld && WorldViews.current.visibility.world) depth.requestBlocks()
        val blocks = inWorld && depth.blocksReady
        val toView = Matrix4f(view.projection).mul(view.modelView).invert()

        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.enableCull()
        try {
            draws.forEach { draw ->
                val tint = draw.tint
                val opacity = tint?.get(3) ?: 1f
                if (!draw.overlay && opacity <= 0f) return@forEach
                val image = images[draw.spec]
                val texture = if (draw.overlay) 0 else image?.id ?: return@forEach
                val length = image?.length ?: DecalExtents.length(draw.owner, draw.spec)
                val extent = DecalExtents.of(draw.spec, draw.placement, view.decalGround, length)
                if (inWorld && draw.carried && !draw.overlay && WorldViews.current === WorldViews.primary) {
                    (draw.spec.clientRuntime as? VfxDecalNode)?.worldExtent = extent
                }
                val cube = Matrix4f(draw.placement).mul(DecalShapes.unitCube(draw.spec, extent))
                val inverse = Matrix4f(cube).invert()
                val up = draw.placement.transformDirection(Vector3f(0f, 1f, 0f)).normalize()
                val origin = draw.placement.getTranslation(Vector3f())
                val world = view.decalGround as? DecalGround.World
                val carrier = if (world != null && draw.carried) DecalCarrier.of(origin, world.camera) else null
                val mesh = cubeMesh(cube) ?: return@forEach

                GL33.glCullFace(if (cube.determinant() > 0f) GL33.GL_FRONT else GL33.GL_BACK)
                blend(if (draw.overlay) DecalBlend.NORMAL else draw.spec.blend)
                view.drawImmediate(mesh, shader) { bound ->
                    bound.setSampler("Sampler0", texture)
                    bound.setSampler("Sampler2", HollowModelManager.lightTexture.id)
                    bound.setSampler("SceneDepth", depth.scene.depthTexture)
                    bound.safeGetUniform("InvViewProjMat").set(toView)
                    bound.safeGetUniform("DecalInverse").set(inverse)
                    bound.safeGetUniform("DecalUp").set(up.x, up.y, up.z)
                    bound.safeGetUniform("DecalColor").set(
                        tint?.get(0) ?: 1f, tint?.get(1) ?: 1f, tint?.get(2) ?: 1f, opacity,
                    )
                    val angle = draw.spec.angleFade.coerceIn(0f, 90f)
                    bound.safeGetUniform("AngleFade").set(if (angle == 90f) 0f else cos(Math.toRadians(angle.toDouble())).toFloat())
                    val lit = !draw.spec.emissive && draw.light != LightTexture.FULL_BRIGHT
                    bound.safeGetUniform("LightUV").set(
                        if (lit) (draw.light and 0xFFFF).toFloat() else -1f,
                        if (lit) (draw.light ushr 16 and 0xFFFF).toFloat() else -1f,
                    )
                    bound.safeGetUniform("Multiply").set(if (!draw.overlay && draw.spec.blend == DecalBlend.MULTIPLY) 1f else 0f)
                    bound.safeGetUniform("Overlay").set(if (draw.overlay) 1f else 0f)
                    bound.safeGetUniform("Viewport").set(
                        viewport[0].toFloat(), viewport[1].toFloat(), viewport[2].toFloat(), viewport[3].toFloat(),
                    )
                    val projector = draw.spec.projection == DecalProjection.PROJECTOR
                    bound.safeGetUniform("CastFrom").set(origin.x, origin.y, origin.z, if (projector) 1f else 0f)
                    bound.setSampler("BlockDepth", if (blocks) depth.blocks.depthTexture else 0)
                    bound.safeGetUniform("Blocks").set(if (blocks) 1f else 0f)
                    bound.safeGetUniform("Carrier").set(if (carrier != null) 1f else 0f)
                    if (carrier != null) {
                        bound.safeGetUniform("CarrierMin").set(carrier.minX.toFloat(), carrier.minY.toFloat(), carrier.minZ.toFloat())
                        bound.safeGetUniform("CarrierMax").set(carrier.maxX.toFloat(), carrier.maxY.toFloat(), carrier.maxZ.toFloat())
                    }
                }
            }
        } finally {
            GL33.glCullFace(GL33.GL_BACK)
            VfxMaterialStates.restore()
        }
    }

    /** The twelve triangles of the unit cube taken through [cube], each face wound outward before it. */
    private fun cubeMesh(cube: Matrix4f) = Tesselator.getInstance().begin(VertexFormat.Mode.TRIANGLES, DefaultVertexFormat.POSITION).let { builder ->
        val corners = Array(8) { index ->
            cube.transformProject(
                Vector3f(if (index and 1 != 0) 1f else -1f, if (index and 2 != 0) 1f else -1f, if (index and 4 != 0) 1f else -1f),
            )
        }
        Faces.forEach { (a, b, c, d) ->
            for (corner in intArrayOf(a, b, c, a, c, d)) corners[corner].let { builder.addVertex(it.x, it.y, it.z) }
        }
        builder.build()
    }

    private fun blend(blend: DecalBlend) {
        RenderSystem.enableBlend()
        RenderSystem.blendEquation(GL33.GL_FUNC_ADD)
        when (blend) {
            DecalBlend.NORMAL -> RenderSystem.defaultBlendFunc()
            DecalBlend.ADDITIVE -> RenderSystem.blendFunc(GlStateManager.SourceFactor.SRC_ALPHA, GlStateManager.DestFactor.ONE)
            DecalBlend.MULTIPLY -> RenderSystem.blendFunc(GlStateManager.SourceFactor.DST_COLOR, GlStateManager.DestFactor.ZERO)
        }
    }

    /** The faces of the unit cube by its corners (bit 0 is x, 1 is y, 2 is z), counterclockwise seen from outside. */
    private val Faces = listOf(
        intArrayOf(0, 4, 6, 2), // -x
        intArrayOf(1, 3, 7, 5), // +x
        intArrayOf(0, 1, 5, 4), // -y
        intArrayOf(2, 6, 7, 3), // +y
        intArrayOf(0, 2, 3, 1), // -z
        intArrayOf(4, 5, 7, 6), // +z
    )
}

