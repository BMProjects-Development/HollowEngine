package ru.hollowhorizon.hollowengine.client.vfx.render

import org.joml.Matrix4f
import org.joml.Vector3f
import org.lwjgl.opengl.GL33.GL_DEPTH_BUFFER_BIT
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.render.SceneTextureCopy
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxRibbonDraw.Companion.STRIDE
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.vfx.*

/**
 * Where the particles are looked at from.
 *
 * Everything a draw places is expressed in one space, the one [modelView] starts from:
 * camera-relative world space in the world, effect space in the editor preview. The camera axes and
 * position are given in that same space, which is all a billboard or a ribbon needs to face the
 * viewer.
 */
class VfxView(
    val modelView: Matrix4f,
    val projection: Matrix4f,
    val right: Vector3f,
    val up: Vector3f,
    val eye: Vector3f,
    val time: Float,
    val decalGround: DecalGround? = null,
    internal val hdr: Boolean = false,
) {
    companion object
}

/**
 * Ribbons of one trail or beam node: strips of points, already in the space of the view.
 *
 * Each point is [STRIDE] floats: position, half width, color, the texture coordinate along the
 * ribbon, packed light, age fraction, and normalized distance along the strip.
 */
class VfxRibbonDraw(
    val material: MaterialSpec,
    val uniforms: VfxUniformValues?,
    val options: VfxSurfaceOptions,
    val points: FloatArray,
    /** Start point and point count of every strip, in pairs. */
    val strips: IntArray,
    val stripCount: Int,
    /** Whether the texture coordinate along the ribbon runs past 1, so the texture has to repeat. */
    val repeat: Boolean,
) {
    companion object {
        const val STRIDE = 12
    }
}

/** Offset is relative to the resolved eye. Time in seconds belongs to the source. */
class VfxPostDraw(
    val shader: String, val uniforms: VfxUniformValues, val offset: Vector3f, val weight: Float, val time: Float,
)

/** A sky node's pass, with where its node is in the space of the view and how long the effect has played. */
class VfxSkyDraw(val shader: String, val uniforms: VfxUniformValues, val position: Vector3f, val time: Float)

/**
 * Everything the playing effects draw this frame, sorted by how it is drawn.
 */
class VfxDrawList {
    internal val modelView = Matrix4f()
    val ribbons = ArrayList<VfxRibbonDraw>()
    val posts = ArrayList<VfxPostDraw>()
    val skies = ArrayList<VfxSkyDraw>()

    /** Decals of decal nodes and of models drawn this frame; drawn first, onto the scene alone. */
    val decals = ArrayList<DecalDraw>()

    val isEmpty: Boolean
        get() = ribbons.isEmpty() && posts.isEmpty() &&
                skies.isEmpty() && decals.isEmpty()

    internal val hasSurfaces get() = ribbons.isNotEmpty()

    internal fun supportsHdr(): Boolean = hasSurfaces && skies.isEmpty() && decals.isEmpty() &&
        ribbons.all { VfxGraphMaterials.isGraph(it.material.graph) && VfxGraphMaterials.program(it.material.graph) != null }

    val readsScene: Boolean get() = requiredSceneMask() != 0

    internal fun requiredSceneMask(): Int {
        var mask = if (decals.isEmpty()) 0 else GL_DEPTH_BUFFER_BIT
        for (ribbon in ribbons) {
            mask = mask or ribbon.sceneMask()
            if (mask == SceneTextureCopy.BOTH) break
        }
        return mask
    }

    val glows: Boolean get() = ribbons.any { it.needsGlow() }

    fun clear() {
        ribbons.clear()
        posts.clear()
        skies.clear()
        decals.clear()
    }
}
