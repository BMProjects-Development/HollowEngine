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
    private val keys = ArrayList<Any>()

    override val isEmpty: Boolean get() = bindings.isEmpty()

    fun submit(frame: RenderFrame, source: VfxBoneBinding): Matrix4f? {
        if (!frame.claim(source)) return null
        keys += source
        if (!frame.isPreview) {
            bindings += source
            return source.placement
        }
        val placement = Matrix4f()
        bindings += VfxBoneBinding(source.instance, placement)
        return placement
    }

    override fun transferTo(target: RenderFrame) {
        val dst = target.vfx()
        for (i in bindings.indices) {
            val key = keys[i]
            if (!target.claim(key)) continue
            dst.bindings += bindings[i]
            dst.keys += key
        }
    }

    override fun clear() {
        bindings.clear()
        keys.clear()
    }
}

val VFX_RENDER_BUCKET = RenderBucketKey("hollowengine:vfx", ::VfxRenderBucket)

fun RenderFrame.vfx(): VfxRenderBucket = bucket(VFX_RENDER_BUCKET)

fun RenderFrame.vfxOrNull(): VfxRenderBucket? = bucketOrNull(VFX_RENDER_BUCKET)
