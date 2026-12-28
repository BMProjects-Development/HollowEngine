package ru.hollowhorizon.hollowengine.client.vfx.render

import org.joml.Matrix4f
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.DecalGround
import ru.hollowhorizon.hollowengine.client.render.SceneTextureCopy
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.vfx.VfxParticleLook
import ru.hollowhorizon.hollowengine.client.vfx.VfxParticles
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxRibbonDraw.Companion.STRIDE
import ru.hollowhorizon.hollowengine.common.models.MeshGeometry
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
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
 * The particles a renderer draws, and how they sit relative to it.
 *
 * Under an emitter, [offset], [spin] and [sizeScale] are the renderer node transform, applied to
 * each particle. A renderer on its own draws one particle of its own at the origin of [matrix],
 * which already carries its node frame.
 */
class VfxParticleBatch(
    val particles: VfxParticles,
    val look: FloatArray,
    /** Simulation space to the space of the view the batch is drawn with. */
    val matrix: Matrix4f,
    val uvColumns: Int = 1,
    val uvRows: Int = 1,
    val offset: Vec3f = Vec3f.ZERO,
    val spin: Vec3f = Vec3f.ZERO,
    val sizeScale: Vec3f = Vec3f.ONES,
    /** Multiplied into every particle color. */
    val tint: FloatArray = floatArrayOf(1f, 1f, 1f, 1f),
) {
    fun lookOf(slot: Int): Int = slot * VfxParticleLook.STRIDE
}

/** One plane renderer's worth of quads. */
class VfxQuadDraw(
    val material: VfxMaterialSpec,
    val facing: VfxFacing,
    val facingAxis: Vec3f,
    val batch: VfxParticleBatch,
    val uniforms: VfxUniformValues?,
)

sealed interface MeshDraw {
    val material: VfxMaterialSpec
    val geometry: MeshGeometry
    val count: Int
    val uniforms: VfxUniformValues? get() = null
}

internal class SceneMeshDraw(
    override val material: VfxMaterialSpec,
    override val geometry: MeshGeometry,
    val color: Color,
) : MeshDraw {
    val matrix = Matrix4f()
    var light = 0
    override val count: Int get() = 1
}

/** Instances of a built-in mesh supplied by an emitter. */
class VfxMeshDraw(
    override val material: VfxMaterialSpec,
    override val geometry: MeshGeometry,
    val batch: VfxParticleBatch,
    override val uniforms: VfxUniformValues?,
    val alignToVelocity: Boolean = false,
) : MeshDraw {
    override val count: Int get() = batch.particles.count
}

/** One model renderer's worth of model instances. */
class VfxModelDraw(
    val spec: VfxModelSpec,
    val model: ClientModelMount,
    val batch: VfxParticleBatch,
)

/**
 * Ribbons of one trail or beam node: strips of points, already in the space of the view.
 *
 * Each point is [STRIDE] floats: position, half width, color, the texture coordinate along the
 * ribbon, and the packed light.
 */
class VfxRibbonDraw(
    val material: VfxMaterialSpec,
    val uniforms: VfxUniformValues?,
    val points: FloatArray,
    /** Start point and point count of every strip, in pairs. */
    val strips: IntArray,
    val stripCount: Int,
    /** Whether the texture coordinate along the ribbon runs past 1, so the texture has to repeat. */
    val repeat: Boolean,
) {
    companion object {
        const val STRIDE = 10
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
    val quads = ArrayList<VfxQuadDraw>()
    val meshes = ArrayList<MeshDraw>()
    val models = ArrayList<VfxModelDraw>()
    val ribbons = ArrayList<VfxRibbonDraw>()
    val posts = ArrayList<VfxPostDraw>()
    val skies = ArrayList<VfxSkyDraw>()

    /** Decals of decal nodes and of models drawn this frame; drawn first, onto the scene alone. */
    val decals = ArrayList<DecalDraw>()

    val isEmpty: Boolean
        get() = quads.isEmpty() && meshes.isEmpty() && models.isEmpty() && ribbons.isEmpty() && posts.isEmpty() &&
                skies.isEmpty() && decals.isEmpty()

    internal val hasSurfaces get() = meshes.isNotEmpty() || ribbons.isNotEmpty() || quads.isNotEmpty()

    internal fun supportsHdr(): Boolean {
        fun ready(material: VfxMaterialSpec, surface: VfxSurface): Boolean {
            val location = material.shader ?: return VfxGraphMaterials.engine(surface) != null
            return VfxGraphMaterials.isGraph(location) && VfxGraphMaterials.program(location, surface) != null
        }
        return hasSurfaces && skies.isEmpty() && decals.isEmpty() &&
                meshes.all { ready(it.material, VfxSurface.MESH) } &&
                ribbons.all { ready(it.material, VfxSurface.RIBBON) } &&
                quads.all { ready(it.material, VfxSurface.PLANE) }
    }

    val readsScene: Boolean get() = requiredSceneMask() != 0

    internal fun requiredSceneMask(): Int {
        var mask = 0
        forEachMaterial {
            mask = mask or it.sceneMask()
            if (mask == SceneTextureCopy.BOTH) return mask
        }
        return mask
    }

    /** Whether any surface glows, which is what the glow pass is drawn for. */
    val glows: Boolean
        get() = quads.any { it.material.needsGlow(it.uniforms) } ||
                meshes.any { it.material.needsGlow(it.uniforms) } ||
                ribbons.any { it.material.needsGlow(it.uniforms) }

    private inline fun forEachMaterial(visit: (VfxMaterialSpec) -> Unit) {
        for (i in quads.indices) visit(quads[i].material)
        for (i in meshes.indices) visit(meshes[i].material)
        for (i in ribbons.indices) visit(ribbons[i].material)
    }

    fun clear() {
        quads.clear()
        meshes.clear()
        models.clear()
        ribbons.clear()
        posts.clear()
        skies.clear()
        decals.clear()
    }
}
