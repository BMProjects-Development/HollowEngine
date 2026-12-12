package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.coroutines.CoroutineScope
import kotlinx.serialization.Serializable
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.BodyComponent
import ru.hollowhorizon.hollowengine.common.colliders.CollidersComponent
import ru.hollowhorizon.hollowengine.common.colliders.EntityColliders
import ru.hollowhorizon.hollowengine.common.entities.EntityBodies
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.common.events.factory.post
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID
import java.util.WeakHashMap
import kotlin.collections.ArrayDeque
import kotlin.reflect.KClass

/** Context supplied by the owning server, entity, preview, or another scene host. */
interface SceneContext {
    val side: LogicalSide
    val interpolationTick: Int? get() = null
    val partialTick: Float get() = 1f
    val runsLifecycles: Boolean get() = true
    val enforcesCapabilities: Boolean get() = false
    val preserveUnresolvedBindings: Boolean get() = !runsLifecycles
    fun <T : Any> capability(type: KClass<T>): T? = null
    fun worldSpace(): SceneWorldSpace = SceneWorldSpace.IDENTITY
    fun resolveExternalScene(ownerId: UUID): SceneObject? = null
    fun onComponentStateChanged(owner: ComponentOwner, id: UUID, value: Any, state: ComponentActivity) = Unit
    fun onComponentChanged(owner: ComponentOwner, id: UUID, value: Any) = Unit
    fun onComponentChanged(owner: ComponentOwner, id: UUID, type: KClass<*>, snapshot: () -> Any) =
        onComponentChanged(owner, id, snapshot())

    private open class ServerSceneContext(
        private val hostEntity: Entity? = null,
        private val hostScope: CoroutineScope? = null,
    ) : SceneContext {
        override val side = LogicalSide.SERVER
        override val enforcesCapabilities: Boolean get() = hostEntity != null

        override fun worldSpace(): SceneWorldSpace {
            val entity = hostEntity?.takeUnless { it.isRemoved } ?: return SceneWorldSpace.IDENTITY
            return SceneWorldSpace.ofEntity(entity)
        }

        override fun resolveExternalScene(ownerId: UUID): SceneObject? {
            val level = hostEntity?.level() as? ServerLevel ?: return null
            val entity = level.getEntity(ownerId)?.takeUnless { it.isRemoved } ?: return null
            return AttachmentRegistry.attachments(entity).sceneObject.takeUnless { it.isRemoved || it.scene.isClosed }
        }

        @Suppress("UNCHECKED_CAST")
        override fun <T : Any> capability(type: KClass<T>): T? {
            val entity = hostEntity
            if (entity != null && type.java.isInstance(entity)) return entity as T
            return when (type) {
                MinecraftServer::class -> entity?.server as T?
                ServerLevel::class -> (entity?.level() as? ServerLevel) as T?
                CoroutineScope::class -> (hostScope
                    ?: entity?.let { AttachmentRegistry.attachmentsOrNull(it)?.scope }) as T?

                else -> null
            }
        }

        override fun onComponentStateChanged(owner: ComponentOwner, id: UUID, value: Any, state: ComponentActivity) {
            notifyHostEntity(value)
        }

        override fun onComponentChanged(owner: ComponentOwner, id: UUID, value: Any) {
            notifyHostEntity(value)
        }

        override fun onComponentChanged(owner: ComponentOwner, id: UUID, type: KClass<*>, snapshot: () -> Any) {
            if (hostEntity != null && (type == BodyComponent::class || type == CollidersComponent::class)) {
                notifyHostEntity(snapshot())
            }
        }

        private fun notifyHostEntity(value: Any) {
            val host = hostEntity ?: return
            if (value is BodyComponent) EntityBodies.onComponentsChanged(host)
            if (value is CollidersComponent) EntityColliders.forget(host)
        }
    }

