package ru.hollowhorizon.hollowengine.client.render

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.derivedStateOf
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticBatchKey
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticInstance
import ru.hollowhorizon.hollowengine.client.vfx.render.SceneTextureCopy
import ru.hollowhorizon.hollowengine.client.vfx.render.WorldEffects
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.extension
import java.util.UUID

/** Membership is shared by cameras showing the same presentation. Neither side owns the other. */
class WorldViewContext : AutoCloseable {
    private val connections = mutableStateListOf<WorldSceneConnection>()
    private val replaced = derivedStateOf { connections.mapNotNullTo(mutableSetOf()) { it.replaces } }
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

    internal fun replacements(): Set<UUID> = replaced.value

    override fun close() {
        closed = true
        snapshot().forEach(WorldSceneConnection::close)
    }
}

internal data class WorldStandIn(val scene: Scene, val npc: Boolean)

class WorldSceneBinding private constructor(val scene: Scene) : AutoCloseable {
    private val connections = mutableStateListOf<WorldSceneConnection>()
    private var replacements = emptyMap<UUID, WorldStandIn>()

    internal fun replaceEntities(next: Map<UUID, WorldStandIn>) {
        replacements = next
        connections.forEach { it.replaceEntities(next) }
    }

    fun attach(context: WorldViewContext): AutoCloseable = attach(context, null)

    internal fun attach(context: WorldViewContext, replaces: UUID?, npc: Boolean = false): AutoCloseable {
        check(!scene.isClosed) { "Scene is closed" }
        val connection = WorldSceneConnection(this, context, replaces, npc)
        context.connect(connection)
        connections.add(connection)
        if (replaces == null) connection.replaceEntities(replacements)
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

internal class WorldSceneConnection(
    val binding: WorldSceneBinding, private val context: WorldViewContext, val replaces: UUID?, val npc: Boolean,
) : AutoCloseable {
    private var children = emptyList<AutoCloseable>()

    fun replaceEntities(next: Map<UUID, WorldStandIn>) {
        children.forEach(AutoCloseable::close)
        children = next.map { (id, actor) -> WorldSceneBinding.of(actor.scene).attach(context, id, actor.npc) }
    }

    override fun close() {
        children.forEach(AutoCloseable::close)
        children = emptyList()
        context.disconnect(this)
        binding.disconnect(this)
    }
}

/** Immutable for one camera sample, shared by its color, shadow and effect passes. */
data class WorldViewVisibility(
    val viewer: Boolean = true,
    val otherPlayers: Boolean = true,
    val npcs: Boolean = true,
    val otherEntities: Boolean = true,
    val sceneObjects: Boolean = true,
    val excludedEntities: Set<UUID> = emptySet(),
) {
    fun shows(entity: Entity?): Boolean = when {
        this === ALL || entity == null -> true
        entity.uuid in excludedEntities -> false
        entity is LocalPlayer -> viewer
        entity is Player -> otherPlayers
        entity is NpcEntity -> npcs
        else -> otherEntities
    }

    companion object {
        val ALL = WorldViewVisibility()
    }
}

/** Reusable render-thread state. Multiple views can read one context, but never share pending draws. */
internal class WorldView(val context: WorldViewContext) : AutoCloseable {
    val id: UUID = UUID.randomUUID()
    val frame = RenderFrame()
    val entityFrame = RenderFrame(worldGeometry = true)
    val localFrame = RenderFrame(isPreview = true)
    val batches = linkedMapOf<StaticBatchKey, MutableList<StaticInstance>>()
    val effects = WorldEffects(this)
    val sceneTextures = SceneTextureCopy()
    val lights = WorldSceneLighting()
    var inLevel = false
    var visibility = WorldViewVisibility.ALL

    fun visibleScenes() = context.snapshot().filter { connection ->
        when {
            connection.replaces == null -> visibility.sceneObjects
            connection.npc -> visibility.npcs
            else -> visibility.otherEntities
        }
    }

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

    internal fun <T> withView(
        view: WorldView, visibility: WorldViewVisibility = WorldViewVisibility.ALL, draw: () -> T,
    ): T {
        val previous = auxiliary
        val previousVisibility = view.visibility
        val replaced = view.context.replacements()
        view.visibility = when {
            replaced.isEmpty() -> visibility
            visibility.excludedEntities.isEmpty() -> visibility.copy(excludedEntities = replaced)
            else -> visibility.copy(excludedEntities = visibility.excludedEntities + replaced)
        }
        auxiliary = view
        try {
            return draw()
        } finally {
            auxiliary = previous
            view.visibility = previousVisibility
            view.inLevel = false
            view.batches.clear()
            view.frame.clear()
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
