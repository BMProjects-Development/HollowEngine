package ru.hollowhorizon.hollowengine.client.vfx.render

import net.minecraft.util.Mth
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Quaternionf
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.DecalExtent
import ru.hollowhorizon.hollowengine.client.decals.decals
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.VfxBehaviorComponent
import ru.hollowhorizon.hollowengine.client.vfx.VfxColorSampler
import ru.hollowhorizon.hollowengine.client.vfx.VfxFloatSampler
import ru.hollowhorizon.hollowengine.client.vfx.VfxParticleLook
import ru.hollowhorizon.hollowengine.client.vfx.VfxRangeMode
import ru.hollowhorizon.hollowengine.client.vfx.VfxSamplers
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.MutableColor
import java.util.*

class VfxDecalNode(
    owner: SceneObject,
    componentId: UUID,
    spec: Decal,
) : VfxBehaviorComponent<Decal>(owner, componentId, spec) {
    private lateinit var colorSampler: VfxColorSampler
    private val colorScratch = MutableColor(1f, 1f, 1f, 1f)
    private lateinit var opacity: VfxFloatSampler
    private var boundEmissive: Boolean = spec.emissive

    /** The main world renderer publishes immutable projection dimensions for editor picking. */
    @Volatile
    internal var worldExtent: DecalExtent? = null

    override val readsLight: Boolean get() = !spec.emissive

    override fun requiresFullRebind(paths: Set<SchemaPath>?): Boolean =
        boundEmissive != spec.emissive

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
        boundEmissive = spec.emissive
        colorSampler = VfxSamplers.color(spec.color, expressions, salt = "color".hashCode())
        opacity = VfxSamplers.scalar(spec.opacity, expressions, 1f, VfxRangeMode.PER_PARTICLE)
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
        colorSampler.eval(context, colorScratch)
        val tint = with(colorScratch) { floatArrayOf(r, g, b, a * alpha) }
        return DecalDraw(owner, spec, matrix, light, tint, key)
    }

    override fun collect(into: VfxDrawList, placement: Matrix4f) {
        val source = parentEmitter
        if (source == null) {
            val host = runtime ?: return
            if (!hasDraws) return
            val matrix = worldMatrix.copyTo(Matrix4f()).mulLocal(placement)
            standalone(matrix, host.lightAt(position))?.let(into.decals::add)
            return
        }
        colorSampler.eval(context, colorScratch)
        val alpha = opacity.eval(context).coerceIn(0f, 1f)
        if (alpha <= 0f) return
        val particles = source.particles
        val look = look?.data ?: return
        val base = source.simToRender.copyTo(Matrix4f()).mulLocal(placement)
        val local = owner.localTransform.matrixF.copyTo(Matrix4f())
        for (slot in 0 until particles.count) {
            val at = slot * VfxParticleLook.STRIDE
            val spin = at + VfxParticleLook.ROTATION
            val size = at + VfxParticleLook.SIZE
            val color = at + VfxParticleLook.COLOR
            val matrix = Matrix4f(base)
                .translate(
                    particles.positionX[slot],
                    particles.positionY[slot],
                    particles.positionZ[slot],
                )
                .rotate(
                    Quaternionf().rotateZYX(
                        (look[spin + 2]) * Mth.DEG_TO_RAD,
                        (look[spin + 1]) * Mth.DEG_TO_RAD,
                        (look[spin]) * Mth.DEG_TO_RAD,
                    )
                )
                .scale(
                    look[size],
                    look[size + 1],
                    look[size + 2]
                )
                .mul(local)
            val tint = floatArrayOf(
                look[color] * colorScratch.r,
                look[color + 1] * colorScratch.g,
                look[color + 2] * colorScratch.b,
                look[color + 3] * colorScratch.a * alpha,
            )
            into.decals += DecalDraw(owner, spec, matrix, particles.light[slot], tint, carried = false)
        }
    }
}
