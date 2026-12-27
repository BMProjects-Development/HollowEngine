package ru.hollowhorizon.hollowengine.client.decals

import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.render.RenderManager
import ru.hollowhorizon.hollowengine.client.render.SceneTextureCopy
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage

/** The same camera's depth before entities and at the time its decals are drawn. */
internal class DecalDepth : AutoCloseable {
    val scene = SceneTextureCopy()
    val blocks = SceneTextureCopy()
    private var requested = false

    /** A preview camera can skip game frames between two draws. */
    fun requestBlocks() {
        requested = true
    }

    fun consumeRequest(): Boolean {
        val capture = requested
        requested = false
        return capture
    }

    val blocksReady: Boolean
        get() = blocks.depthTexture != 0 && blocks.width == scene.width && blocks.height == scene.height

    override fun close() {
        requested = false
        scene.close()
        blocks.close()
    }
}

@ClientOnly
internal object DecalDepthCapture {
    private val viewport = IntArray(4)

    @SubscribeEvent
    fun onRenderLevel(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_SKY && event.stage != RenderStage.AFTER_CUTOUT_BLOCKS) return
        if (RenderManager.isShadowPass) return
        val depth = WorldViews.current.decalDepth
        depth.blocks.invalidate()
        if (event.stage != RenderStage.AFTER_CUTOUT_BLOCKS || !depth.consumeRequest()) return
        GL33.glGetIntegerv(GL33.GL_VIEWPORT, viewport)
        depth.blocks.captureBound(viewport, GL33.GL_DEPTH_BUFFER_BIT)
    }
}
