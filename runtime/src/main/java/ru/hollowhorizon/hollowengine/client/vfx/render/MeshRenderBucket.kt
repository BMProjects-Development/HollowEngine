package ru.hollowhorizon.hollowengine.client.vfx.render

import ru.hollowhorizon.hollowengine.client.render.RenderBucket
import ru.hollowhorizon.hollowengine.client.render.RenderBucketKey
import ru.hollowhorizon.hollowengine.client.render.RenderFrame

/** Collects instanced mesh draws shared by scene mesh components and VFX emitters in a [RenderFrame]. */
class MeshRenderBucket : RenderBucket {
    val draws = ArrayList<MeshDraw>()

    override val isEmpty: Boolean get() = draws.isEmpty()

    internal fun submit(frame: RenderFrame, draw: SceneMeshDraw): SceneMeshDraw {
        val submitted = if (frame.viewToPreview == null) draw else SceneMeshDraw(draw.material, draw.geometry, draw.color)
        draws += submitted
        return submitted
    }

    override fun transferTo(target: RenderFrame) {
        target.meshes().draws.addAll(draws)
    }

    override fun clear() {
        draws.clear()
    }
}

val MESH_RENDER_BUCKET = RenderBucketKey("hollowengine:meshes", ::MeshRenderBucket)

fun RenderFrame.meshes(): MeshRenderBucket = bucket(MESH_RENDER_BUCKET)

fun RenderFrame.meshesOrNull(): MeshRenderBucket? = bucketOrNull(MESH_RENDER_BUCKET)
