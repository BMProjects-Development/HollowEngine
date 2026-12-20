package ru.hollowhorizon.hollowengine.client.render

import androidx.compose.runtime.mutableStateListOf
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.world.level.Level
import java.util.UUID
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticBatchKey
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticInstance
import ru.hollowhorizon.hollowengine.client.vfx.render.SceneTextureCopy
import ru.hollowhorizon.hollowengine.client.vfx.render.WorldEffects
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.extension

/** Membership is shared by cameras showing the same presentation. Neither side owns the other. */
class WorldViewContext : AutoCloseable {
    private val connections = mutableStateListOf<WorldSceneConnection>()
    private var closed = false

    internal fun connect(connection: WorldSceneConnection) {
        check(!closed) { "World view context is closed" }
        check(connections.none { it.binding === connection.binding }) { "Scene is already attached to this context" }
        connections.add(connection)
    }

    internal fun disconnect(connection: WorldSceneConnection) {
        connections.remove(connection)
    }

    internal fun snapshot() = connections.toList()

    override fun close() {
        closed = true
        snapshot().forEach(WorldSceneConnection::close)
    }
}

class WorldSceneBinding private constructor(val scene: Scene) : AutoCloseable {
    private val connections = mutableStateListOf<WorldSceneConnection>()

    fun attach(context: WorldViewContext): AutoCloseable {
        check(!scene.isClosed) { "Scene is closed" }
        val connection = WorldSceneConnection(this, context)
        context.connect(connection)
        connections.add(connection)
        return connection
    }

    internal fun disconnect(connection: WorldSceneConnection) {
        connections.remove(connection)
    }

    override fun close() = connections.toList().forEach(WorldSceneConnection::close)

    companion object {
        fun of(scene: Scene): WorldSceneBinding {
            require(scene.context.side == LogicalSide.CLIENT && !scene.isClosed)
            return scene.extension { WorldSceneBinding(scene) }
        }
    }
}

internal class WorldSceneConnection(val binding: WorldSceneBinding, private val context: WorldViewContext) : AutoCloseable {
    override fun close() {
        context.disconnect(this)
        binding.disconnect(this)
    }
}

/** Reusable render-thread state. Multiple views can read one context, but never share pending draws. */
internal class WorldView(val context: WorldViewContext) : AutoCloseable {
    val id: UUID = UUID.randomUUID()
    val frame = RenderFrame()
    val entityFrame = RenderFrame(worldGeometry = true)
    val localFrame = RenderFrame(isPreview = true)
    val batches = linkedMapOf<StaticBatchKey, MutableList<StaticInstance>>()
    val effects = WorldEffects()
    val sceneTextures = SceneTextureCopy()
    val lights = WorldSceneLighting()
    var inLevel = false

    override fun close() {
        frame.clear()
        lights.clear()
        entityFrame.clear()
        localFrame.clear()
        batches.clear()
        effects.close()
        sceneTextures.close()
    }
}

/** Only the render thread enters a view. Auxiliary cameras restore the caller even on render failure. */
object WorldViews {
    private var level: ClientLevel? = null
    internal var primary = WorldView(WorldViewContext())
        private set
    private var auxiliary: WorldView? = null
    internal val current get() = auxiliary ?: primary

    fun game(level: ClientLevel): WorldViewContext {
        val previous = this.level
        if (previous != null && previous !== level) release(previous)
        this.level = level
        return primary.context
    }

    internal fun <T> withView(view: WorldView, draw: () -> T): T {
        val previous = auxiliary
        auxiliary = view
        try {
            return draw()
        } finally {
            view.inLevel = false
            view.batches.clear()
            view.frame.clear()
            auxiliary = previous
        }
    }

    internal fun release(unloaded: Level? = null) {
        if (unloaded != null && level != null && unloaded !== level) return
        primary.context.close()
        primary.close()
        primary = WorldView(WorldViewContext())
        level = null
    }
}