    companion object {
        /** Live server context with component behavior lifecycles enabled. */
        val SERVER: SceneContext = ServerSceneContext()

        /** Offline/data-only contexts that never bind component behaviors or runtime systems. */
        val CLIENT_DATA: SceneContext = DataSceneContext(LogicalSide.CLIENT)
        val SERVER_DATA: SceneContext = DataSceneContext(LogicalSide.SERVER)

        private class DataSceneContext(override val side: LogicalSide) : SceneContext {
            override val runsLifecycles: Boolean get() = false
            override fun onComponentChanged(owner: ComponentOwner, id: UUID, type: KClass<*>, snapshot: () -> Any) = Unit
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

internal data class SceneComponentRef(val owner: ComponentOwner, val id: UUID)

/** A scene may be placed under a transform supplied by its owner. */
interface SceneTransformParent {
    val matrix: Mat4f
    val version: Int
}

/** One imported child, numbered among siblings with the same name in source order. */
@Serializable
data class ScenePathSegment(val name: String, val occurrence: Int = 1) {
    init {
        require(name.isNotBlank()) { "Scene path segment cannot be blank" }
        require(occurrence > 0) { "Scene path occurrence must be positive" }
    }
}

/**
 * Addresses a [SceneObject] either inside the caller's own [Scene] (`owner == null`) or inside another entity's
 * scene identified by its entity UUID (`owner != null`). An imported path starts at a created instance.
 */
@Serializable
data class SceneAddress(
    val instanceId: @Serializable(ForUuid::class) UUID,
    val importedPath: List<ScenePathSegment> = emptyList(),
    val owner: @Serializable(ForUuid::class) UUID? = null,
) {
    val isExternal: Boolean get() = owner != null

    val isSelfRoot: Boolean get() = instanceId == SELF && importedPath.isEmpty() && owner == null

    /** Relative path segments when this is a local `SELF` address, or empty otherwise. */
    fun selfPathOrEmpty(): List<ScenePathSegment> =
        if (instanceId == SELF && owner == null) importedPath else emptyList()

    fun local(): SceneAddress = if (owner == null) this else copy(owner = null)

    fun withOwner(owner: UUID?): SceneAddress = if (this.owner == owner) this else copy(owner = owner)

    companion object {
        /** Sentinel [instanceId] for an address relative to the owning model/scene root (used in reusable assets). */
        val SELF: UUID = UUID(0L, 0L)

        fun self(vararg path: String): SceneAddress = SceneAddress(SELF, path.map(::ScenePathSegment))

        fun self(path: List<ScenePathSegment>): SceneAddress = SceneAddress(SELF, path)

        fun external(owner: UUID, vararg path: String): SceneAddress =
            SceneAddress(SELF, path.map(::ScenePathSegment), owner)

        fun external(owner: UUID, address: SceneAddress): SceneAddress = address.withOwner(owner)
    }
}

/**
 * An in-memory hierarchy confined to its host's thread. Closing it removes children before owner components.
 * Persistence, synchronization, and attachment to Minecraft owners are provided by later integrations.
 */
class Scene(val context: SceneContext, internal val transformParent: SceneTransformParent? = null) : ComponentOwner,
    AutoCloseable {
    private val roots = mutableListOf<SceneObject>()
    private var rootSnapshot: List<SceneObject>? = null
    private val created = mutableMapOf<UUID, SceneObject>()
    internal val componentSet = SceneComponentStore(this)
    private val activeComponents = HashMap<KClass<*>, LinkedHashSet<SceneComponentRef>>()
    private var extensions: HashMap<KClass<*>, Any>? = null
    private var mutating = false
    private var flushingDeferred = false
    private var deferred: ArrayDeque<() -> Unit>? = null
    private var externalTransformVersion: Int = 0
    private var hasExternalTransformVersion: Boolean = false
    internal val hasExternalTransformParent: Boolean get() = transformParent != null

    /** Event stream fired when scene hierarchy, components, or persisted transforms change. */
    val onChanged = EventHandler<SceneChangedEvent>()

    internal fun notifyChanged(
        kind: SceneChangedEvent.Kind,
        persistent: Boolean = true,
        node: SceneObject? = null,
        componentId: UUID? = null,
        componentPaths: Set<List<String>> = emptySet(),
    ) {
        onChanged.post { SceneChangedEvent(this, kind, persistent, node, componentId, componentPaths) }
    }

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
        if (context.runsLifecycles) trackLive(this)
    }

    override fun attach(
        value: Any,
        id: UUID,
        enabled: Boolean,
        persistent: Boolean,
    ): UUID = componentSet.add(value, id, enabled, persistent)

    internal fun restoreUnknown(value: Any, id: UUID) = componentSet.restoreUnknown(value, id)
    internal fun unknownComponents(): Map<UUID, Any> = componentSet.unknownComponents()
    internal fun isComponentPersistent(id: UUID): Boolean = componentSet.isPersistent(id)
    internal fun persistedComponent(id: UUID): Any? = componentSet.persistedComponent(id)
    internal fun persistedComponentEnabled(id: UUID): Boolean = componentSet.persistedComponentEnabled(id)
    internal fun persistedComponents(): Map<UUID, Any> = componentSet.persistedComponents()
    internal fun componentLifecycle(id: UUID): ComponentLifecycle? = componentSet.lifecycle(id)
    override fun setComponent(id: UUID, value: Any, persist: Boolean) = componentSet.set(id, value, persist)
    override fun componentEnabled(id: UUID): Boolean = componentSet.enabled(id)
    override fun setComponentEnabled(id: UUID, enabled: Boolean, persist: Boolean) =
        componentSet.setEnabled(id, enabled, persist)

    override fun detach(id: UUID): Boolean = componentSet.remove(id)

    fun create(name: String, id: UUID = UUID.randomUUID(), persistent: Boolean = true): SceneObject = mutate {
        checkOpen()
        requireUniqueName(roots.filter { it.isPersistent == persistent }, name)
        createObject(null, name, id, persistent = persistent).also {
            roots.add(it)
            rootSnapshot = null
            notifyChanged(SceneChangedEvent.Kind.HIERARCHY, persistent = persistent, node = it)
        }
    }

    fun resolve(address: SceneAddress): SceneObject? {
        var current = created[address.instanceId] ?: return null
        for (segment in address.importedPath) {
            current = current.importedChild(segment) ?: return null
        }
        return current
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> extensionOrNull(type: KClass<T>): T? = extensions?.get(type) as T?

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> extension(type: KClass<T>, create: () -> T): T {
        val map = extensions ?: HashMap<KClass<*>, Any>().also { extensions = it }
        return map.getOrPut(type, create) as T
    }

    override fun close() = mutate {
        if (!isClosed) {
            isClosed = true
            untrackLive(this)
            notifyChanged(SceneChangedEvent.Kind.HIERARCHY, persistent = true)
            val failures = SceneFailures()
            roots.toList().asReversed().forEach { it.removeInternal(failures) }
            roots.clear()
            rootSnapshot = null
            componentSet.finish(failures)
            activeComponents.clear()
            extensions?.values?.toList()?.forEach { ext ->
                if (ext is AutoCloseable) failures.capture { ext.close() }
            }
            extensions = null
            onChanged.clear()
            failures.throwIfAny()
        }
    }

    internal fun trackActiveComponent(type: KClass<*>, owner: ComponentOwner, id: UUID) {
        activeComponents.getOrPut(type, ::LinkedHashSet).add(SceneComponentRef(owner, id))
    }

    internal fun untrackActiveComponent(type: KClass<*>, owner: ComponentOwner, id: UUID) {
        val bucket = activeComponents[type] ?: return
        bucket.remove(SceneComponentRef(owner, id))
        if (bucket.isEmpty()) activeComponents.remove(type)
    }

    internal fun activeBindings(type: KClass<*>): Set<SceneComponentRef> = activeComponents[type] ?: emptySet()

    internal fun createObject(
        parent: SceneObject?, name: String, id: UUID?, occurrence: Int = 1, synthetic: Boolean = false,
        sceneSource: SceneSource? = null, persistent: Boolean = true,
    ): SceneObject {
        require(name.isNotBlank()) { "Scene object name cannot be blank" }
        require(id != null || parent != null) { "An imported node must belong to a created instance" }
        require(!synthetic || id == null) { "A synthetic node cannot have a created object ID" }
        require(occurrence > 0) { "Scene path occurrence must be positive" }
        if (id != null) require(id !in created) { "Duplicate scene object ID: $id" }
        return SceneObject(this, parent, name, id, occurrence, synthetic, sceneSource, persistent).also {
            if (id != null) created[id] = it
        }
    }

    internal fun registerAuthored(node: SceneObject, id: UUID) {
        require(id !in created) { "Duplicate scene object ID: $id" }
        created[id] = node
    }

    /** Reloads every [SceneSource] mounted in this scene (for example after `F3+T` or saving a prefab). */
    fun reloadSources() {
        checkOpen()
        fun visit(node: SceneObject) {
            if (node.isRemoved) return
            if (node.customSourceReloader != null) {
                node.reloadSceneSource()
                return
            }
            if (node.sceneSource != null && !node.sourceManagedSources) node.reloadSceneSource()
            for (child in node.children.toList()) visit(child)
        }
        for (root in roots.toList()) visit(root)
    }

    /** Reloads mounted [SceneSource] subtrees in this scene whose dependency graph includes [dependency]. */
    fun reloadSources(dependency: ResourceLocation) {
        checkOpen()
        fun branchDependsOn(node: SceneObject): Boolean {
            if (node.isRemoved) return false
            if (node.sceneSource != null && node.dependsOn(dependency)) return true
            return node.children.any(::branchDependsOn)
        }

        fun visit(node: SceneObject) {
            if (node.isRemoved) return
            if (node.customSourceReloader != null) {
                if (branchDependsOn(node)) node.reloadSceneSource()
                return
            }
            if (node.sceneSource != null && node.dependsOn(dependency)) {
                node.reloadSceneSource()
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
        node.createdId?.let(created::remove)
        val parent = node.physicalParent
        if (parent == null) {
            if (roots.remove(node)) {
                rootSnapshot = null
                notifyChanged(SceneChangedEvent.Kind.HIERARCHY, persistent = node.isPersistent, node = node)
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
            val map = liveMap(side)
            val scenes = synchronized(map) { map.keys.toList() }
            for (scene in scenes) {
                if (!scene.isClosed) scene.reloadSources()
            }
        }

        /** Reloads mounted [SceneSource] subtrees depending on [dependency] across all live scenes on [side]. */
        fun reloadDependentSources(side: LogicalSide, dependency: ResourceLocation) {
            val map = liveMap(side)
            val scenes = synchronized(map) { map.keys.toList() }
            for (scene in scenes) {
                if (!scene.isClosed) scene.reloadSources(dependency)
            }
        }
    }
}

internal fun requireUniqueName(siblings: List<SceneObject>, name: String, except: SceneObject? = null) {
    require(name.isNotBlank()) { "Scene object name cannot be blank" }
    require(siblings.none { it !== except && it.name == name }) { "Duplicate sibling name: $name" }
}

inline fun <reified T : Any> Scene.extensionOrNull(): T? = extensionOrNull(T::class)

inline fun <reified T : Any> Scene.extension(noinline create: () -> T): T = extension(T::class, create)

fun SceneContext.createLifecycle(owner: ComponentOwner, id: UUID, value: Any): ComponentLifecycle? {
    if (!runsLifecycles) return null
    return (value as? ComponentLifecycle) ?: (value as? ComponentBehavior)?.bind(owner, id)
    ?: ComponentRuntimeRegistry.create(owner, id, value)
}
