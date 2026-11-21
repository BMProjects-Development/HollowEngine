package ru.hollowhorizon.hollowengine.client.decals

import ru.hollowhorizon.hollowengine.client.render.RenderBucket
import ru.hollowhorizon.hollowengine.client.render.RenderBucketKey
import ru.hollowhorizon.hollowengine.client.render.RenderFrame

/** Collects decal draws for a [RenderFrame]. */
class DecalRenderBucket : RenderBucket {
    val draws = ArrayList<DecalDraw>()
    private val keys = ArrayList<Any?>()

    override val isEmpty: Boolean get() = draws.isEmpty()

    fun add(draw: DecalDraw) {
        draws += draw
        keys += null
    }

    fun submit(frame: RenderFrame, key: Any, build: (isPreview: Boolean) -> DecalDraw) {
        if (frame.claim(key)) {
            draws += build(frame.isPreview)
            keys += key
        }
    }

    override fun transferTo(target: RenderFrame) {
        val dst = target.decals()
        for (i in draws.indices) {
            val key = keys[i]
            if (key != null && !target.claim(key)) continue
            dst.draws += draws[i]
            dst.keys += key
        }
    }

    override fun clear() {
        draws.clear()
        keys.clear()
    }
}

val DECAL_RENDER_BUCKET = RenderBucketKey("hollowengine:decals", ::DecalRenderBucket)

fun RenderFrame.decals(): DecalRenderBucket = bucket(DECAL_RENDER_BUCKET)

fun RenderFrame.decalsOrNull(): DecalRenderBucket? = bucketOrNull(DECAL_RENDER_BUCKET)
