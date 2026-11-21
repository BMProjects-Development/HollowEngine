package ru.hollowhorizon.hollowengine.common.scene

import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import java.util.UUID

/**
 * A component (or its client [ComponentLifecycle]) that submits draw data directly into a [RenderFrame].
 */
interface Renderable {
    val hasDraws: Boolean get() = true

    fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int)
}
