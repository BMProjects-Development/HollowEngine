package ru.hollowhorizon.hollowengine.common.entities.objects.registry

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap
import net.minecraft.Util
import net.minecraft.core.SectionPos
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.NbtAccounter
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceKey
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.HollowEngine
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.exists
import kotlin.io.path.name

/**
 * The `hollowengine:object` registry of one world, kept outside chunks like [ru.hollowhorizon.hollowengine.common.npcs.registry.NpcRegistry]:
 * one compressed NBT file holding every object's [WorldObjectRecord] and serialized entity NBT, replaced atomically
 * with an `_old` backup. [flush] hands snapshots to a background writer so saving does not block the server tick.
 */
class WorldObjectIndex(private val file: Path) {
    private val records = HashMap<UUID, WorldObjectRecord>()
    private val byId = HashMap<String, UUID>()
    private val byChunk = HashMap<ResourceKey<Level>, Long2ObjectOpenHashMap<MutableSet<UUID>>>()

    /** Serialized entity NBT per object UUID. Tags are never mutated once stored, so background snapshots share them safely. */
    private val entities = HashMap<UUID, CompoundTag>()
    private var changed = false

    private val pending = AtomicReference<CompoundTag?>()
    private var writer: CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)

    @Volatile
    private var lastWriteFailed = false

    /** True while an adopted legacy object has not yet been confirmed written to disk. */
    @Volatile
    private var needsDurableSync = false

    /** True when the last disk write failed or an adopted legacy entity still awaits a confirmed write. */
    val requiresSyncFlush: Boolean get() = lastWriteFailed || needsDurableSync

    private val backup: Path get() = file.resolveSibling(file.name + BACKUP_SUFFIX)

    val size: Int get() = records.size

    val all: Collection<WorldObjectRecord> get() = records.values.toList()

    /** Reads the registry file, or its previous backup if a crash left the primary file missing or corrupted. */
    fun load() {
        records.clear()
        byId.clear()
        byChunk.clear()
        entities.clear()
        changed = false

        val tag = readTag(file) ?: readTag(backup) ?: return
        tag.getList(OBJECTS_KEY, Tag.TAG_COMPOUND.toInt()).forEach { element ->
            val entry = element as? CompoundTag ?: return@forEach
            if (entry.contains(RECORD_KEY, Tag.TAG_COMPOUND.toInt())) {
                val record = WorldObjectRecord.load(entry.getCompound(RECORD_KEY)) ?: return@forEach
                index(record)
                if (entry.contains(ENTITY_KEY, Tag.TAG_COMPOUND.toInt())) {
                    entities[record.uuid] = entry.getCompound(ENTITY_KEY)
                }
            } else {
                // Legacy v1 format: metadata-only entry; entity NBT will be adopted when its chunk next loads.
                val record = WorldObjectRecord.load(entry) ?: return@forEach
                index(record)
            }
        }
    }

    operator fun get(uuid: UUID): WorldObjectRecord? = records[uuid]

    operator fun get(id: String): WorldObjectRecord? = byId[id]?.let(records::get)

    operator fun contains(uuid: UUID): Boolean = uuid in records

    /** A copy of the object's saved entity NBT, or `null` if none is stored yet (e.g. unmigrated v1 record). */
    fun entityNbt(uuid: UUID): CompoundTag? = entities[uuid]?.copy()

    /** Whether full entity NBT is stored for [uuid]. */
    fun hasEntityNbt(uuid: UUID): Boolean = uuid in entities

    fun inDimension(dimension: ResourceKey<Level>): List<WorldObjectRecord> {
        val chunks = byChunk[dimension] ?: return emptyList()
        val result = ArrayList<WorldObjectRecord>()
        chunks.values.forEach { uuids ->
            uuids.forEach { uuid -> records[uuid]?.let(result::add) }
        }
        return result
    }

    fun inChunk(dimension: ResourceKey<Level>, chunk: Long): List<WorldObjectRecord> =
        byChunk[dimension]?.get(chunk)?.mapNotNull(records::get).orEmpty()

    /** Returns indexed records within [radius] blocks of [center] in [dimension], nearest first, without loading chunks. */
    fun near(dimension: ResourceKey<Level>, center: Vec3, radius: Double): List<WorldObjectRecord> {
        if (radius < 0.0) return emptyList()
        val chunks = byChunk[dimension] ?: return emptyList()
        val minX = SectionPos.blockToSectionCoord(center.x - radius)
        val maxX = SectionPos.blockToSectionCoord(center.x + radius)
        val minZ = SectionPos.blockToSectionCoord(center.z - radius)
        val maxZ = SectionPos.blockToSectionCoord(center.z + radius)
        val area = (maxX - minX + 1).toLong() * (maxZ - minZ + 1)
        val candidates = if (area > chunks.size) {
            chunks.values.flatten()
        } else {
            (minX..maxX).flatMap { x ->
                (minZ..maxZ).flatMap { z -> chunks.get(ChunkPos.asLong(x, z)).orEmpty() }
            }
        }
        val radiusSqr = radius * radius
        return candidates.mapNotNull(records::get)
            .filter { it.position.distanceToSqr(center) <= radiusSqr }
            .sortedBy { it.position.distanceToSqr(center) }
    }

    /**
     * Inserts or updates [record] together with its serialized [entity] NBT, which the registry takes over
     * (callers must not mutate [entity] afterwards).
     *
     * @throws IllegalStateException when [record.id] already belongs to a different object or an object changes its id.
     */
    fun put(record: WorldObjectRecord, entity: CompoundTag): Boolean {
        validateId(record)
        var modified = false
        if (records[record.uuid] != record) {
            unindex(record.uuid)
            index(record)
            modified = true
        }
        if (entities.put(record.uuid, entity) != entity) {
            modified = true
        }
        if (modified) changed = true
        return modified
    }

    /** Updates metadata only while keeping any existing entity NBT intact. */
    fun putMetadata(record: WorldObjectRecord): Boolean {
        validateId(record)
        if (records[record.uuid] == record) return false
        unindex(record.uuid)
        index(record)
        changed = true
        return true
    }

    /** Adopts a newly discovered entity (or fills in entity NBT for an unmigrated v1 record). */
    fun adopt(record: WorldObjectRecord, entity: CompoundTag): WorldObjectRecord {
        val existing = records[record.uuid]
        if (existing != null && hasEntityNbt(record.uuid)) return existing
        val merged = if (existing?.id != null && record.id == null) record.copy(id = existing.id) else record
        put(merged, entity)
        needsDurableSync = true
        return merged
    }

    fun remove(uuid: UUID): Boolean {
        if (!unindex(uuid)) return false
        entities -= uuid
        changed = true
        return true
    }

    /** Hands changed state to a background writer; a failed write is retried by the next flush. */
    fun flush() {
        if (!changed && !lastWriteFailed && !needsDurableSync) return
        changed = false
        pending.set(snapshot())
        writer = writer.handleAsync({ _, _ -> writePending() }, Util.ioPool())
    }

    /**
     * Waits for any in-flight background write, then synchronously persists pending changes to disk.
     * Returns `true` only when the current state is confirmed durably written to [file].
     */
    fun flushSync(): Boolean {
        writer.handle { _, _ -> }.join()
        if (!changed && !lastWriteFailed && !needsDurableSync && pending.get() == null) return true
        changed = false
        pending.set(snapshot())
        writePending()
        return !lastWriteFailed
    }

    /** Waits for any in-flight write, then synchronously writes remaining changes on the calling thread. */
    fun close() {
        flushSync()
    }

    private fun validateId(record: WorldObjectRecord) {
        records[record.uuid]?.let {
            check(it.id == record.id) { "WorldObject ${record.uuid} cannot change its id" }
        }
        record.id?.let { id ->
            val holder = byId[id]?.takeIf { it != record.uuid }
            check(holder == null) { "WorldObject id '$id' already belongs to $holder" }
        }
    }

    private fun snapshot(): CompoundTag = CompoundTag().apply {
        putInt(VERSION_KEY, FORMAT_VERSION)
        put(OBJECTS_KEY, ListTag().apply {
            records.values.forEach { record ->
                add(CompoundTag().apply {
                    put(RECORD_KEY, record.save())
                    entities[record.uuid]?.let { put(ENTITY_KEY, it) }
                })
            }
        })
    }

    private fun writePending() {
        val tag = pending.getAndSet(null) ?: return
        val ok = writeTag(tag)
        lastWriteFailed = !ok
        if (ok) needsDurableSync = false
    }

    private fun index(record: WorldObjectRecord) {
        records[record.uuid] = record
        record.id?.let { byId[it] = record.uuid }
        byChunk.getOrPut(record.dimension, ::Long2ObjectOpenHashMap)
            .computeIfAbsent(record.chunk) { linkedSetOf() } += record.uuid
    }

    private fun unindex(uuid: UUID): Boolean {
        val record = records.remove(uuid) ?: return false
        record.id?.let { if (byId[it] == uuid) byId.remove(it) }
        byChunk[record.dimension]?.let { chunks ->
            chunks.get(record.chunk)?.let { uuids ->
                uuids -= uuid
                if (uuids.isEmpty()) chunks.remove(record.chunk)
            }
            if (chunks.isEmpty()) byChunk.remove(record.dimension)
        }
        return true
    }

    private fun readTag(path: Path): CompoundTag? {
        if (!path.exists()) return null
        return try {
            NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap())
        } catch (exception: Exception) {
            HollowEngine.LOGGER.warn("Failed to read world object registry from {}", path, exception)
            null
        }
    }

    private fun writeTag(tag: CompoundTag): Boolean {
        var temporary: Path? = null
        val written = try {
            Files.createDirectories(file.parent)
            temporary = Files.createTempFile(file.parent, file.name + "-", TEMPORARY_SUFFIX)
            NbtIo.writeCompressed(tag, temporary)
            FileChannel.open(temporary, StandardOpenOption.WRITE).use { it.force(true) }
            val replaced = Util.safeReplaceOrMoveFile(file, temporary, backup, false)
            if (!replaced) HollowEngine.LOGGER.error("Failed to replace world object registry {}", file)
            replaced
        } catch (exception: Exception) {
            HollowEngine.LOGGER.error("Failed to write world object registry {}", file, exception)
            false
        }
        if (!written) temporary?.let { runCatching { Files.deleteIfExists(it) } }
        return written
    }

    private companion object {
        const val FORMAT_VERSION = 2
        const val VERSION_KEY = "version"
        const val OBJECTS_KEY = "objects"
        const val RECORD_KEY = "record"
        const val ENTITY_KEY = "entity"
        const val BACKUP_SUFFIX = "_old"
        const val TEMPORARY_SUFFIX = ".tmp"
    }
}
