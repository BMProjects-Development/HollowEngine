package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneOrNull
import ru.hollowhorizon.hollowengine.common.attachments.components.BodyComponent
import ru.hollowhorizon.hollowengine.common.colliders.CollidersComponent
import ru.hollowhorizon.hollowengine.common.colliders.EntityColliders
import ru.hollowhorizon.hollowengine.common.entities.EntityBodies
import ru.hollowhorizon.hollowengine.common.coroutines.ServerRuntimeState
import ru.hollowhorizon.hollowengine.common.events.Event
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.SceneModelIndex
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.common.events.factory.post
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.math.Easing
import ru.hollowhorizon.hollowengine.common.utils.math.Easing.Easing as Curve
import java.util.UUID
import java.util.WeakHashMap
import kotlin.collections.ArrayDeque
import kotlin.reflect.KClass

internal fun Entity.onSceneComponentChanged(type: KClass<*>) {
    when (type) {
        BodyComponent::class -> EntityBodies.onComponentsChanged(this)
        CollidersComponent::class -> EntityColliders.forget(this)
    }
}

internal fun <T : Any> entityExtension(type: KClass<T>, entity: Entity?, scope: CoroutineScope?): T? {
    val value = when {
        type.java.isInstance(entity) -> entity
        type == MinecraftServer::class -> entity?.server
        type == ServerLevel::class -> entity?.level() as? ServerLevel
        type == CoroutineScope::class -> scope ?: entity?.let { AttachmentRegistry.attachmentsOrNull(it)?.scope }
        else -> null
    }
    return type.java.cast(value)
}

/** Local timeline controls, available only to scripts in an interactive editor preview. */
interface SceneTimelinePreview {
    fun jumpTo(marker: String, blend: Float = 0f, easing: Curve = Easing.linear): Boolean
    fun seek(seconds: Float, blend: Float = 0f, easing: Curve = Easing.linear): Boolean
}

/** Context supplied by the owning server, entity, preview, or another scene host. */
interface SceneContext {
    val side: LogicalSide
    val runsLifecycles: Boolean get() = true
    val runsScripts: Boolean get() = runsLifecycles
    val scriptHostReady: Boolean get() = true
    val mountsSources: Boolean get() = runsLifecycles
    val enforcesExtensions: Boolean get() = false
    val preserveUnresolvedBindings: Boolean get() = !runsLifecycles
    fun <T : Any> extensionOrNull(type: KClass<T>): T? = null
    val movement: SceneMovement? get() = null
    fun worldSpace(): SceneWorldSpace = SceneWorldSpace.IDENTITY
    fun resolveExternalScene(ownerId: UUID): SceneObject? = null
    fun resolveExternalOwner(ownerId: UUID): Scene? = resolveExternalScene(ownerId)?.scene
    fun onComponentStateChanged(owner: ComponentOwner, id: UUID, value: Any, state: ComponentActivity) = Unit
    fun onComponentChanged(component: ComponentHandle, change: ComponentChange) = Unit

    private open class ServerSceneContext(
        private val hostEntity: Entity? = null,
        private val hostScope: CoroutineScope? = null,
        override val enforcesExtensions: Boolean = hostEntity != null,
    ) : SceneContext {
        override val side = LogicalSide.SERVER
        override val scriptHostReady get() = hostEntity == null || AttachmentRegistry.isPromoted(hostEntity)
        override fun <T : Any> extensionOrNull(type: KClass<T>): T? =
            entityExtension(type, hostEntity, hostScope)

        override val movement = hostEntity?.let(::EntitySceneMovement)

        override fun worldSpace(): SceneWorldSpace {
            val entity = hostEntity?.takeUnless { it.isRemoved } ?: return SceneWorldSpace.IDENTITY
            return SceneWorldSpace.ofEntity(entity)
        }

        private fun resolveHost(ownerId: UUID): Entity? {
            val level = hostEntity?.level() as? ServerLevel ?: return null
            level.getEntity(ownerId)?.let { return it.takeUnless(Entity::isRemoved) }
            val registry = ServerRuntimeState.contextOrNull(level.server) ?: return null
            return (registry.npcs.cached(ownerId) ?: registry.worldObjects.cached(ownerId))?.takeIf { it.level() === level }
        }

        override fun resolveExternalOwner(ownerId: UUID): Scene? = resolveHost(ownerId)?.sceneOrNull

        override fun resolveExternalScene(ownerId: UUID): SceneObject? {
            val entity = resolveHost(ownerId) ?: return null
            return entity.sceneObjectOrNull?.takeUnless { it.isRemoved || it.scene.isClosed }
        }

        override fun onComponentStateChanged(owner: ComponentOwner, id: UUID, value: Any, state: ComponentActivity) {
            hostEntity?.onSceneComponentChanged(value::class)
        }

        override fun onComponentChanged(component: ComponentHandle, change: ComponentChange) {
            hostEntity?.onSceneComponentChanged(component.type)
        }
    }

