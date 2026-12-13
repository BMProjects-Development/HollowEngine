package ru.hollowhorizon.hollowengine.client.decals

import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseName
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.UUID

/** Client-side [Renderable] implementation of [Decal]. */
internal class ClientDecal : Decal(), Renderable {
    override val hasDraws: Boolean get() = isActive

    override fun onEnable() {
        SceneRenderables.register(owner as SceneObject, componentId, this)
    }

    override fun onDisable() {
        SceneRenderables.unregister(owner as SceneObject, componentId)
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!isActive || !owner.isActive || !owner.isVisible) return
        val placement = owner.worldTransform.copyTo(Matrix4f()).mulLocal(sceneToView)
        val key = if (frame.isPreview) {
            val bone = if (owner.modelSource != null) owner.poseName else ""
            "$bone/$id"
        } else null
        frame.decals().add(DecalDraw(this, placement, light, key = key))
    }
}
