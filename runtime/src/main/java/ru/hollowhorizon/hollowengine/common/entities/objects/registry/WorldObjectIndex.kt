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
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.exists
import kotlin.io.path.name

/**
 * Persistent UUID and spatial metadata index of `hollowengine:object` entities for one server/world.
 *
 * Patterned on [ru.hollowhorizon.hollowengine.common.npcs.registry.NpcRegistry]: stores lightweight
 * [WorldObjectRecord] metadata in a single compressed NBT file with atomic replacement and `_old` backup, while
 * chunks continue to own entity persistence and ticking.
 */
class WorldObjectIndex(private val file: Path) {
    private val records = HashMap<UUID, WorldObjectRecord>()
    private val byChunk = HashMap<ResourceKey<Level>, Long2ObjectOpenHashMap<MutableSet<UUID>>>()
    private var changed = false

    private val pending = AtomicReference<CompoundTag?>()
    private var writer: CompletableFuture<Unit> = CompletableFuture.completedFuture(Unit)

    @Volatile
    private var lastWriteFailed = false

    private val backup: Path get() = file.resolveSibling(file.name + BACKUP_SUFFIX)

    val size: Int get() = records.size

    val all: Collection<WorldObjectRecord> get() = records.values.toList()

    /** Reads the index file, or its previous backup if a crash left the primary file broken or missing. */
    fun load() {
        records.clear()
        byChunk.clear()
        changed = false

        val tag = readTag(file) ?: readTag(backup) ?: return
        tag.getList(OBJECTS_KEY, Tag.TAG_COMPOUND.toInt()).forEach { element ->
            val entry = element as? CompoundTag ?: return@forEach
            val record = WorldObjectRecord.load(entry) ?: return@forEach
            index(record)
        }
    }

    operator fun get(uuid: UUID): WorldObjectRecord? = records[uuid]

    operator fun contains(uuid: UUID): Boolean = uuid in records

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

    /** Inserts or updates [record], reindexing dimension and chunk buckets whenever metadata changes. */
    fun put(record: WorldObjectRecord): Boolean {
        if (records[record.uuid] == record) return false
        unindex(record.uuid)
        index(record)
        changed = true
        return true
    }

    fun remove(uuid: UUID): Boolean {
        if (!unindex(uuid)) return false
        changed = true
        return true
    }

    /** Hands changed metadata to a background writer; a failed write is retried by the next flush. */
    fun flush() {
        if (!changed && !lastWriteFailed) return
        changed = false
        pending.set(snapshot())
        writer = writer.handleAsync({ _, _ -> writePending() }, Util.ioPool())
    }

    /** Waits for any in-flight write, then synchronously writes remaining changes on the calling thread. */
    fun close() {
        writer.handle { _, _ -> }.join()
        if (changed || lastWriteFailed || pending.get() != null) {
            changed = false
            pending.set(snapshot())
            writePending()
        }
    }

    private fun snapshot(): CompoundTag = CompoundTag().apply {
        putInt(VERSION_KEY, FORMAT_VERSION)
        put(OBJECTS_KEY, ListTag().apply {
            records.values.forEach { record -> add(record.save()) }
        })
    }

    private fun writePending() {
        val tag = pending.getAndSet(null) ?: return
        lastWriteFailed = !writeTag(tag)
    }

    private fun index(record: WorldObjectRecord) {
        records[record.uuid] = record
        byChunk.getOrPut(record.dimension, ::Long2ObjectOpenHashMap)
            .computeIfAbsent(record.chunk) { linkedSetOf() } += record.uuid
    }

    private fun unindex(uuid: UUID): Boolean {
        val record = records.remove(uuid) ?: return false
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
            HollowEngine.LOGGER.warn("Failed to read world object index from {}", path, exception)
            null
        }
    }

    private fun writeTag(tag: CompoundTag): Boolean {
        var temporary: Path? = null
        val written = try {
            Files.createDirectories(file.parent)
            temporary = Files.createTempFile(file.parent, file.name + "-", TEMPORARY_SUFFIX)
            NbtIo.writeCompressed(tag, temporary)
            val replaced = Util.safeReplaceOrMoveFile(file, temporary, backup, false)
            if (!replaced) HollowEngine.LOGGER.error("Failed to replace world object index {}", file)
            replaced
        } catch (exception: Exception) {
            HollowEngine.LOGGER.error("Failed to write world object index {}", file, exception)
            false
        }
        if (!written) temporary?.let { runCatching { Files.deleteIfExists(it) } }
        return written
    }

    private companion object {
        const val FORMAT_VERSION = 1
        const val VERSION_KEY = "version"
        const val OBJECTS_KEY = "objects"
        const val BACKUP_SUFFIX = "_old"
        const val TEMPORARY_SUFFIX = ".tmp"
    }
}