    companion object {
        /** Live server context with component behavior lifecycles enabled. */
        val SERVER: SceneContext = ServerSceneContext()

        /** Live server context that enforces `@RequiresExtension` against registered scene extensions. */
        val SERVER_ENFORCED: SceneContext = ServerSceneContext(enforcesExtensions = true)

        /** Offline/data-only contexts that never bind component behaviors or runtime systems. */
        val CLIENT_DATA: SceneContext = DataSceneContext(LogicalSide.CLIENT)
        val SERVER_DATA: SceneContext = DataSceneContext(LogicalSide.SERVER)

        private class DataSceneContext(override val side: LogicalSide) : SceneContext {
            override val runsLifecycles: Boolean get() = false
        }

        fun data(side: LogicalSide): SceneContext = when (side) {
            LogicalSide.CLIENT -> CLIENT_DATA
            LogicalSide.SERVER -> SERVER_DATA
        }

        fun forSide(
            side: LogicalSide,
            hostEntity: Entity? = null,
            hostScope: CoroutineScope? = null,
        ): SceneContext = when (side) {
            LogicalSide.CLIENT -> ClientSceneContext(hostEntity)
            LogicalSide.SERVER -> if (hostEntity == null && hostScope == null) SERVER else ServerSceneContext(
                hostEntity, hostScope
            )
        }
    }
}

enum class ComponentActivity { ACTIVE, SUSPENDED, REMOVED }

internal data class SceneComponentRef<out T : ComponentOwner>(val owner: T, val id: UUID)

internal class ActiveBindingChanged(val type: KClass<*>, val binding: SceneComponentRef<ComponentOwner>, val active: Boolean) : Event

/** A scene may be placed under a transform supplied by its owner. */
interface SceneTransformParent {
    val matrix: Mat4f
    val version: Int
}

/**
 * [scene] addresses the owner itself. [self] and [external] address a subtree root when the path is empty.
 * A relative node path starts at a bound subtree. An absolute path includes the root node name.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SceneAddress(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val path: List<String> = emptyList(),
    val owner: @Serializable(ForUuid::class) UUID? = null,
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val relative: Boolean = false,
    val isScene: Boolean = false,
) : SchemaCopyable {
    init {
        require(!isScene || relative && path.isEmpty()) { "A scene has no node path" }
    }

    override fun copyForSchema() = copy(path = path.toList())

    val isExternal: Boolean get() = owner != null

    val isSelfRoot: Boolean get() = !isScene && relative && path.isEmpty() && owner == null

    /** Relative path segments when this is a local relative address, or empty otherwise. */
    fun selfPathOrEmpty(): List<String> = if (relative && owner == null) path else emptyList()

    fun local(): SceneAddress = if (owner == null) this else copy(owner = null)

    fun withOwner(owner: UUID?): SceneAddress = if (this.owner == owner) this else copy(owner = owner)

    fun child(name: String): SceneAddress = copy(path = path + name)


    fun withLastSegment(name: String): SceneAddress =
        if (path.isEmpty()) this else copy(path = path.dropLast(1) + name)

    companion object {
        fun scene(owner: UUID? = null) = SceneAddress(owner = owner, relative = true, isScene = true)

        /** Visit or replace references in a component's private data payload. */
        fun remapBindings(data: CompoundTag, transform: (SceneAddress) -> SceneAddress) =
            SceneAddressRewriter.remapBindings(data, transform)

        fun self(vararg path: String): SceneAddress = SceneAddress(path.toList(), relative = true)

        fun self(path: List<String>): SceneAddress = SceneAddress(path.toList(), relative = true)

        fun external(owner: UUID, vararg path: String): SceneAddress =
            SceneAddress(path.toList(), owner = owner, relative = true)

        fun external(owner: UUID, address: SceneAddress): SceneAddress = address.withOwner(owner)
    }
}

/**
 * An in-memory hierarchy confined to its host's thread. Closing it removes children before owner components.
 * Persistence, synchronization, and attachment to Minecraft owners are provided by later integrations.
 */
