package ru.hollowhorizon.hollowengine.client.vfx

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.render.RenderBucket
import ru.hollowhorizon.hollowengine.client.render.RenderBucketKey
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.RenderViewKey
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxView

/** View attribute key carrying the active [VfxView] for shader passes executed inside [RenderFrame]. */
val VFX_VIEW_KEY = RenderViewKey<VfxView>("hollowengine:vfx_view")

/** Collects bound VFX placements for a [RenderFrame]. */
class VfxRenderBucket : RenderBucket {
    val bindings = ArrayList<VfxBoneBinding>()

    override val isEmpty: Boolean get() = bindings.isEmpty()

    fun submit(frame: RenderFrame, effect: VfxEffect, sourcePlacement: Matrix4f): Matrix4f {
        if (!frame.isPreview) {
            bindings += VfxBoneBinding(effect, sourcePlacement)
            return sourcePlacement
        }
        val placement = Matrix4f()
        bindings += VfxBoneBinding(effect, placement)
        return placement
    }

    override fun transferTo(target: RenderFrame) {
        target.vfx().bindings.addAll(bindings)
    }

    override fun clear() {
        bindings.clear()
    }
}

val VFX_RENDER_BUCKET = RenderBucketKey("hollowengine:vfx", ::VfxRenderBucket)

fun RenderFrame.vfx(): VfxRenderBucket = bucket(VFX_RENDER_BUCKET)

fun RenderFrame.vfxOrNull(): VfxRenderBucket? = bucketOrNull(VFX_RENDER_BUCKET)
