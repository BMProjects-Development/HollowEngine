package ru.hollowhorizon.hollowengine.common.entities.objects.registry

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.TickTask
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.common.coroutines.ServerRuntimeState
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure state tracker separating persistent [WorldObjectRecord] metadata in [index] from live loaded entity
 * instances. Never touches chunk loading.
 */
internal class WorldObjectStateTracker<E : Any>(
    val index: WorldObjectIndex,
    private val uuidOf: (E) -> UUID,
    private val recordOf: (E) -> WorldObjectRecord,
    private val isRemoved: (E) -> Boolean,
    private val dimensionOf: (E) -> ResourceKey<Level>,
    private val discard: (E) -> Unit,
    private val isAttached: (E) -> Boolean = { !isRemoved(it) },
    private val isAttachedAndTracked: (E) -> Boolean = { !isRemoved(it) },
    private val findLiveReplacement: (UUID) -> E? = { null },
    private val scheduleFlush: (() -> Unit) -> Unit = { },
) {
    private val stateLock = Any()
    private val loaded = HashMap<UUID, E>()
    private val pendingJoins = LinkedHashMap<UUID, E>()
    private val pendingDimensionTransfers = LinkedHashSet<UUID>()
    private val waiters = HashMap<UUID, MutableList<CompletableDeferred<E>>>()
    private val flushScheduled = AtomicBoolean(false)
    private var closed = false

    val loadedCount: Int get() = synchronized(stateLock) { loaded.size }

    internal val pendingJoinCount: Int get() = synchronized(stateLock) { pendingJoins.size }

    internal val waiterCount: Int
        get() = synchronized(stateLock) { waiters.values.sumOf { it.size } }

    fun allRecords(): List<WorldObjectRecord> = synchronized(stateLock) {
        val result = LinkedHashMap<UUID, WorldObjectRecord>()
        index.all.forEach { result[it.uuid] = it }
        val stale = ArrayList<UUID>()
        for ((uuid, entity) in loaded) {
            if (!isLiveLocked(entity)) {
                stale += uuid
                continue
            }
            result[uuid] = recordOf(entity)
        }
        stale.forEach(loaded::remove)
        result.values.toList()
    }

    fun exists(uuid: UUID): Boolean = synchronized(stateLock) {
        loadedOrNullLocked(uuid) != null || uuid in index
    }

    fun isLoaded(uuid: UUID): Boolean = loadedOrNull(uuid) != null

    fun loadedOrNull(uuid: UUID): E? = synchronized(stateLock) { loadedOrNullLocked(uuid) }

    fun record(uuid: UUID): WorldObjectRecord? = synchronized(stateLock) {
        loadedOrNullLocked(uuid)?.let { return recordOf(it) }
        index[uuid]
    }

    fun inDimension(dimension: ResourceKey<Level>): List<WorldObjectRecord> = synchronized(stateLock) {
        val byUuid = LinkedHashMap<UUID, WorldObjectRecord>()
        index.inDimension(dimension).forEach { byUuid[it.uuid] = it }
        val stale = ArrayList<UUID>()
        for ((uuid, entity) in loaded) {
            if (!isLiveLocked(entity)) {
                stale += uuid
                continue
            }
            val current = recordOf(entity)
            if (current.dimension == dimension) {
                byUuid[uuid] = current
            } else {
                byUuid.remove(uuid)
            }
        }
        stale.forEach(loaded::remove)
        byUuid.values.toList()
    }

    fun inChunk(dimension: ResourceKey<Level>, chunk: Long): List<WorldObjectRecord> = synchronized(stateLock) {
        val byUuid = LinkedHashMap<UUID, WorldObjectRecord>()
        index.inChunk(dimension, chunk).forEach { byUuid[it.uuid] = it }
        val stale = ArrayList<UUID>()
        for ((uuid, entity) in loaded) {
            if (!isLiveLocked(entity)) {
                stale += uuid
                continue
            }
            val current = recordOf(entity)
            if (current.dimension == dimension && current.chunk == chunk) {
                byUuid[uuid] = current
            } else {
                byUuid.remove(uuid)
            }
        }
        stale.forEach(loaded::remove)
        byUuid.values.toList()
    }

    fun near(dimension: ResourceKey<Level>, center: Vec3, radius: Double): List<WorldObjectRecord> = synchronized(stateLock) {
        if (radius < 0.0) return emptyList()
        val radiusSqr = radius * radius
        val byUuid = LinkedHashMap<UUID, WorldObjectRecord>()
        index.near(dimension, center, radius).forEach { byUuid[it.uuid] = it }
        val stale = ArrayList<UUID>()
        for ((uuid, entity) in loaded) {
            if (!isLiveLocked(entity)) {
                stale += uuid
                continue
            }
            val current = recordOf(entity)
            if (current.dimension == dimension && current.position.distanceToSqr(center) <= radiusSqr) {
                byUuid[uuid] = current
            } else {
                byUuid.remove(uuid)
            }
        }
        stale.forEach(loaded::remove)
        byUuid.values.sortedBy { it.position.distanceToSqr(center) }
    }

    /**
     * Stages an entity after `setLevelCallback(nonNull)` and schedules a non-inline [flushPending] pass
     * so vanilla `startTracking`/`startTicking` complete before scripts observe or resume on the entity.
     */
    fun onJoined(entity: E) {
        if (isRemoved(entity)) return
        val shouldSchedule = synchronized(stateLock) {
            if (closed) return
            val uuid = uuidOf(entity)
            pendingJoins[uuid] = entity
            pendingDimensionTransfers.remove(uuid)
            true
        }
        if (shouldSchedule) requestFlush()
    }

    /**
     * Finalizes staged joins whose entities are now attached and tracked, keeps callback-attached but temporarily
     * untracked (`Visibility.HIDDEN`) entities staged for future tick passes without busy-retrying, and reconciles
     * `CHANGED_DIMENSION` transfers whose destination insertion failed or was cancelled.
     */
    fun flushPending() {
        flushScheduled.set(false)
        val toComplete = ArrayList<Triple<UUID, List<CompletableDeferred<E>>, E>>()
        synchronized(stateLock) {
            if (closed) return
            if (pendingJoins.isNotEmpty()) {
                val iterator = pendingJoins.entries.iterator()
                while (iterator.hasNext()) {
                    val (uuid, entity) = iterator.next()
                    if (isRemoved(entity) || !isAttached(entity)) {
                        iterator.remove()
                        continue
                    }
                    if (!isAttachedAndTracked(entity)) {
                        index.put(recordOf(entity))
                        pendingDimensionTransfers.remove(uuid)
                        continue
                    }
                    iterator.remove()
                    loaded[uuid] = entity
                    pendingDimensionTransfers.remove(uuid)
                    index.put(recordOf(entity))
                    waiters.remove(uuid)?.let { list ->
                        if (list.isNotEmpty()) toComplete += Triple(uuid, list, entity)
                    }
                }
            }
            if (pendingDimensionTransfers.isNotEmpty()) {
                val transfers = ArrayList(pendingDimensionTransfers)
                pendingDimensionTransfers.clear()
                for (uuid in transfers) {
                    if (loadedOrNullLocked(uuid) != null || uuid in pendingJoins) continue
                    val replacement = findLiveReplacement(uuid)?.takeIf(::isLiveLocked)
                    if (replacement != null) {
                        loaded[uuid] = replacement
                        index.put(recordOf(replacement))
                        waiters.remove(uuid)?.let { list ->
                            if (list.isNotEmpty()) toComplete += Triple(uuid, list, replacement)
                        }
                    } else {
                        index.remove(uuid)
                    }
                }
            }
        }
        for ((uuid, list, entity) in toComplete) {
            for (i in list.indices) {
                val waiter = list[i]
                if (!waiter.isActive) continue
                if (loadedOrNull(uuid) !== entity) {
                    synchronized(stateLock) {
                        if (!closed) {
                            val remaining = list.subList(i, list.size).filter { it.isActive }
                            if (remaining.isNotEmpty()) {
                                waiters.getOrPut(uuid) { ArrayList(remaining.size) }.addAll(remaining)
                            }
                        }
                    }
                    break
                }
                waiter.complete(entity)
            }
        }
    }

    /** Refreshes persisted metadata for a currently loaded or callback-attached staged entity. */
    fun onUpdated(entity: E) {
        synchronized(stateLock) {
            if (closed) return
            val uuid = uuidOf(entity)
            val isTrackedLoaded = loaded[uuid] === entity && isLiveLocked(entity)
            val isTrackedPending = pendingJoins[uuid] === entity && !isRemoved(entity) && isAttached(entity)
            if (!isTrackedLoaded && !isTrackedPending) return
            index.put(recordOf(entity))
        }
    }

    /**
     * Handles entity removal from a level for the currently tracked or staged live instance.
     */
    fun onRemoved(entity: E, reason: Entity.RemovalReason) {
        var shouldSchedule = false
        synchronized(stateLock) {
            if (closed) return
            val uuid = uuidOf(entity)
            val wasLoaded = loaded[uuid] === entity
            val wasPending = pendingJoins[uuid] === entity
            if (!wasLoaded && !wasPending) return
            if (wasLoaded) loaded.remove(uuid, entity)
            if (wasPending) pendingJoins.remove(uuid, entity)

            when {
                reason.shouldDestroy() -> {
                    pendingDimensionTransfers.remove(uuid)
                    index.remove(uuid)
                }
                reason == Entity.RemovalReason.CHANGED_DIMENSION -> {
                    if (uuid !in index) index.put(recordOf(entity))
                    if (loaded[uuid] == null && pendingJoins[uuid] == null) {
                        pendingDimensionTransfers += uuid
                        shouldSchedule = true
                    }
                }
                else -> {
                    pendingDimensionTransfers.remove(uuid)
                    index.put(recordOf(entity))
                }
            }
        }
        if (shouldSchedule) requestFlush()
    }

    /**
     * Fallback detach when a tracked or staged entity loses its level callback without a prior `setRemoved`:
     * refreshes metadata and drops the live/staged reference without deleting persisted metadata.
     */
    fun onDetached(entity: E) {
        synchronized(stateLock) {
            if (closed) return
            val uuid = uuidOf(entity)
            val wasLoaded = loaded[uuid] === entity
            val wasPending = pendingJoins[uuid] === entity
            if (!wasLoaded && !wasPending) return
            if (wasLoaded) loaded.remove(uuid, entity)
            if (wasPending) pendingJoins.remove(uuid, entity)
            if (!isRemoved(entity)) index.put(recordOf(entity))
        }
    }

    /**
     * Returns the live attached & tracked entity immediately if already finalized, otherwise suspends until
     * [flushPending] confirms attachment. Creates its parent-aware deferred only after the locked fast path,
     * cleans up in `finally` on cancellation, and revalidates liveness before returning.
     */
    suspend fun awaitLoaded(uuid: UUID): E {
        while (true) {
            val parentJob = currentCoroutineContext()[Job]
            val deferred = synchronized(stateLock) {
                if (closed) throw CancellationException("Server world object index closed")
                loadedOrNullLocked(uuid)?.let { return it }
                CompletableDeferred<E>(parentJob).also {
                    waiters.getOrPut(uuid) { ArrayList(1) }.add(it)
                }
            }
            val result = try {
                deferred.await()
            } finally {
                synchronized(stateLock) {
                    val list = waiters[uuid]
                    if (list != null) {
                        list.remove(deferred)
                        if (list.isEmpty()) waiters.remove(uuid)
                    }
                }
            }
            if (loadedOrNull(uuid) === result) return result
        }
    }

    /**
     * Refreshes persisted metadata for all loaded objects in [dimension] and schedules an async flush,
     * unless [skipSave] is true (e.g. `/save-off` or skipped autosave).
     */
    fun onLevelSaved(dimension: ResourceKey<Level>, skipSave: Boolean = false) {
        if (skipSave) return
        synchronized(stateLock) {
            if (closed) return
            refreshLoadedLocked(dimension)
        }
        index.flush()
    }

    /** Drops live and staged references belonging to an unloading [dimension] while keeping persisted metadata intact. */
    fun onLevelUnload(dimension: ResourceKey<Level>) {
        synchronized(stateLock) {
            if (closed) return
            val loadedIterator = loaded.entries.iterator()
            while (loadedIterator.hasNext()) {
                val (_, entity) = loadedIterator.next()
                if (dimensionOf(entity) != dimension) continue
                if (!isRemoved(entity)) index.put(recordOf(entity))
                loadedIterator.remove()
            }
            val pendingIterator = pendingJoins.entries.iterator()
            while (pendingIterator.hasNext()) {
                val (_, entity) = pendingIterator.next()
                if (dimensionOf(entity) != dimension) continue
                if (!isRemoved(entity) && isAttached(entity)) index.put(recordOf(entity))
                pendingIterator.remove()
            }
        }
    }

    /**
     * Discards a currently finalized loaded entity and forgets its index record.
     * Returns `false` and retains metadata when [uuid] is unloaded or still mid-insertion (cannot reenter
     * vanilla entity insertion).
     */
    fun remove(uuid: UUID): Boolean {
        val live = synchronized(stateLock) {
            if (closed) return false
            val entity = loadedOrNullLocked(uuid) ?: return false
            loaded.remove(uuid, entity)
            pendingJoins.remove(uuid, entity)
            pendingDimensionTransfers.remove(uuid)
            index.remove(uuid)
            entity
        }
        discard(live)
        return true
    }

    /** Captures live and callback-attached staged metadata, drops all refs, cancels waiters, and flushes on shutdown. */
    fun close() {
        val pendingWaiters = synchronized(stateLock) {
            closed = true
            for (entity in pendingJoins.values) {
                if (!isRemoved(entity) && isAttached(entity)) index.put(recordOf(entity))
            }
            pendingJoins.clear()
            pendingDimensionTransfers.clear()
            for (entity in loaded.values) {
                if (!isRemoved(entity)) index.put(recordOf(entity))
            }
            loaded.clear()
            val drained = waiters.values.flatten()
            waiters.clear()
            drained
        }
        pendingWaiters.forEach { it.cancel(CancellationException("Server world object index closed")) }
        index.close()
    }

    private fun requestFlush() {
        if (flushScheduled.compareAndSet(false, true)) {
            scheduleFlush(::flushPending)
        }
    }

    private fun isLiveLocked(entity: E): Boolean = !isRemoved(entity) && isAttachedAndTracked(entity)

    private fun loadedOrNullLocked(uuid: UUID): E? {
        val entity = loaded[uuid] ?: return null
        if (!isLiveLocked(entity)) {
            loaded.remove(uuid, entity)
            return null
        }
        return entity
    }

    private fun refreshLoadedLocked(dimension: ResourceKey<Level>) {
        val iterator = loaded.entries.iterator()
        while (iterator.hasNext()) {
            val (_, entity) = iterator.next()
            if (!isLiveLocked(entity)) {
                iterator.remove()
                continue
            }
            if (dimensionOf(entity) == dimension) index.put(recordOf(entity))
        }
        val pendingIterator = pendingJoins.entries.iterator()
        while (pendingIterator.hasNext()) {
            val (_, entity) = pendingIterator.next()
            if (isRemoved(entity) || !isAttached(entity)) {
                pendingIterator.remove()
                continue
            }
            if (dimensionOf(entity) == dimension) index.put(recordOf(entity))
        }
    }
}

