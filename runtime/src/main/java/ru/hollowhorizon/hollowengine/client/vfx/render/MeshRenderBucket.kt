package ru.hollowhorizon.hollowengine.client.vfx.render

import ru.hollowhorizon.hollowengine.client.render.RenderBucket
import ru.hollowhorizon.hollowengine.client.render.RenderBucketKey
import ru.hollowhorizon.hollowengine.client.render.RenderFrame

/** Collects instanced mesh draws shared by scene mesh components and VFX emitters in a [RenderFrame]. */
class MeshRenderBucket : RenderBucket {
    val draws = ArrayList<MeshDraw>()
    private val keys = ArrayList<Any?>()

    override val isEmpty: Boolean get() = draws.isEmpty()

    internal fun submit(frame: RenderFrame, key: Any, draw: SceneMeshDraw): SceneMeshDraw? {
        if (!frame.claim(key)) return null
        val submitted = if (frame.viewToPreview == null) draw else SceneMeshDraw(draw.material, draw.geometry, draw.color)
        draws += submitted
        keys += key
        return submitted
    }

    override fun transferTo(target: RenderFrame) {
        val dst = target.meshes()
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

val MESH_RENDER_BUCKET = RenderBucketKey("hollowengine:meshes", ::MeshRenderBucket)

fun RenderFrame.meshes(): MeshRenderBucket = bucket(MESH_RENDER_BUCKET)

fun RenderFrame.meshesOrNull(): MeshRenderBucket? = bucketOrNull(MESH_RENDER_BUCKET)
