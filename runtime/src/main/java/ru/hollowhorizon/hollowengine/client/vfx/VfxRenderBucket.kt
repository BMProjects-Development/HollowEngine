package ru.hollowhorizon.hollowengine.client.vfx

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.render.RenderBucket
import ru.hollowhorizon.hollowengine.client.render.RenderBucketKey
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.RenderViewKey
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxView

/** View attribute key carrying the active [VfxView] for shader passes executed inside [RenderFrame]. */
val VFX_VIEW_KEY = RenderViewKey<VfxView>("hollowengine:vfx_view")

/** Collects standalone VFX behavior placements for a [RenderFrame]. */
class VfxRenderBucket : RenderBucket {
    val entries = ArrayList<VfxRenderEntry>()

    override val isEmpty: Boolean get() = entries.isEmpty()

    fun submit(frame: RenderFrame, behavior: VfxBehaviorComponent<*>, sourcePlacement: Matrix4f): Matrix4f {
        if (!frame.isPreview) {
            entries += VfxRenderEntry(behavior, sourcePlacement)
            return sourcePlacement
        }
        val placement = Matrix4f()
        entries += VfxRenderEntry(behavior, placement)
        return placement
    }

    override fun transferTo(target: RenderFrame) {
        target.vfx().entries.addAll(entries)
    }

    override fun clear() {
        entries.clear()
    }
}

val VFX_RENDER_BUCKET = RenderBucketKey("hollowengine:vfx", ::VfxRenderBucket)

fun RenderFrame.vfx(): VfxRenderBucket = bucket(VFX_RENDER_BUCKET)

fun RenderFrame.vfxOrNull(): VfxRenderBucket? = bucketOrNull(VFX_RENDER_BUCKET)
