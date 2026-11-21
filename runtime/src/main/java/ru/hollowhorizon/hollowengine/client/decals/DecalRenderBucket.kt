package ru.hollowhorizon.hollowengine.client.decals

import ru.hollowhorizon.hollowengine.client.render.RenderBucket
import ru.hollowhorizon.hollowengine.client.render.RenderBucketKey
import ru.hollowhorizon.hollowengine.client.render.RenderFrame

/** Collects decal draws for a [RenderFrame]. */
class DecalRenderBucket : RenderBucket {
    val draws = ArrayList<DecalDraw>()

    override val isEmpty: Boolean get() = draws.isEmpty()

    fun add(draw: DecalDraw) {
        draws += draw
    }

    override fun transferTo(target: RenderFrame) {
        target.decals().draws.addAll(draws)
    }

    override fun clear() {
        draws.clear()
    }
}

val DECAL_RENDER_BUCKET = RenderBucketKey("hollowengine:decals", ::DecalRenderBucket)

fun RenderFrame.decals(): DecalRenderBucket = bucket(DECAL_RENDER_BUCKET)

fun RenderFrame.decalsOrNull(): DecalRenderBucket? = bucketOrNull(DECAL_RENDER_BUCKET)
