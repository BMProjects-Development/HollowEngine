package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.Matrix3f
import org.joml.Matrix3fc
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3d
import org.joml.Vector3fc
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.common.scene.LocalSceneScope
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace

internal class SceneLightFrame(
    val revision: Long, val viewMatrix: Matrix4fc, val lights: List<SceneLight>, val sky: SkyLight?,
    val studio: Boolean,
) {
    val viewToWorld: Matrix3fc by lazy(LazyThreadSafetyMode.NONE) { Matrix3f().set(viewMatrix).invert() }
}

/** Render-thread snapshot of the active camera. Empty outside a world or local scene pass. */
object SceneLights {
    private val identity = Matrix4f()
    private val identityBasis = Matrix3f()
    private var nextRevision = 0L
    private val frame get() = WorldViews.current.sceneLights

    val active: Boolean get() = frame != null
    val revision: Long get() = frame?.revision ?: 0L

    /** Maps camera-relative positions to view space. */
    val viewMatrix: Matrix4fc get() = frame?.viewMatrix ?: identity
    internal val viewToWorld: Matrix3fc get() = frame?.viewToWorld ?: identityBasis

    /** In descending order of estimated contribution, with stable ties. */
    val current: List<SceneLight> get() = frame?.lights ?: emptyList()

    internal val sky get() = frame?.sky

    /** Local viewports and standalone UI portraits have no world lighting environment. */
    internal val studio get() = frame?.studio ?: true

    internal fun publish(viewMatrix: Matrix4fc, collector: SceneLightCollector, sky: SkyLight?, studio: Boolean = false) {
        WorldViews.current.sceneLights = SceneLightFrame(++nextRevision, Matrix4f(viewMatrix), collector.sorted(), sky, studio)
    }

    internal fun preview(
        scene: Scene?, scope: LocalSceneScope?, eye: Vector3fc, view: Matrix4fc, projection: Matrix4fc,
    ): AutoCloseable {
        val owner = WorldViews.current
        val previous = owner.sceneLights
        val relative = Matrix4f(view).setTranslation(0f, 0f, 0f)
        val collector = SceneLightCollector(Vector3d(eye), relative, projection)
        if (scene != null) collector.collect(scene, SceneWorldSpace.IDENTITY, scope)
        publish(relative, collector, sky = null, studio = true)
        return AutoCloseable { owner.sceneLights = previous }
    }
}
