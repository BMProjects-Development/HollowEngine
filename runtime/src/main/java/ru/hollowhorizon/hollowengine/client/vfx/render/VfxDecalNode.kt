package ru.hollowhorizon.hollowengine.client.vfx.render

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector4f
import org.joml.Vector4fc
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.DecalExtent
import ru.hollowhorizon.hollowengine.client.decals.decals
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.decals.ProjectedDecals
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.ParticlePath
import ru.hollowhorizon.hollowengine.client.vfx.VfxBehaviorComponent
import ru.hollowhorizon.hollowengine.client.vfx.VfxParticleLook
import ru.hollowhorizon.hollowengine.client.vfx.isFullUvWindow
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.UUID

class VfxDecalNode(
    owner: SceneObject,
    componentId: UUID,
    spec: Decal,
) : VfxBehaviorComponent<Decal>(owner, componentId, spec) {
    /** Published by the main render view, read by editor picking. */
    @Volatile
    internal var worldExtent: DecalExtent? = null

    // Clustered decals inherit receiver lighting. Only the fallback needs a packed particle light.
    override val readsLight get() = parentEmitter == null
    internal var path: ParticlePath? = null
    private var look: VfxParticleLook? = null
    override val rendersDraws get() = true

    override fun close() {
        look?.let { parentEmitter?.removeLook(it) }
        look = null
    }

    override fun onBind() {
        close()
        parentEmitter?.let { source ->
            look = VfxParticleLook(spec.particle, this, source.particles).also(source::addLook)
        }
        onParametersChanged()
    }

    override fun onParametersChanged() {
        worldExtent = null
        look?.updateSpec(spec.particle, this)
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!hasDraws || (!frame.isPreview && frame.worldGeometry && ProjectedDecals.active())) return
        val matrix = owner.worldTransform.copyTo(Matrix4f()).mulLocal(sceneToView)
        val key = if (frame.isPreview) {
            val bone = if (owner.modelSource != null) owner.poseName else ""
            "$bone/$id"
        } else null
        frame.decals().add(DecalDraw(owner, spec, matrix, light, key = key))
    }

    /** The matrix and color are borrowed until the next particle. */
    internal fun forEachParticle(
        base: Matrix4fc, view: Matrix4fc, visit: (Int, Matrix4f, Vector4fc, Vector4fc?) -> Unit,
    ) {
        val path = path ?: return
        val look = look ?: return
        if (!isNodeActive || !path.visible(componentId) || path.count == 0) return
        val placement = Matrix4f()
        path.forEach(base, view, look) { index, matrix, color, uv ->
            if (color.w() <= 0f || !color.isFinite || !uv.isFinite || uv.z() == 0f || uv.w() == 0f) return@forEach
            visit(index, base.mul(matrix, placement), color, if (uv.isFullUvWindow) null else Vector4f(uv))
        }
    }

    override fun collect(into: VfxDrawList, placement: Matrix4f) {
        val host = runtime ?: return
        val source = parentEmitter
        if (source == null) {
            if (!hasDraws) return
            val matrix = worldMatrix.copyTo(Matrix4f()).mulLocal(placement)
            into.decals += DecalDraw(owner, spec, matrix, host.lightAt(position))
            return
        }
        val base = source.simToRender.copyTo(Matrix4f()).mulLocal(placement)
        forEachParticle(base, into.modelView) { index, matrix, color, uv ->
            val tint = floatArrayOf(color.x(), color.y(), color.z(), color.w())
            into.decals += DecalDraw(owner, spec, Matrix4f(matrix), host.lightAt(source, index), tint, uv = uv)
        }
    }
}
