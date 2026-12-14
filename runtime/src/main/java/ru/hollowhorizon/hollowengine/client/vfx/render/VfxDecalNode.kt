package ru.hollowhorizon.hollowengine.client.vfx.render

import net.minecraft.util.Mth
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Quaternionf
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.decals
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.VfxFloatSampler
import ru.hollowhorizon.hollowengine.client.vfx.VfxParticleLook
import ru.hollowhorizon.hollowengine.client.vfx.VfxRangeMode
import ru.hollowhorizon.hollowengine.client.vfx.VfxSamplers
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.*

class VfxDecalNode(
    owner: SceneObject,
    componentId: UUID,
    spec: Decal,
) : VfxRendererNode<Decal>(owner, componentId, spec) {
    override val tintValue get() = spec.tint
    private lateinit var opacity: VfxFloatSampler
    private var boundEmissive: Boolean = spec.emissive

    override val readsLight: Boolean get() = !spec.emissive

    override fun requiresFullRebind(paths: Set<SchemaPath>?): Boolean =
        boundEmissive != spec.emissive

    override fun bindRenderer() {
        boundEmissive = spec.emissive
        opacity = VfxSamplers.scalar(spec.opacityMultiplier, expressions, 1f, VfxRangeMode.PER_PARTICLE)
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!hasDraws) return
        val matrix = owner.worldTransform.copyTo(Matrix4f()).mulLocal(sceneToView)
        val key = if (frame.isPreview) {
            val bone = if (owner.modelSource != null) owner.poseName else ""
            "$bone/$id"
        } else null
        standalone(matrix, light, key)?.let { frame.decals().add(it) }
    }

    private fun standalone(matrix: Matrix4f, light: Int, key: String? = null): DecalDraw? {
        val alpha = opacity.eval(context).coerceIn(0f, 1f)
        if (alpha <= 0f) return null
        val tint = sampleTint()
        tint[3] *= alpha
        return DecalDraw(spec, matrix, light, tint, key)
    }

    override fun collect(into: VfxDrawList, placement: Matrix4f) {
        if (source == null) {
            val host = runtime ?: return
            if (!hasDraws) return
            val matrix = worldMatrix.copyTo(Matrix4f()).mulLocal(placement)
            standalone(matrix, host.lightAt(position))?.let(into.decals::add)
            return
        }
        val batch = batch(placement) ?: return
        val alpha = opacity.eval(context).coerceIn(0f, 1f)
        if (alpha <= 0f) return
        val particles = batch.particles
        val look = batch.look
        for (slot in 0 until particles.count) {
            val at = batch.lookOf(slot)
            val spin = at + VfxParticleLook.ROTATION
            val size = at + VfxParticleLook.SIZE
            val color = at + VfxParticleLook.COLOR
            val matrix = Matrix4f(batch.matrix)
                .translate(
                    particles.positionX[slot] + batch.offset.x,
                    particles.positionY[slot] + batch.offset.y,
                    particles.positionZ[slot] + batch.offset.z,
                )
                .rotate(
                    Quaternionf().rotateZYX(
                        (look[spin + 2] + batch.spin.z) * Mth.DEG_TO_RAD,
                        (look[spin + 1] + batch.spin.y) * Mth.DEG_TO_RAD,
                        (look[spin] + batch.spin.x) * Mth.DEG_TO_RAD,
                    )
                )
                .scale(
                    look[size] * batch.sizeScale.x,
                    look[size + 1] * batch.sizeScale.y,
                    look[size + 2] * batch.sizeScale.z
                )
            val tint = floatArrayOf(
                look[color] * batch.tint[0],
                look[color + 1] * batch.tint[1],
                look[color + 2] * batch.tint[2],
                look[color + 3] * batch.tint[3] * alpha,
            )
            into.decals += DecalDraw(spec, matrix, particles.light[slot], tint, carried = false)
        }
    }
}
