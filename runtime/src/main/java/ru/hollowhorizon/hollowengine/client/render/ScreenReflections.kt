package ru.hollowhorizon.hollowengine.client.render

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.lwjgl.opengl.GL33.GL_LINEAR
import org.lwjgl.opengl.GL33.GL_VIEWPORT
import org.lwjgl.opengl.GL33.glGetIntegerv
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ShaderVariants
import ru.hollowhorizon.hollowengine.client.utils.shouldOverrideShaders
import ru.hollowhorizon.hollowengine.common.config.HollowEngineConfig
import ru.hollowhorizon.hollowengine.common.config.ScreenReflectionQuality

/** One snapshot per world camera. Only the entity flush can read it, including standalone meshes. */
internal class ScreenReflections : AutoCloseable {
    val scene = SceneTextureCopy(GL_LINEAR)
    val inverseProjection = Matrix4f()
    private val viewport = IntArray(4)
    var quality = ScreenReflectionQuality.OFF
        private set
    val steps get() = if (scene.depthTexture != 0) quality.steps else 0

    fun prepare(view: WorldView, projection: Matrix4fc) {
        quality = HollowEngineConfig.screenSpaceReflections
        if (quality == ScreenReflectionQuality.OFF || !view.visibility.world || shouldOverrideShaders()) {
            close()
            return
        }
        val readsScene = ShaderVariants.vanillaSceneReader ?: return
        if (!view.batches.anyOpaqueMaterial(readsScene)) return
        projection.invert(inverseProjection)
        if (!inverseProjection.isFinite) return
        glGetIntegerv(GL_VIEWPORT, viewport)
        scene.captureBound(viewport)
    }

    fun invalidate() {
        quality = ScreenReflectionQuality.OFF
        scene.invalidate()
    }

    override fun close() {
        invalidate()
        scene.close()
    }
}
