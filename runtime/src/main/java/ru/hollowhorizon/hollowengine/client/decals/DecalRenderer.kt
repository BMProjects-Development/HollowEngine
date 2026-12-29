package ru.hollowhorizon.hollowengine.client.decals

import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import org.joml.Matrix4f
import org.joml.Vector3f
import org.joml.Vector4fc
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.textures.SceneTextures
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDecalNode
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxMaterialStates
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaders
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxView
import ru.hollowhorizon.hollowengine.client.vfx.render.drawImmediate
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.IdentityHashMap

/**
 * [tint] holds per-particle RGBA. Standalone decals use their material alone.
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
    val uv: Vector4fc? = null,
) {
    fun asOverlay() = DecalDraw(owner, spec, placement, light, tint, key, overlay = true, uv = uv)
}

/** Depth-based projection for previews, selection overlays and packs without clustered decals. */
object DecalRenderer {
    private const val SHADER = "hollowengine:decal/decal"

    private val viewport = IntArray(4)

    private class Image(val color: Int?, val emission: Int?, val unlit: Boolean, val writesColor: Boolean, val length: Float)

    private val order = compareBy<DecalDraw> { it.overlay }.thenBy(decalOrder) { it.spec }

    /** Resolving a camera may submit another render. Resolve once per decal before touching this view's GL state. */
    private fun prepareImages(draws: List<DecalDraw>, width: Int, height: Int): Map<Decal, Image> {
        val images = IdentityHashMap<Decal, Image>()
        for (draw in draws) {
            if (draw.overlay || (draw.tint?.get(3) ?: 1f) <= 0f) continue
            images.getOrPut(draw.spec) {
                val material = if (draw.spec.hasMaterial) {
                    SceneTextures.material(draw.owner, draw.spec.material, width, height, draw.spec)
                } else null
                val textures = Minecraft.getInstance().textureManager
                val color = material?.color?.let { textures.getTexture(it).id }
                val emission = material?.emission?.let { textures.getTexture(it).id }
                Image(color, emission, material?.unlit == true, material?.writesColor == true, DecalExtents.length(draw.owner, draw.spec))
            }
        }
        return images
    }

    fun render(draws: List<DecalDraw>, view: VfxView) {
        if (draws.isEmpty()) return
        val snapshot = WorldViews.current.sceneTextures
        val depth = snapshot.depthTexture
        if (depth == 0) return
        val images = prepareImages(draws, snapshot.width, snapshot.height)
        if (images.values.none { it.color != null && (it.writesColor || it.emission != null) } && draws.none { it.overlay }) return
        val shader = VfxShaders.get(SHADER, DefaultVertexFormat.POSITION) ?: return
        GL33.glGetIntegerv(GL33.GL_VIEWPORT, viewport)
        val inWorld = view.decalGround is DecalGround.World
        val toView = Matrix4f(view.projection).mul(view.modelView).invert()

        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.enableCull()
        try {
            RenderSystem.enableBlend()
            RenderSystem.blendEquation(GL33.GL_FUNC_ADD)
            draws.sortedWith(order).forEach { draw ->
                val tint = draw.tint
                val opacity = tint?.get(3) ?: 1f
                if (!draw.overlay && opacity <= 0f) return@forEach
                val image = images[draw.spec]
                val texture = if (draw.overlay) 0 else image?.color ?: return@forEach
                val writesColor = draw.overlay || image?.writesColor == true
                val emission = if (draw.overlay) null else image?.emission
                if (!writesColor && emission == null) return@forEach
                val length = image?.length ?: DecalExtents.length(draw.owner, draw.spec)
                val uv = draw.uv
                val cell = DecalExtents.cellLength(draw.spec, length, uv)
                val extent = DecalExtents.of(draw.spec, draw.placement, view.decalGround, cell)
                if (!extent.isValid) return@forEach
                if (inWorld && tint == null && !draw.overlay && WorldViews.current === WorldViews.primary) {
                    (draw.spec.clientRuntime as? VfxDecalNode)?.worldExtent = extent
                }
                val cube = Matrix4f(draw.placement).mul(DecalShapes.unitCube(extent))
                val inverse = Matrix4f(cube).invertAffine()
                if (!inverse.isFinite) return@forEach
                val up = Vector3f(-inverse.m02(), -inverse.m12(), -inverse.m22()).normalize()
                val mesh = cubeMesh(cube) ?: return@forEach

                GL33.glCullFace(if (cube.determinant() > 0f) GL33.GL_FRONT else GL33.GL_BACK)
                RenderSystem.blendFuncSeparate(
                    GlStateManager.SourceFactor.SRC_ALPHA,
                    if (writesColor) GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA else GlStateManager.DestFactor.ONE,
                    if (writesColor) GlStateManager.SourceFactor.ONE else GlStateManager.SourceFactor.ZERO,
                    if (writesColor) GlStateManager.DestFactor.ONE_MINUS_SRC_ALPHA else GlStateManager.DestFactor.ONE,
                )
                view.drawImmediate(mesh, shader) { bound ->
                    bound.setSampler("Sampler0", texture)
                    bound.setSampler("Sampler2", HollowModelManager.lightTexture.id)
                    bound.setSampler("SceneDepth", depth)
                    bound.setSampler("Emission", emission ?: 0)
                    bound.safeGetUniform("Outputs").set(if (writesColor) 1f else 0f, if (emission != null) 1f else 0f)
                    bound.safeGetUniform("InvViewProjMat").set(toView)
                    bound.safeGetUniform("DecalInverse").set(inverse)
                    bound.safeGetUniform("DecalUp").set(up.x, up.y, up.z)
                    bound.safeGetUniform("DecalColor").set(
                        tint?.get(0) ?: 1f, tint?.get(1) ?: 1f, tint?.get(2) ?: 1f, opacity,
                    )
                    bound.safeGetUniform("AngleCos").set(draw.spec.angleCos)
                    bound.safeGetUniform("UvRect").set(uv?.x() ?: 0f, uv?.y() ?: 0f, uv?.z() ?: 1f, uv?.w() ?: 1f)
                    val lit = image?.unlit == false && draw.light != LightTexture.FULL_BRIGHT
                    bound.safeGetUniform("LightUV").set(
                        if (lit) (draw.light and 0xFFFF).toFloat() else -1f,
                        if (lit) (draw.light ushr 16 and 0xFFFF).toFloat() else -1f,
                    )
                    bound.safeGetUniform("Overlay").set(if (draw.overlay) 1f else 0f)
                    bound.safeGetUniform("Viewport").set(
                        viewport[0].toFloat(), viewport[1].toFloat(), viewport[2].toFloat(), viewport[3].toFloat(),
                    )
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
            cube.transformPosition(
                Vector3f(if (index and 1 != 0) 1f else -1f, if (index and 2 != 0) 1f else -1f, if (index and 4 != 0) 1f else -1f),
            )
        }
        Faces.forEach { (a, b, c, d) ->
            for (corner in intArrayOf(a, b, c, a, c, d)) corners[corner].let { builder.addVertex(it.x, it.y, it.z) }
        }
        builder.build()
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

