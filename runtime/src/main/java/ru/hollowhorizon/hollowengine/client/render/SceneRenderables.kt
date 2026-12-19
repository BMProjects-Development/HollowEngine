package ru.hollowhorizon.hollowengine.client.render

import net.minecraft.client.renderer.LightTexture
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.SceneComponentKey
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.*

/** Per-scene registry populated by active client [Renderable] lifecycles. */
internal class SceneRenderables {
    private val entries = LinkedHashMap<SceneComponentKey, Renderable>()

    val hasDraws: Boolean
        get() = entries.values.any { it.hasDraws }

    fun register(owner: SceneObject, id: UUID, renderable: Renderable) {
        entries[SceneComponentKey(owner, id)] = renderable
    }

    fun unregister(owner: SceneObject, id: UUID) {
        entries.remove(SceneComponentKey(owner, id))
    }

    fun collect(frame: RenderFrame, sceneToView: Matrix4fc, light: Int, sample: ((SceneObject) -> Int)? = null) {
        if (entries.isEmpty()) return
        for ((key, renderable) in entries) {
            if (renderable.hasDraws) renderable.collect(key.owner, key.id, frame, sceneToView, sample?.invoke(key.owner) ?: light)
        }
    }

    companion object {
        fun ofOrNull(scene: Scene): SceneRenderables? = scene.extensionOrNull()

        fun register(owner: SceneObject, id: UUID, renderable: Renderable) {
            if (owner.scene.isClosed) return
            val scope = owner.spatialScope
            val registry = if (scope == null) owner.scene.extension(::SceneRenderables)
                else scope.extensionOrNull(SceneRenderables::class) ?: return
            registry.register(owner, id, renderable)
        }

        fun unregister(owner: SceneObject, id: UUID) {
            val scope = owner.spatialScope
            val registry = if (scope == null) ofOrNull(owner.scene) else scope.extensionOrNull(SceneRenderables::class)
            registry?.unregister(owner, id)
        }
    }
}

val Scene.hasDraws: Boolean
    get() = SceneRenderables.ofOrNull(this)?.hasDraws == true || (context as? ClientSceneContext)?.hasDrawSystems == true

fun Scene.collectDraws(
    frame: RenderFrame, sceneToView: Matrix4fc, light: Int = LightTexture.FULL_BRIGHT,
    sample: ((SceneObject) -> Int)? = null,
) {
    (context as? ClientSceneContext)?.collectDrawSystems(frame, sceneToView, light)
    SceneRenderables.ofOrNull(this)?.collect(frame, sceneToView, light, sample)
}
