package ru.hollowhorizon.hollowengine.common.entities.objects.registry

import kotlinx.coroutines.cancel
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityType
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.coroutines.ServerRuntimeState
import ru.hollowhorizon.hollowengine.common.coroutines.runtimeContext
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectFavorites
import java.nio.file.Path
import java.util.*

/**
 * The `hollowengine:object` entities of one server, owned and persisted outside chunks just like
 * [ru.hollowhorizon.hollowengine.common.npcs.registry.ServerNpcs].
 *
 * Each registered object has a single [WorldObjectEntity] instance: its live body when its chunk is loaded, or an
 * off-world instance built from the [WorldObjectIndex] record that becomes the live body once its chunk loads.
 * Because persistence lives here rather than in chunk region files, cutscenes and scripts can resolve, edit, and
 * relocate objects across unloaded chunks and dimensions without creating duplicates.
 */
class ServerWorldObjects internal constructor(
    private val server: MinecraftServer,
    file: Path,
) {
    internal val index = WorldObjectIndex(file).also { it.load() }
    private val instances = HashMap<UUID, WorldObjectEntity>()
    private val bodies = HashSet<UUID>()

    val all: List<WorldObjectRef>
        get() = index.all.map { WorldObjectRef(it.uuid) { server } }

    operator fun get(uuid: UUID): WorldObjectRef? = if (uuid in index) WorldObjectRef(uuid) { server } else null

    /** The world object with the author's unique [id], such as `tavern:mug`. */
    operator fun get(id: String): WorldObjectRef? = index[id]?.let { WorldObjectRef(it.uuid) { server } }

    /** Live metadata when instantiated, otherwise the persisted record from [index]; never loads chunks. */
    fun record(uuid: UUID): WorldObjectRecord? {
        instances[uuid]?.takeIf { !it.isRemoved }?.let { return liveRecord(it) }
        return index[uuid]
    }

    /** Whether the object's live body currently stands in a loaded chunk. */
    fun isLoaded(uuid: UUID): Boolean = loadedEntity(uuid) != null

    internal fun cached(uuid: UUID) = instances[uuid]?.takeUnless { it.isRemoved }

    fun publishPlacement(entity: WorldObjectEntity, save: Boolean = false) {
        val previous = index[entity.uuid] ?: return
        if (instances[entity.uuid] !== entity || entity.isRemoved) return
        val record = if (save) capture(entity) else recordOf(entity, previous.id).also(index::putMetadata)
        val level = entity.level() as ServerLevel
        if (entity.uuid !in bodies && level.areEntitiesLoaded(record.chunk)) embody(record)
    }

    /** The live body in a loaded chunk, or `null` when unloaded or absent; never loads chunks. */
    fun loadedEntity(uuid: UUID): WorldObjectEntity? = instances[uuid]?.takeIf {
        uuid in bodies && !it.isRemoved && (it.level() as ServerLevel).getEntity(uuid) === it
    }

    /**
     * The object's single [WorldObjectEntity]: its live body when its chunk is loaded, otherwise an off-world
     * instance built from [index] that becomes the body once its chunk loads. Returns `null` if unknown or despawned.
     */
    fun resolve(uuid: UUID): WorldObjectEntity? {
        instances[uuid]?.takeIf { !it.isRemoved }?.let { return it }
        val record = index[uuid] ?: return null
        return build(record)?.also { instances[uuid] = it }
    }

    /** Resolves the object with author [id], whether its chunk is loaded or not. */
    fun resolve(id: String): WorldObjectEntity? = index[id]?.let { resolve(it.uuid) }

    /** All registered world objects in [dimension], loaded or unloaded. */
    fun inDimension(dimension: ResourceKey<Level>): List<WorldObjectRef> {
        val byUuid = LinkedHashMap<UUID, WorldObjectRecord>()
        index.inDimension(dimension).forEach { byUuid[it.uuid] = it }
        for ((uuid, entity) in instances) {
            if (entity.isRemoved) continue
            val current = liveRecord(entity)
            if (current.dimension == dimension) byUuid[uuid] = current else byUuid.remove(uuid)
        }
        return byUuid.keys.map { WorldObjectRef(it) { server } }
    }

    /** All registered world objects in [chunk] of [dimension], loaded or unloaded. */
    fun inChunk(dimension: ResourceKey<Level>, chunk: Long): List<WorldObjectRef> {
        val byUuid = LinkedHashMap<UUID, WorldObjectRecord>()
        index.inChunk(dimension, chunk).forEach { byUuid[it.uuid] = it }
        for ((uuid, entity) in instances) {
            if (entity.isRemoved) continue
            val current = liveRecord(entity)
            if (current.dimension == dimension && current.chunk == chunk) byUuid[uuid] = current
            else byUuid.remove(uuid)
        }
        return byUuid.keys.map { WorldObjectRef(it) { server } }
    }

    /**
     * All registered world objects within [radius] blocks of [center] in [level], nearest first, loaded or unloaded.
     * Never forces chunk loading.
     */
    fun near(level: Level, center: Vec3, radius: Double): List<WorldObjectRef> {
        if (radius < 0.0) return emptyList()
        val radiusSqr = radius * radius
        val dimension = level.dimension()
        val byUuid = LinkedHashMap<UUID, WorldObjectRecord>()
        index.near(dimension, center, radius).forEach { byUuid[it.uuid] = it }
        for ((uuid, entity) in instances) {
            if (entity.isRemoved) continue
            val current = liveRecord(entity)
            if (current.dimension == dimension && current.position.distanceToSqr(center) <= radiusSqr) {
                byUuid[uuid] = current
            } else {
                byUuid.remove(uuid)
            }
        }
        return byUuid.values.sortedBy { it.position.distanceToSqr(center) }.map { WorldObjectRef(it.uuid) { server } }
    }

    /**
     * Registers [body] under optional [id] and adds it to its level when its chunk is loaded.
     * If its chunk is currently unloaded, it stays registered and embodies automatically once the chunk loads.
     */
    fun spawn(body: WorldObjectEntity, id: String? = null): WorldObjectEntity {
        val level = body.level() as ServerLevel
        index.put(recordOf(body, id), saveEntity(body))
        instances[body.uuid] = body
        if (level.areEntitiesLoaded(body.chunkPosition().toLong())) {
            bodies += body.uuid
            if (!level.addFreshEntity(body)) bodies -= body.uuid
        }
        return body
    }

    /**
     * Moves [uuid] to [position] in [level], whether its source or destination chunk is loaded or not.
     * Moves across dimensions cleanly, embodies immediately when the destination chunk is loaded, and removes the
     * old body without deleting the registry record. Returns the current instance after relocation.
     */
    fun teleport(uuid: UUID, level: ServerLevel, position: Vec3): WorldObjectEntity? {
        val entity = resolve(uuid) ?: return null
        val targetChunk = WorldObjectRecord(uuid, entity.name.string, level.dimension(), position).chunk
        val targetLoaded = level.areEntitiesLoaded(targetChunk)

        if (uuid in bodies && entity.level() === level && targetLoaded) {
            entity.snapPosition(position.x, position.y, position.z)
            capture(entity)
            return entity
        }

        val savedId = index[uuid]?.id
        val nbt = saveEntity(entity)
        val wasBody = bodies.remove(uuid)
        instances.remove(uuid)
        if (wasBody) {
            entity.remove(
                if (entity.level() === level) Entity.RemovalReason.UNLOADED_TO_CHUNK
                else Entity.RemovalReason.CHANGED_DIMENSION
            )
        } else {
            forget(entity)
        }

        val moved = create(nbt, level) ?: return null
        moved.snapPosition(position.x, position.y, position.z)
        instances[uuid] = moved
        val record = capture(moved, savedId)
        return if (targetLoaded) embody(record) else moved
    }

    /** Removes the object for good (record, entity, and favorites), whether loaded or unloaded. */
    fun despawn(uuid: UUID): Boolean {
        val existed = index.remove(uuid)
        WorldObjectFavorites.remove(server, uuid)
        val hadInstance = drop(uuid)
        return existed || hadInstance
    }

    internal fun onJoined(body: WorldObjectEntity) {
        val current = instances[body.uuid]
        if (current === body) {
            bodies += body.uuid
            return
        }
        if (body.uuid in index) {
            HollowEngine.LOGGER.warn("Discarding duplicate WorldObjectEntity {}", body.uuid)
            server.execute { body.discard() }
            return
        }
        index.register(recordOf(body, null), saveEntity(body))
        if (!index.flushSync()) {
            HollowEngine.LOGGER.error(
                "Failed to durably persist newly registered WorldObjectEntity {} ({}); will retry synchronously on next save",
                body.uuid,
                body.name.string,
            )
        }
        if (current != null && body.uuid !in bodies) forget(current)
        instances[body.uuid] = body
        bodies += body.uuid
    }

    internal fun onUpdated(entity: WorldObjectEntity) {
        if (instances[entity.uuid] !== entity || entity.isRemoved) return
        index.putMetadata(recordOf(entity, index[entity.uuid]?.id))
    }

    internal fun onRemoved(body: WorldObjectEntity, reason: Entity.RemovalReason) {
        if (instances[body.uuid] !== body) return
        instances.remove(body.uuid)
        bodies.remove(body.uuid)
        if (reason.shouldDestroy()) {
            index.remove(body.uuid)
        } else {
            capture(body)
        }
    }

    internal fun onChunkEntitiesLoaded(level: ServerLevel, chunk: Long) {
        index.inChunk(level.dimension(), chunk).filter { it.uuid !in bodies }
            .forEach(::embody)
    }

    internal fun onLevelSaved(level: ServerLevel, skipSave: Boolean = false) {
        if (skipSave) return
        instances.values.filter { it.level() === level && !it.isRemoved }.forEach(::capture)
        if (index.requiresSyncFlush) index.flushSync() else index.flush()
    }

    internal fun onLevelUnload(level: ServerLevel) {
        val iterator = instances.entries.iterator()
        while (iterator.hasNext()) {
            val (uuid, entity) = iterator.next()
            if (entity.level() !== level) continue
            if (!entity.isRemoved) capture(entity)
            val wasBody = bodies.remove(uuid)
            iterator.remove()
            if (!wasBody) forget(entity)
        }
    }

    internal fun close() {
        instances.values.filter { !it.isRemoved }.forEach(::capture)
        index.close()
        instances.filterKeys { it !in bodies }.values.forEach(::forget)
        instances.clear()
        bodies.clear()
    }

    private fun embody(record: WorldObjectRecord): WorldObjectEntity? {
        val level = server.getLevel(record.dimension) ?: return null
        val entity = instances[record.uuid]?.takeIf { it.level() === level && !it.isRemoved } ?: build(record, level)
        ?: return null
        instances.put(record.uuid, entity)?.takeIf { it !== entity }?.let(::forget)
        bodies += record.uuid
        if (!level.addFreshEntity(entity)) {
            bodies -= record.uuid
            HollowEngine.LOGGER.warn(
                "Failed to add WorldObjectEntity {} to {}",
                record.uuid,
                record.dimension.location()
            )
            return null
        }
        return entity
    }

    private fun build(
        record: WorldObjectRecord,
        level: ServerLevel? = server.getLevel(record.dimension),
    ): WorldObjectEntity? {
        val nbt = index.entityNbt(record.uuid) ?: return null
        return create(nbt, level ?: return null)
    }

    private fun create(nbt: CompoundTag, level: ServerLevel): WorldObjectEntity? =
        EntityType.loadEntityRecursive(nbt, level) { it } as? WorldObjectEntity

    private fun drop(uuid: UUID): Boolean {
        val entity = instances.remove(uuid) ?: return false
        if (bodies.remove(uuid)) entity.discard() else forget(entity)
        return true
    }

    /** Releases an off-world instance whose scene and attachments were never attached to a live level. */
    private fun forget(entity: WorldObjectEntity) {
        entity.closeScene()
        AttachmentRegistry.attachmentsOrNull(entity)?.scope?.cancel()
    }

    private fun capture(entity: WorldObjectEntity, id: String? = index[entity.uuid]?.id): WorldObjectRecord {
        val record = recordOf(entity, id)
        index.put(record, saveEntity(entity))
        return record
    }

    private fun liveRecord(entity: WorldObjectEntity) = recordOf(entity, index[entity.uuid]?.id, entity.position())

    private fun recordOf(entity: WorldObjectEntity, id: String?, position: Vec3 = entity.placementPosition) = WorldObjectRecord(
        uuid = entity.uuid,
        name = entity.name.string,
        dimension = entity.level().dimension(),
        position = position,
        id = id,
    )

    companion object {
        /** Serializes [entity] together with its type id (`save()` skips entities marked `noSave()`). */
        internal fun saveEntity(entity: WorldObjectEntity): CompoundTag = entity.saveWithoutId(CompoundTag()).apply {
            putString(Entity.ID_TAG, BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString())
        }
    }
}

val MinecraftServer.worldObjects: ServerWorldObjects get() = runtimeContext.worldObjects

val MinecraftServer.worldObjectsOrNull: ServerWorldObjects?
    get() = ServerRuntimeState.contextOrNull(this)?.worldObjects
