package ru.hollowhorizon.hollowengine.client.decals

import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.UUID

/** Client-side lifecycle and [Renderable] for a [Decal] component on a [SceneObject]. */
internal class ClientDecal(
    val owner: SceneObject,
    val id: UUID,
    private var spec: Decal,
) : ComponentLifecycle, Renderable {
    private var active = false

    override val hasDraws: Boolean get() = active

    override fun activate() {
        active = true
        SceneRenderables.register(owner, id, this)
    }

    override fun change(value: Any) {
        val next = value as? Decal ?: return
        spec = next
    }

    override fun suspend() {
        active = false
        SceneRenderables.unregister(owner, id)
    }

    override fun remove() {
        active = false
        SceneRenderables.unregister(owner, id)
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!active || !owner.isActive || !owner.visibleInHierarchy) return
        val placement = owner.worldTransform.copyTo(Matrix4f()).mulLocal(sceneToView)
        val key = if (frame.isPreview) {
            val bone = if (owner.modelSource != null) owner.poseName else ""
            "$bone/$id"
        } else null
        frame.decals().add(DecalDraw(spec, placement, light, key = key))
    }
}
