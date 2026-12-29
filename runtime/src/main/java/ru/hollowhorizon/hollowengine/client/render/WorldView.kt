package ru.hollowhorizon.hollowengine.client.render

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.minecraft.Util
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.player.LocalPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import ru.hollowhorizon.hollowengine.client.decals.DecalDepth
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.ModelDrawQueue
import ru.hollowhorizon.hollowengine.client.render.lighting.ClusteredLightBuffers
import ru.hollowhorizon.hollowengine.client.render.lighting.shadow.LocalShadows
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLightFrame
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.client.shadergraph.WorldPostInputs
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxGlow
import ru.hollowhorizon.hollowengine.client.vfx.render.WorldEffects
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

/** Membership is shared by cameras showing the same presentation. Neither side owns the other. */
class WorldViewContext : AutoCloseable {
    private val connections = mutableStateListOf<WorldSceneConnection>()
    private val replaced = derivedStateOf { connections.mapNotNullTo(mutableSetOf()) { it.replaces } }
    private val hiddenByCopies by derivedStateOf {
        buildSet {
            for (connection in connections) if (connection.replaces == null) addAll(connection.binding.hiddenOriginals)
        }
    }
    internal val gameVisibility by derivedStateOf { visibility(WorldViewVisibility.ALL) }
    private var closed = false

    internal fun visibility(filter: WorldViewVisibility): WorldViewVisibility {
        val originals = if (filter.sceneObjects) hiddenByCopies else emptySet()
        val actors = replacements()
        if (originals.isEmpty() && actors.isEmpty()) return filter
        return filter.copy(excludedEntities = filter.excludedEntities + actors + originals, hiddenStandIns = originals)
    }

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

internal data class PlacedWorldScene(val scene: Scene, val space: SceneWorldSpace)

class WorldSceneBinding private constructor(val scene: Scene) : AutoCloseable {
    private val connections = mutableStateListOf<WorldSceneConnection>()
    private var replacements = emptyMap<UUID, WorldStandIn>()

    internal var hiddenOriginals by mutableStateOf(collectOriginals())
        private set

    private val changes = scene.onChanged.register { event ->
        when (event) {
            is SceneChangedEvent.Activity, is SceneChangedEvent.Hierarchy -> Unit
            is SceneChangedEvent.Component -> if (event.change !is ComponentChange.Removed &&
                event.owner.component(event.id) !is SceneReplacement) return@register
            else -> return@register
        }
        scene.defer {
            if (hiddenOriginals.isNotEmpty() || scene.activeBindings(SceneReplacement::class).isNotEmpty()) {
                hiddenOriginals = collectOriginals()
            }
        }
    }

    private fun collectOriginals(): Set<UUID> = buildSet {
        for ((owner, id) in scene.activeBindings(SceneReplacement::class)) {
            if (owner !is SceneObject || !owner.isVisible || owner.spatialScope != null) continue
            val replacement = owner.component(id) as? SceneReplacement ?: continue
            if (replacement.original != Util.NIL_UUID) add(replacement.original)
        }
    }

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

    override fun close() {
        changes.close()
        connections.toList().forEach(WorldSceneConnection::close)
    }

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
    internal val hiddenStandIns: Set<UUID> = emptySet(),
    val world: Boolean = true,
) {
    internal val showsEntities: Boolean get() = viewer || otherPlayers || npcs || otherEntities

    fun shows(entity: Entity?): Boolean = when {
        this === ALL -> true
        entity == null -> world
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
    val batches = ModelDrawQueue()
    val effects = WorldEffects(this)
    val sceneTextures = SceneTextureCopy()
    val reflections = ScreenReflections()
    val decalDepth = DecalDepth()
    val lightmap = WorldSceneLighting()
    var cameraScenes: List<PlacedWorldScene>? = null
    val lightBuffers = ClusteredLightBuffers()
    var sceneLights: SceneLightFrame? = null
    var inLevel = false
        set(value) {
            field = value
            if (!value) {
                cameraScenes = null
                lightBuffers.restore()
                sceneLights = null
                reflections.invalidate()
            }
        }
    internal var frameVisibility: WorldViewVisibility? = null
    val visibility get() = frameVisibility ?: context.gameVisibility

    fun visibleScenes() = context.snapshot().filter { connection ->
        when {
            connection.replaces == null -> visibility.sceneObjects
            connection.replaces in visibility.hiddenStandIns -> false
            connection.npc -> visibility.npcs
            else -> visibility.otherEntities
        }
    }

    /** Lighting and geometry of one view must use the same presentation and placement. */
    fun prepareScenes(): List<PlacedWorldScene> = visibleScenes().mapNotNull { connection ->
        val scene = connection.binding.scene
        if (scene.isClosed) return@mapNotNull null
        scene.children.forEach { it.ensureModelsReady() }
        PlacedWorldScene(scene, scene.context.worldSpace())
    }

    override fun close() {
        inLevel = false
        frame.clear()
        lightmap.clear()
        entityFrame.clear()
        localFrame.clear()
        batches.clear()
        effects.close()
        lightBuffers.close()
        releaseSnapshots()
    }

    fun releaseSnapshots() {
        sceneTextures.close()
        reflections.close()
        decalDepth.close()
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
        val previousVisibility = view.frameVisibility
        view.frameVisibility = view.context.visibility(visibility)
        auxiliary = view
        try {
            return draw()
        } finally {
            auxiliary = previous
            view.frameVisibility = previousVisibility
            view.inLevel = false
            view.sceneTextures.invalidate()
            view.decalDepth.blocks.invalidate()
            view.batches.clear()
            view.frame.clear()
        }
    }

    internal fun release(unloaded: Level? = null) {
        if (unloaded != null && level != null && unloaded !== level) return
        primary.context.close()
        primary.close()
        LocalShadows.release()
        WorldPostInputs.clear()
        VfxGlow.clear()
        primary = WorldView(WorldViewContext())
        level = null
    }
}