class Scene(val context: SceneContext, internal val transformParent: SceneTransformParent? = null) : ComponentOwner,
    AutoCloseable {
    val movement: SceneMovement? get() = transformParent as? SceneMovement ?: context.movement
    internal val prefabMount = SceneSourceMount()
    val sceneSource: SceneSource? get() = prefabMount.source
    val sourceProblem: String? get() = prefabMount.problem
    private val roots = mutableListOf<SceneObject>()
    private var rootSnapshot: List<SceneObject>? = null
    internal val componentSet = SceneComponentStore(this)
    internal val dependencies = ComponentDependencies()
    private val activeComponents = HashMap<KClass<*>, LinkedHashSet<SceneComponentRef<ComponentOwner>>>()
    private var bindingEvents: EventHandler<ActiveBindingChanged>? = null
    private var extensions: HashMap<KClass<*>, Any>? = null
    private var closeables: MutableList<AutoCloseable>? = null
    private var mutating = false
    private var flushingDeferred = false
    private var deferred: ArrayDeque<() -> Unit>? = null
    private var externalTransformVersion: Int = 0
    private var hasExternalTransformVersion: Boolean = false
    internal val hasExternalTransformParent: Boolean get() = transformParent != null

    /** Event stream fired when scene hierarchy, components, or explicit pose edits change. */
    val onChanged = EventHandler<SceneChangedEvent>()

    internal fun syncExternalTransformParent() {
        val parent = transformParent ?: return
        val version = parent.version
        if (!hasExternalTransformVersion || version != externalTransformVersion) {
            externalTransformVersion = version
            hasExternalTransformVersion = true
            for (root in roots) root.markWorldTransformChanged()
        }
    }

    var isClosed: Boolean = false
        private set
    val children: List<SceneObject> get() = rootSnapshot ?: buildList { addAll(roots) }.also { rootSnapshot = it }
    override val scene: Scene get() = this
    override val isActive: Boolean get() = !isClosed
    override val isRemoved: Boolean get() = isClosed
    override val components: Map<UUID, Any> get() = componentSet.components
    override fun component(id: UUID): Any? = componentSet.component(id)

    init {
        if (context.mountsSources) trackLive(this)
    }

    override fun attach(
        value: Any,
        id: UUID,
        enabled: Boolean,
    ): UUID = componentSet.add(value, id, enabled).also { clearRemovedDefaultOnAttach(id) }

    override fun attachLocal(value: Any, id: UUID, enabled: Boolean): UUID =
        componentSet.add(value, id, enabled, local = true)

    internal fun restoreUnknown(value: Any, id: UUID) = componentSet.restoreUnknown(value, id)
    internal fun unknownComponents(): Map<UUID, Any> = componentSet.unknownComponents()
    override fun isLocal(id: UUID) = componentSet.isLocal(id)
    override fun setComponent(id: UUID, value: Any) = componentSet.set(id, value)
    override fun componentEnabled(id: UUID): Boolean = componentSet.enabled(id)
    override fun setComponentEnabled(id: UUID, enabled: Boolean) =
        componentSet.setEnabled(id, enabled)

    override fun detach(id: UUID): Boolean {
        if (extensionOrNull<ComponentLoad>() == null && ComponentHierarchy.removalProblem(this, id) != null) return false
        return detachInternal(id, recordDefaultRemoval = true)
    }

    fun create(name: String): SceneObject = mutate {
        checkOpen()
        requireUniqueName(roots, name)
        createObject(null, name).also {
            roots.add(it)
            rootSnapshot = null
            it.hierarchyChanged(true)
        }
    }

    fun resolve(address: SceneAddress): SceneObject? {
        if (address.owner != null || address.relative || address.path.isEmpty()) return null
        var current = roots.firstOrNull { it.name == address.path[0] } ?: return null
        for (i in 1 until address.path.size) {
            current = current.child(address.path[i]) ?: return null
        }
        return current
    }

    @Suppress("UNCHECKED_CAST")
    override fun <T : Any> extensionOrNull(type: KClass<T>): T? {
        if (type.isOwnerType) return super.extensionOrNull(type)
        extensions?.let { map ->
            map[type]?.let { return it as T }
            for (value in map.values) {
                if (type.java.isInstance(value)) return value as T
            }
        }
        return if (type == SceneWorldSpace::class) context.worldSpace() as T else context.extensionOrNull(type)
    }

    private fun extensionMap() = extensions ?: HashMap<KClass<*>, Any>().also { extensions = it }

    fun <T : Any> setExtension(type: KClass<T>, value: T) {
        require(!type.isOwnerType) { "Component owner extensions are provided by the owner" }
        extensionMap()[type] = value
    }

    fun <T : Any> setExtension(value: T) {
        require(value !is ComponentOwner) { "Component owner extensions are provided by the owner" }
        extensionMap()[value::class] = value
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> extension(type: KClass<T>, create: () -> T): T {
        if (type.isOwnerType) return requireNotNull(extensionOrNull(type)) { "This scene cannot provide $type" }
        val map = extensionMap()
        val existing = map[type]
        if (existing != null) return existing as T
        val created = create()
        map[type] = created
        if (created is AutoCloseable) {
            (closeables ?: ArrayList<AutoCloseable>().also { closeables = it }).add(created)
        }
        return created
    }

    internal fun <R> withExtension(value: Any, block: () -> R): R {
        val type = value::class
        val map = extensionMap()
        check(type !in map) { "Scene extension already registered: $type" }
        map[type] = value
        try {
            return block()
        } finally {
            map.remove(type)
        }
    }

    override fun close() = mutate {
        if (!isClosed) {
            isClosed = true
            untrackLive(this)
            hierarchyChanged(true)
            val failures = SceneFailures()
            roots.toList().asReversed().forEach { it.removeInternal(failures) }
            roots.clear()
            prefabMount.defaults.clear()
            prefabMount.imported.clear()
            rootSnapshot = null
            componentSet.finish(failures)
            activeComponents.clear()
            closeables?.asReversed()?.forEach { ext -> failures.capture { ext.close() } }
            closeables = null
            extensions = null
            onChanged.clear()
            bindingEvents?.clear()
            failures.throwIfAny()
        }
    }

    internal fun trackActiveComponent(type: KClass<*>, owner: ComponentOwner, id: UUID) {
        val binding = SceneComponentRef(owner, id)
        if (activeComponents.getOrPut(type, ::LinkedHashSet).add(binding)) {
            bindingEvents?.post { ActiveBindingChanged(type, binding, true) }
        }
    }

    internal fun untrackActiveComponent(type: KClass<*>, owner: ComponentOwner, id: UUID) {
        val bucket = activeComponents[type] ?: return
        val binding = SceneComponentRef(owner, id)
        if (!bucket.remove(binding)) return
        if (bucket.isEmpty()) activeComponents.remove(type)
        bindingEvents?.post { ActiveBindingChanged(type, binding, false) }
    }

    /** Incremental counterpart to [activeBindings], including activity inherited from ancestors. */
    internal fun onActiveBindingChanged(listener: (ActiveBindingChanged) -> Unit): AutoCloseable {
        val events = bindingEvents ?: EventHandler<ActiveBindingChanged>().also { bindingEvents = it }
        return events.register(listener = listener)
    }

    internal fun activeBindings(type: KClass<*>): Set<SceneComponentRef<ComponentOwner>> = activeComponents[type] ?: emptySet()

    internal fun createObject(
        parent: SceneObject?, name: String, imported: Boolean = false, synthetic: Boolean = false,
    ): SceneObject {
        require(name.isNotBlank()) { "Scene object name cannot be blank" }
        require(!imported || parent != null) { "An imported node must belong to a parent object" }
        require(!synthetic || imported) { "A synthetic node must be imported" }
        return SceneObject(this, parent, name, imported, synthetic)
    }

    /** Reloads every [SceneSource] mounted in this scene (for example after `F3+T` or saving a prefab). */
    fun reloadSources() {
        checkOpen()
        ScenePrefabs.invalidate(context.side)
        refreshSources()
    }

    private fun refreshSources() {
        reloadSceneSource()
        fun visit(node: SceneObject) {
            if (node.isRemoved) return
            if (node.customSourceReloader != null) {
                node.reloadMountedSource()
                return
            }
            if (node.sceneSource != null && !node.sourceManagedSources) node.reloadMountedSource()
            for (child in node.children.toList()) visit(child)
        }
        for (root in roots.toList()) visit(root)
    }

    /** Reloads mounted [SceneSource] subtrees in this scene whose dependency graph includes [dependency]. */
    fun reloadSources(dependency: ResourceLocation) {
        checkOpen()
        ScenePrefabs.invalidate(context.side, dependency)
        refreshSources(dependency)
    }

    private fun refreshSources(dependency: ResourceLocation) {
        if (dependency in prefabMount.resolvedDependencies) reloadSceneSource()
        fun branchDependsOn(node: SceneObject): Boolean {
            if (node.isRemoved) return false
            if (node.sceneSource != null && node.dependsOn(dependency)) return true
            return node.children.any(::branchDependsOn)
        }

        fun visit(node: SceneObject) {
            if (node.isRemoved) return
            if (node.customSourceReloader != null) {
                if (branchDependsOn(node)) node.reloadMountedSource()
                return
            }
            if (node.sceneSource != null && node.dependsOn(dependency)) {
                node.reloadMountedSource()
                for (child in node.children.toList()) {
                    if (!child.sourceManagedSources) visit(child)
                }
                return
            }
            for (child in node.children.toList()) visit(child)
        }
        for (root in roots.toList()) visit(root)
    }

    internal fun forget(node: SceneObject) {
        extensionOrNull<SceneWorldState>()?.forget(node)
        extensionOrNull<SceneModelIndex>()?.forget(node)
        val parent = node.physicalParent
        if (parent == null) {
            if (roots.remove(node)) {
                rootSnapshot = null
                node.hierarchyChanged(true)
            }
        } else parent.forgetChild(node)
    }

    internal fun checkOpen() = check(!isClosed) { "Scene is closed" }


    /** Runs [action] immediately when idle, or right after the current [mutate] finishes. */
    internal fun defer(action: () -> Unit) {
        if (!mutating) {
            action()
            return
        }
        val queue = deferred ?: ArrayDeque<() -> Unit>().also { deferred = it }
        queue.addLast(action)
    }

    internal inline fun <T> mutate(action: () -> T): T {
        check(!mutating) { "Scene cannot be mutated from a lifecycle callback" }
        mutating = true
        var succeeded = false
        try {
            return action().also { succeeded = true }
        } finally {
            mutating = false
            if (succeeded && !isClosed) flushDeferred()
            else deferred?.clear()
        }
    }

    private fun flushDeferred() {
        if (flushingDeferred) return
        val queue = deferred ?: return
        if (queue.isEmpty()) return
        flushingDeferred = true
        try {
            while (queue.isNotEmpty() && !isClosed) {
                queue.removeFirst().invoke()
            }
        } finally {
            queue.clear()
            flushingDeferred = false
        }
    }

    companion object {
        private val liveClient = WeakHashMap<Scene, Boolean>()
        private val liveServer = WeakHashMap<Scene, Boolean>()

        private fun liveMap(side: LogicalSide): WeakHashMap<Scene, Boolean> = when (side) {
            LogicalSide.CLIENT -> liveClient
            LogicalSide.SERVER -> liveServer
        }

        private fun trackLive(scene: Scene) {
            val map = liveMap(scene.context.side)
            synchronized(map) { map[scene] = true }
        }

        private fun untrackLive(scene: Scene) {
            val map = liveMap(scene.context.side)
            synchronized(map) { map.remove(scene) }
        }

        internal fun liveScenes(side: LogicalSide): List<Scene> {
            val map = liveMap(side)
            return synchronized(map) { map.keys.filterNot { it.isClosed } }
        }

        /** Reloads every mounted [SceneSource] across all live scenes on [side] (called on F3+T and project reloads). */
        fun reloadAll(side: LogicalSide) {
            ScenePrefabs.invalidate(side)
            val map = liveMap(side)
            val scenes = synchronized(map) { map.keys.toList() }
            for (scene in scenes) {
                if (!scene.isClosed) scene.refreshSources()
            }
        }

        /** Reloads mounted [SceneSource] subtrees depending on [dependency] across all live scenes on [side]. */
        fun reloadDependentSources(side: LogicalSide, dependency: ResourceLocation) {
            ScenePrefabs.invalidate(side, dependency)
            val map = liveMap(side)
            val scenes = synchronized(map) { map.keys.toList() }
            for (scene in scenes) {
                if (!scene.isClosed) scene.refreshSources(dependency)
            }
        }
    }
}

internal fun SceneObject.uniqueChildName(preferred: String): String {
    if (child(preferred) == null) return preferred
    val names = children.mapTo(HashSet()) { it.name }
    var suffix = 2
    while ("$preferred ($suffix)" in names) suffix++
    return "$preferred ($suffix)"
}

internal fun requireUniqueName(siblings: List<SceneObject>, name: String, except: SceneObject? = null) {
    require(name.isNotBlank()) { "Scene object name cannot be blank" }
    require(siblings.none { it !== except && it.name == name }) { "Duplicate sibling name: $name" }
}


inline fun <reified T : Any> Scene.extension(noinline create: () -> T): T = extension(T::class, create)