/**
 * The indexed `hollowengine:object` entities of one server, patterned on
 * [ru.hollowhorizon.hollowengine.common.npcs.registry.ServerNpcs].
 *
 * Separates persistent metadata ([WorldObjectRecord] in [index]) from loaded entity instances so callers can look
 * up, locate, and reference objects by UUID across chunk unloads and dimensions without forcing chunk loading.
 */
class ServerWorldObjects internal constructor(
    private val server: MinecraftServer,
    file: Path,
) {
    internal val index = WorldObjectIndex(file).also { it.load() }

    private val tracker = WorldObjectStateTracker<WorldObjectEntity>(
        index = index,
        uuidOf = { it.uuid },
        recordOf = ::recordOf,
        isRemoved = { it.isRemoved },
        dimensionOf = { it.level().dimension() },
        discard = { it.discard() },
        isAttached = { !it.isRemoved && it.hasActiveLevelCallback },
        isAttachedAndTracked = ::isAttachedAndTracked,
        findLiveReplacement = ::findLiveReplacement,
        scheduleFlush = { task -> server.tell(TickTask(server.tickCount, task)) },
    )

    /** Every indexed world object of this server, loaded or unloaded. */
    val all: List<WorldObjectRef>
        get() = tracker.allRecords().map { WorldObjectRef(it.uuid) { server } }

    operator fun get(uuid: UUID): WorldObjectRef? =
        if (tracker.exists(uuid)) WorldObjectRef(uuid) { server } else null

    /** Persistent or live metadata for [uuid], or null if unknown; never loads chunks. */
    fun record(uuid: UUID): WorldObjectRecord? = tracker.record(uuid)

    /** Whether a live entity for [uuid] is currently finalized and loaded in a chunk. */
    fun isLoaded(uuid: UUID): Boolean = tracker.isLoaded(uuid)

    /** The live loaded [WorldObjectEntity] for [uuid], or null when unloaded/mid-insertion/absent; never loads chunks. */
    fun loadedEntity(uuid: UUID): WorldObjectEntity? = tracker.loadedOrNull(uuid)

    /** All indexed world objects currently recorded in [dimension], loaded or unloaded. */
    fun inDimension(dimension: ResourceKey<Level>): List<WorldObjectRef> =
        tracker.inDimension(dimension).map { WorldObjectRef(it.uuid) { server } }

    /** All indexed world objects currently recorded in [chunk] of [dimension], loaded or unloaded. */
    fun inChunk(dimension: ResourceKey<Level>, chunk: Long): List<WorldObjectRef> =
        tracker.inChunk(dimension, chunk).map { WorldObjectRef(it.uuid) { server } }

    /**
     * All indexed world objects within [radius] blocks of [center] in [level], nearest first, loaded or unloaded.
     * Never forces chunk loading.
     */
    fun near(level: Level, center: Vec3, radius: Double): List<WorldObjectRef> =
        tracker.near(level.dimension(), center, radius).map { WorldObjectRef(it.uuid) { server } }

    /**
     * Discards a currently loaded world object and forgets its index record.
     * Returns `false` and retains metadata when [uuid] is unloaded, mid-insertion, or absent.
     */
    fun remove(uuid: UUID): Boolean = tracker.remove(uuid)

    /** Suspends until [uuid] is genuinely attached and tracked on a server level (deferred past `setLevelCallback`). */
    internal suspend fun awaitLoaded(uuid: UUID): WorldObjectEntity = tracker.awaitLoaded(uuid)

    internal fun onJoined(entity: WorldObjectEntity) {
        tracker.onJoined(entity)
    }

    internal fun flushPending() {
        tracker.flushPending()
    }

    internal fun onUpdated(entity: WorldObjectEntity) {
        tracker.onUpdated(entity)
    }

    internal fun onRemoved(entity: WorldObjectEntity, reason: Entity.RemovalReason) {
        tracker.onRemoved(entity, reason)
    }

    internal fun onDetached(entity: WorldObjectEntity) {
        tracker.onDetached(entity)
    }

    internal fun onLevelSaved(level: ServerLevel, skipSave: Boolean = false) {
        tracker.onLevelSaved(level.dimension(), skipSave = skipSave)
    }

    internal fun onLevelUnload(level: ServerLevel) {
        tracker.onLevelUnload(level.dimension())
    }

    internal fun close() {
        tracker.close()
    }

    private fun isAttachedAndTracked(entity: WorldObjectEntity): Boolean {
        if (entity.isRemoved || !entity.hasActiveLevelCallback) return false
        val level = entity.level() as? ServerLevel ?: return false
        return level.server === server && level.getEntity(entity.uuid) === entity
    }

    private fun findLiveReplacement(uuid: UUID): WorldObjectEntity? =
        server.allLevels.firstNotNullOfOrNull { level ->
            (level.getEntity(uuid) as? WorldObjectEntity)?.takeIf(::isAttachedAndTracked)
        }

    private fun recordOf(entity: WorldObjectEntity): WorldObjectRecord = WorldObjectRecord(
        uuid = entity.uuid,
        name = entity.name.string,
        dimension = entity.level().dimension(),
        position = entity.position(),
    )
}

val MinecraftServer.worldObjects: ServerWorldObjects get() = runtimeContext.worldObjects

val MinecraftServer.worldObjectsOrNull: ServerWorldObjects?
    get() = ServerRuntimeState.contextOrNull(this)?.worldObjects
