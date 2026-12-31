package ru.hollowhorizon.hollowengine.client.render.lighting

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.joml.Matrix3f
import org.joml.Matrix3fc
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3d
import org.joml.Vector3dc
import org.joml.Vector3fc
import ru.hollowhorizon.hollowengine.client.decals.SceneDecal
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.ShadowStatistics
import ru.hollowhorizon.hollowengine.common.config.HollowEngineConfig
import ru.hollowhorizon.hollowengine.common.config.LocalShadowQuality
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderTickEvent
import ru.hollowhorizon.hollowengine.common.scene.LocalSceneScope
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace

internal class SceneLightFrame(
    val eye: Vector3dc,
    var revision: Long, val viewMatrix: Matrix4fc, val projection: Matrix4fc,
    val lights: List<SceneLight>, val sky: SkyLight?,
    val studio: Boolean, val debug: ClusterDebug, val collectionNanos: Long,
    val buffers: ClusteredLightBuffers, val shadowQuality: LocalShadowQuality,
    val decals: List<SceneDecal> = emptyList(),
) {
    val viewToWorld: Matrix3fc by lazy(LazyThreadSafetyMode.NONE) { Matrix3f().set(viewMatrix).invert() }
}

/** Render-thread snapshot of the active camera. Empty outside a world or local scene pass. */
@ClientOnly
object SceneLights {
    var debug by mutableStateOf(ClusterDebug.OFF)
    val statistics: ClusterStatistics get() = WorldViews.primary.lightBuffers.statistics
    val shadowStatistics: ShadowStatistics get() = WorldViews.primary.lightBuffers.shadows.statistics

    private val identity = Matrix4f()
    private val identityBasis = Matrix3f()
    private var nextRevision = 0L
    private val frame get() = WorldViews.current.sceneLights

    val active: Boolean get() = frame != null
    val revision: Long get() = frame?.revision ?: 0L

    /** Maps camera-relative positions to view space. */
    val viewMatrix: Matrix4fc get() = frame?.viewMatrix ?: identity
    internal val viewToWorld: Matrix3fc get() = frame?.viewToWorld ?: identityBasis

    /** Only valid for the active view and frame. */
    val current: List<SceneLight> get() = frame?.lights ?: emptyList()

    internal val sky get() = frame?.sky

    /** Local viewports and standalone UI portraits have no world lighting environment. */
    internal val studio get() = frame?.studio ?: true

    /** A host may bind a terrain shader before the first solid draw and before the atlas is ready. */
    internal fun shadowsReady(frame: SceneLightFrame) {
        frame.revision = ++nextRevision
    }

    internal fun publish(
        collector: SceneLightCollector, sky: SkyLight?, studio: Boolean = false,
        buffers: ClusteredLightBuffers = WorldViews.current.lightBuffers,
    ) {
        val frame = SceneLightFrame(
            collector.eye,
            ++nextRevision, Matrix4f(collector.view), Matrix4f(collector.projection), collector.finish(),
            sky, studio, if (HollowEngineConfig.debugMode) debug else ClusterDebug.OFF,
            collector.collectionNanos, buffers, collector.shadowQuality, collector.finishDecals(),
        )
        buffers.begin(frame)
        WorldViews.current.sceneLights = frame
    }

    /** Shaders used for GUI entities may be bound outside the level pass. */
    @SubscribeEvent
    fun endFrame(event: RenderTickEvent.Post) {
        WorldViews.primary.lightBuffers.restore()
    }

    internal fun preview(
        scene: Scene?, scope: LocalSceneScope?, eye: Vector3fc, view: Matrix4fc, projection: Matrix4fc,
    ): AutoCloseable {
        val owner = WorldViews.current
        val previous = owner.sceneLights
        val relative = Matrix4f(view).setTranslation(0f, 0f, 0f)
        val buffers = previous?.buffers?.nested() ?: owner.lightBuffers
        val collector = SceneLightCollector(Vector3d(eye), relative, projection, buffers.pool, LocalShadowQuality.OFF, preview = true)
        if (scene != null) collector.collect(scene, SceneWorldSpace.IDENTITY, scope)
        publish(collector, sky = null, studio = true, buffers = buffers)
        return AutoCloseable {
            owner.sceneLights = previous
            buffers.restore()
        }
    }
}
