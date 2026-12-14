package ru.hollowhorizon.hollowengine.common.registry

import kotlinx.serialization.Serializable
import net.minecraft.Util
import net.minecraft.nbt.*
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.colliders.ColliderShapeTypes
import ru.hollowhorizon.hollowengine.common.coroutines.ServerRuntimeState
import ru.hollowhorizon.hollowengine.common.events.ClientEvent
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.entity.player.PlayerEvent
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler
import ru.hollowhorizon.hollowengine.common.models.AnimatorLayerTypes
import ru.hollowhorizon.hollowengine.common.models.AnimatorStateTypes
import ru.hollowhorizon.hollowengine.common.network.HollowPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.sounds.SoundFilterTypes
import ru.hollowhorizon.hollowengine.common.utils.PlayerPermissions
import ru.hollowhorizon.hollowengine.common.vfx.VfxModuleTypes
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.*
import kotlin.io.path.exists
import kotlin.io.path.name

/**
 * Snapshot of persisted addon-managed type IDs recorded for one world save.
 *
 * Keys are canonical registry IDs (for example `hollowengine:component_descriptors`), and values are sorted sets of
 * registered type IDs within that registry.
 */
data class WorldRegistrySnapshot(
    val registries: Map<String, Set<String>>,
) {
    /**
     * Returns the union of this snapshot and [other], keeping all previously recorded IDs while incorporating any
     * newly added ones.
     */
    fun mergeWith(other: WorldRegistrySnapshot): WorldRegistrySnapshot {
        val merged = TreeMap<String, Set<String>>()
        val allKeys = TreeSet<String>().apply {
            addAll(registries.keys)
            addAll(other.registries.keys)
        }
        for (registryId in allKeys) {
            val combined = TreeSet<String>()
            registries[registryId]?.let(combined::addAll)
            other.registries[registryId]?.let(combined::addAll)
            if (combined.isNotEmpty()) merged[registryId] = combined
        }
        return WorldRegistrySnapshot(merged)
    }

    fun save(): CompoundTag = CompoundTag().apply {
        putInt(VERSION_KEY, FORMAT_VERSION)
        val registriesTag = CompoundTag()
        for ((registryId, typeIds) in registries.toSortedMap()) {
            val list = ListTag()
            typeIds.sorted().forEach { id -> list.add(StringTag.valueOf(id)) }
            registriesTag.put(registryId, list)
        }
        put(REGISTRIES_KEY, registriesTag)
    }

    companion object {
        internal const val FORMAT_VERSION = 1
        internal const val VERSION_KEY = "version"
        internal const val REGISTRIES_KEY = "registries"

        internal fun loadResult(tag: CompoundTag): SnapshotReadResult {
            if (!tag.contains(VERSION_KEY, Tag.TAG_INT.toInt())) {
                return SnapshotReadResult.Unreadable("Missing schema version")
            }
            val version = tag.getInt(VERSION_KEY)
            if (version <= 0) {
                return SnapshotReadResult.Unreadable("Invalid schema version $version")
            }
            if (version > FORMAT_VERSION) {
                return SnapshotReadResult.UnsupportedSchema(version)
            }
            if (!tag.contains(REGISTRIES_KEY, Tag.TAG_COMPOUND.toInt())) {
                return SnapshotReadResult.Unreadable("Missing registries compound")
            }
            val registriesTag = tag.getCompound(REGISTRIES_KEY)
            val registries = TreeMap<String, Set<String>>()
            for (registryId in registriesTag.allKeys) {
                val rawList = registriesTag.get(registryId) as? ListTag
                    ?: return SnapshotReadResult.Unreadable("Registry '$registryId' is not a list")
                if (rawList.isNotEmpty() && rawList.elementType != Tag.TAG_STRING) {
                    return SnapshotReadResult.Unreadable(
                        "Registry '$registryId' list has unexpected element type ${rawList.elementType}"
                    )
                }
                val ids = TreeSet<String>()
                for (i in 0 until rawList.size) {
                    val value = rawList.getString(i)
                    if (value.isNotBlank()) ids += value
                }
                if (ids.isNotEmpty()) registries[registryId] = ids
            }
            return SnapshotReadResult.Loaded(WorldRegistrySnapshot(registries))
        }

        fun load(tag: CompoundTag): WorldRegistrySnapshot? = (loadResult(tag) as? SnapshotReadResult.Loaded)?.snapshot

        /**
         * Compares a prior world snapshot against the currently loaded registries.
         *
         * When [previous] is null (an old world lacking a prior snapshot, or a brand-new save), no removals or
         * warnings are reported.
         */
        fun diff(previous: WorldRegistrySnapshot?, current: WorldRegistrySnapshot): WorldRegistryDiff {
            if (previous == null) return WorldRegistryDiff.NO_PRIOR_SNAPSHOT
            val missing = LinkedHashMap<String, List<String>>()
            val added = LinkedHashMap<String, List<String>>()
            val allRegistries = LinkedHashSet<String>().apply {
                addAll(WorldRegistrySnapshotSources.TRACKED_REGISTRY_IDS)
                addAll(previous.registries.keys.sorted())
                addAll(current.registries.keys.sorted())
            }
            for (registryId in allRegistries) {
                val before = previous.registries[registryId].orEmpty()
                val now = current.registries[registryId].orEmpty()
                val removedIds = (before - now).sorted()
                val addedIds = (now - before).sorted()
                if (removedIds.isNotEmpty()) missing[registryId] = removedIds
                if (addedIds.isNotEmpty()) added[registryId] = addedIds
            }
            return WorldRegistryDiff(
                hadPriorSnapshot = true,
                missing = missing,
                added = added,
            )
        }
    }
}

/** One registry whose previously recorded type IDs are missing in the current session. */
@Serializable
data class MissingRegistryGroup(
    val registryId: String,
    val missingIds: List<String>,
)

/** Result of comparing a save's stored registry snapshot against the currently loaded registries. */
data class WorldRegistryDiff(
    val hadPriorSnapshot: Boolean,
    val missing: Map<String, List<String>> = emptyMap(),
    val added: Map<String, List<String>> = emptyMap(),
) {
    val hasMissing: Boolean get() = hadPriorSnapshot && missing.isNotEmpty()
    val hasAdded: Boolean get() = hadPriorSnapshot && added.isNotEmpty()
    val totalMissingCount: Int get() = missing.values.sumOf { it.size }
    val totalAddedCount: Int get() = added.values.sumOf { it.size }

    fun missingGroups(): List<MissingRegistryGroup> =
        missing.entries.map { (registryId, ids) -> MissingRegistryGroup(registryId, ids) }

    fun formatWarningLog(isDedicatedServer: Boolean): String = buildString {
        val sideLabel = if (isDedicatedServer) "Dedicated server" else "World"
        append(sideLabel)
        append(" loaded with ")
        append(totalMissingCount)
        append(" missing HollowEngine registry type(s) across ")
        append(missing.size)
        append(" registry(ies) compared to this save's snapshot:")
        for ((registryId, ids) in missing) {
            append("\n  - ").append(registryId).append(" (").append(ids.size).append("): ")
            append(ids.joinToString(", "))
        }
        append(
            "\nRestore the missing addons or use /he registry accept to acknowledge intentional removals."
        )
    }

    fun formatAdditionsLog(): String = buildString {
        append("World registry snapshot recorded ")
        append(totalAddedCount)
        append(" newly registered HollowEngine type(s): ")
        append(
            added.entries.joinToString("; ") { (registryId, ids) ->
                "$registryId (${ids.size}): ${ids.joinToString(", ")}"
            })
    }

    companion object {
        val EMPTY = WorldRegistryDiff(hadPriorSnapshot = false)
        val NO_PRIOR_SNAPSHOT = EMPTY
    }
}

/** Captures the current type IDs from every HollowEngine persisted polymorphic type registry. */
object WorldRegistrySnapshotSources {
    val COMPONENT_DESCRIPTORS: String = ComponentRegistry.key.toString()
    val ANIMATOR_LAYER_TYPES: String = AnimatorLayerTypes.point.id.toString()
    val ANIMATOR_STATE_TYPES: String = AnimatorStateTypes.point.id.toString()
    val COLLIDER_SHAPE_TYPES: String = ColliderShapeTypes.point.id.toString()
    val VFX_MODULE_TYPES: String = VfxModuleTypes.point.id.toString()
    val SOUND_FILTER_TYPES: String = SoundFilterTypes.point.id.toString()

    val TRACKED_REGISTRY_IDS: List<String> = listOf(
        COMPONENT_DESCRIPTORS,
        ANIMATOR_LAYER_TYPES,
        ANIMATOR_STATE_TYPES,
        COLLIDER_SHAPE_TYPES,
        VFX_MODULE_TYPES,
        SOUND_FILTER_TYPES,
    )

    fun capture(): WorldRegistrySnapshot {
        val registries = TreeMap<String, Set<String>>()
        putIfNonEmpty(registries, COMPONENT_DESCRIPTORS, ComponentRegistry.map { it.key.toString() })
        putIfNonEmpty(registries, ANIMATOR_LAYER_TYPES, AnimatorLayerTypes.all.map { it.id })
        putIfNonEmpty(registries, ANIMATOR_STATE_TYPES, AnimatorStateTypes.all.map { it.id })
        putIfNonEmpty(registries, COLLIDER_SHAPE_TYPES, ColliderShapeTypes.all.map { it.id })
        putIfNonEmpty(registries, VFX_MODULE_TYPES, VfxModuleTypes.all.map { it.id })
        putIfNonEmpty(registries, SOUND_FILTER_TYPES, SoundFilterTypes.all.map { it.id })
        return WorldRegistrySnapshot(registries)
    }

    private fun putIfNonEmpty(target: MutableMap<String, Set<String>>, key: String, ids: Collection<String>) {
        val sorted = ids.filterTo(TreeSet()) { it.isNotBlank() }
        if (sorted.isNotEmpty()) target[key] = sorted
    }
}

internal sealed interface SnapshotReadResult {
    data object Missing : SnapshotReadResult
    data class Loaded(val snapshot: WorldRegistrySnapshot) : SnapshotReadResult
    data class UnsupportedSchema(val version: Int) : SnapshotReadResult
    data class Unreadable(val reason: String, val cause: Throwable? = null) : SnapshotReadResult
}

/**
 * Per-save persistence and comparison of [WorldRegistrySnapshot].
 *
 * When a save is loaded with missing addon types, the persisted snapshot retains the union of the previously saved
 * type IDs and the currently loaded IDs so a missing-addon session never silently erases the evidence for the next
 * startup, while newly added types are still recorded.
 */
class WorldRegistrySnapshotStore(
    private val file: Path,
    private val captureCurrent: () -> WorldRegistrySnapshot = WorldRegistrySnapshotSources::capture,
) {
    private enum class StoreState { UNINITIALIZED, READY, READ_ONLY_PROTECTED }

    private var state: StoreState = StoreState.UNINITIALIZED
    private var persisted: WorldRegistrySnapshot? = null
    private var dirty: Boolean = false
    private var lastWriteFailed: Boolean = false
    private var primaryNeedsDirectRepair: Boolean = false

    var lastDiff: WorldRegistryDiff = WorldRegistryDiff.EMPTY
        private set

    val isWritable: Boolean get() = state == StoreState.READY

    private val backup: Path get() = file.resolveSibling(file.name + BACKUP_SUFFIX)

    /** Loads any prior snapshot from disk, diffs it against [captureCurrent], and updates the in-memory baseline. */
    fun loadAndCheck(): WorldRegistryDiff {
        val primaryRead = readSnapshot(file)
        val backupRead = if (primaryRead is SnapshotReadResult.Loaded) null else readSnapshot(backup)

        val saved: WorldRegistrySnapshot? = when (primaryRead) {
            is SnapshotReadResult.Loaded -> {
                state = StoreState.READY
                primaryNeedsDirectRepair = false
                primaryRead.snapshot
            }

            is SnapshotReadResult.UnsupportedSchema -> {
                HollowEngine.LOGGER.error(
                    "World registry snapshot {} uses unsupported schema version {} (supported: {}); leaving file untouched",
                    file,
                    primaryRead.version,
                    WorldRegistrySnapshot.FORMAT_VERSION,
                )
                state = StoreState.READ_ONLY_PROTECTED
                persisted = null
                dirty = false
                lastDiff = WorldRegistryDiff.EMPTY
                return lastDiff
            }

            is SnapshotReadResult.Missing -> when (backupRead) {
                is SnapshotReadResult.Loaded -> {
                    HollowEngine.LOGGER.warn(
                        "Recovering missing world registry snapshot {} from backup {}", file, backup
                    )
                    state = StoreState.READY
                    primaryNeedsDirectRepair = true
                    backupRead.snapshot
                }

                is SnapshotReadResult.UnsupportedSchema -> {
                    HollowEngine.LOGGER.error(
                        "World registry snapshot backup {} uses unsupported schema version {} (supported: {}); leaving files untouched",
                        backup,
                        backupRead.version,
                        WorldRegistrySnapshot.FORMAT_VERSION,
                    )
                    state = StoreState.READ_ONLY_PROTECTED
                    persisted = null
                    dirty = false
                    lastDiff = WorldRegistryDiff.EMPTY
                    return lastDiff
                }

                is SnapshotReadResult.Unreadable -> {
                    HollowEngine.LOGGER.error(
                        "World registry snapshot {} is missing and backup {} is unreadable ({}); refusing to overwrite",
                        file,
                        backup,
                        backupRead.reason,
                        backupRead.cause,
                    )
                    state = StoreState.READ_ONLY_PROTECTED
                    persisted = null
                    dirty = false
                    lastDiff = WorldRegistryDiff.EMPTY
                    return lastDiff
                }

                SnapshotReadResult.Missing, null -> {
                    state = StoreState.READY
                    primaryNeedsDirectRepair = false
                    null
                }
            }

            is SnapshotReadResult.Unreadable -> when (backupRead) {
                is SnapshotReadResult.Loaded -> {
                    HollowEngine.LOGGER.warn(
                        "World registry snapshot {} is unreadable ({}); recovering from backup {} without overwriting backup",
                        file,
                        primaryRead.reason,
                        backup,
                        primaryRead.cause,
                    )
                    state = StoreState.READY
                    primaryNeedsDirectRepair = true
                    backupRead.snapshot
                }

                is SnapshotReadResult.UnsupportedSchema -> {
                    HollowEngine.LOGGER.error(
                        "World registry snapshot {} is unreadable and backup {} uses unsupported schema version {}; leaving files untouched",
                        file,
                        backup,
                        backupRead.version,
                    )
                    state = StoreState.READ_ONLY_PROTECTED
                    persisted = null
                    dirty = false
                    lastDiff = WorldRegistryDiff.EMPTY
                    return lastDiff
                }

                SnapshotReadResult.Missing, is SnapshotReadResult.Unreadable, null -> {
                    HollowEngine.LOGGER.error(
                        "World registry snapshot {} is unreadable ({}) and no valid backup exists; refusing to overwrite",
                        file,
                        primaryRead.reason,
                        primaryRead.cause,
                    )
                    state = StoreState.READ_ONLY_PROTECTED
                    persisted = null
                    dirty = false
                    lastDiff = WorldRegistryDiff.EMPTY
                    return lastDiff
                }
            }
        }

        val current = captureCurrent()
        val diff = WorldRegistrySnapshot.diff(saved, current)
        val merged = saved?.mergeWith(current) ?: current
        persisted = merged
        dirty = saved == null || primaryNeedsDirectRepair || merged != saved
        lastDiff = diff
        return diff
    }

    /**
     * Recomputes the warning diff against the retained baseline using live registrations (for example after addon
     * hot-reload), incorporating any newly added types into the retained baseline without erasing missing ones.
     */
    fun currentDiff(): WorldRegistryDiff {
        if (state != StoreState.READY) return WorldRegistryDiff.EMPTY
        val baseline = persisted ?: return WorldRegistryDiff.EMPTY
        val current = captureCurrent()
        val merged = baseline.mergeWith(current)
        if (merged != baseline) {
            persisted = merged
            dirty = true
        }
        val diff = WorldRegistrySnapshot.diff(baseline, current)
        lastDiff = diff
        return diff
    }

    /** Merges any mid-session additions into the retained baseline and writes to disk only when initialized and writable. */
    fun save() {
        if (state != StoreState.READY) return
        val current = captureCurrent()
        val existing = persisted
        val next = existing?.mergeWith(current) ?: current
        if (existing == null || next != existing) {
            persisted = next
            dirty = true
        }
        if (!dirty && !lastWriteFailed && !primaryNeedsDirectRepair && file.exists()) return
        writeSnapshot(next)
    }

    /** Only acknowledge the exact missing types that the user reviewed. */
    fun acceptChanges(expected: List<MissingRegistryGroup>): Boolean {
        if (!isWritable || expected.isEmpty()) return false
        val previous = persisted ?: return false
        val current = captureCurrent()
        if (WorldRegistrySnapshot.diff(previous, current).missingGroups() != expected) return false
        if (!writeSnapshot(current)) return false
        persisted = current
        lastDiff = WorldRegistrySnapshot.diff(current, current)
        return true
    }

    private fun writeSnapshot(snapshot: WorldRegistrySnapshot): Boolean {
        val written = if (primaryNeedsDirectRepair) {
            writeDirectRepair(snapshot.save())
        } else {
            writeTag(snapshot.save())
        }
        lastWriteFailed = !written
        if (written) {
            dirty = false
            primaryNeedsDirectRepair = false
        }
        return written
    }

    fun close() {
        save()
    }

    private fun readSnapshot(path: Path): SnapshotReadResult = Companion.readSnapshot(path)

    /** Replaces a missing/corrupt primary directly without rotating corrupt bytes over the healthy backup. */
    private fun writeDirectRepair(tag: CompoundTag): Boolean {
        var temporary: Path? = null
        val written = try {
            Files.createDirectories(file.parent)
            temporary = Files.createTempFile(file.parent, file.name + "-", TEMPORARY_SUFFIX)
            NbtIo.writeCompressed(tag, temporary)
            try {
                Files.move(
                    temporary,
                    file,
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: Exception) {
                Files.move(temporary, file, StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } catch (exception: Exception) {
            HollowEngine.LOGGER.error("Failed to repair world registry snapshot {}", file, exception)
            false
        }
        if (!written) temporary?.let { runCatching { Files.deleteIfExists(it) } }
        return written
    }

    private fun writeTag(tag: CompoundTag): Boolean {
        var temporary: Path? = null
        val written = try {
            Files.createDirectories(file.parent)
            temporary = Files.createTempFile(file.parent, file.name + "-", TEMPORARY_SUFFIX)
            NbtIo.writeCompressed(tag, temporary)
            val replaced = Util.safeReplaceOrMoveFile(file, temporary, backup, false)
            if (!replaced) HollowEngine.LOGGER.error("Failed to replace world registry snapshot {}", file)
            replaced
        } catch (exception: Exception) {
            HollowEngine.LOGGER.error("Failed to write world registry snapshot {}", file, exception)
            false
        }
        if (!written) temporary?.let { runCatching { Files.deleteIfExists(it) } }
        return written
    }

    companion object {
        private const val BACKUP_SUFFIX = "_old"
        private const val TEMPORARY_SUFFIX = ".tmp"

        fun snapshotFile(levelRoot: Path): Path = levelRoot.resolve("hollowengine").resolve("registry-snapshot.dat")

        /**
         * Inspects a world's stored registry snapshot without modifying disk state or opening a level session.
         *
         * Returns [WorldRegistryDiff.EMPTY] for old/new worlds without a prior snapshot or when the snapshot cannot be
         * safely parsed.
         */
        fun inspect(
            levelRoot: Path,
            captureCurrent: () -> WorldRegistrySnapshot = WorldRegistrySnapshotSources::capture,
        ): WorldRegistryDiff = inspectFile(snapshotFile(levelRoot), captureCurrent)

        fun inspectFile(
            file: Path,
            captureCurrent: () -> WorldRegistrySnapshot = WorldRegistrySnapshotSources::capture,
        ): WorldRegistryDiff {
            val saved = when (val primaryRead = readSnapshot(file)) {
                is SnapshotReadResult.Loaded -> primaryRead.snapshot
                is SnapshotReadResult.UnsupportedSchema -> return WorldRegistryDiff.EMPTY
                is SnapshotReadResult.Missing, is SnapshotReadResult.Unreadable -> {
                    val backup = file.resolveSibling(file.name + BACKUP_SUFFIX)
                    (readSnapshot(backup) as? SnapshotReadResult.Loaded)?.snapshot ?: return WorldRegistryDiff.EMPTY
                }
            }
            return WorldRegistrySnapshot.diff(saved, captureCurrent())
        }

        private fun readSnapshot(path: Path): SnapshotReadResult {
            if (!path.exists()) return SnapshotReadResult.Missing
            return try {
                val tag = NbtIo.readCompressed(path, NbtAccounter.unlimitedHeap())
                WorldRegistrySnapshot.loadResult(tag)
            } catch (exception: Exception) {
                SnapshotReadResult.Unreadable(exception.message ?: exception.javaClass.simpleName, exception)
            }
        }
    }
}

/** Client-side event fired when the server reports missing persisted registry types on world entry. */
class WorldRegistryWarningEvent(val groups: List<MissingRegistryGroup>) : ClientEvent {
    companion object : EventHandler<WorldRegistryWarningEvent>()
}

/** Delivers missing registry type groups from server to an authorized client without referencing client classes. */
@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class WorldRegistryWarningPacket(
    val groups: List<MissingRegistryGroup>,
) : HollowPacket {
    override fun handle(player: Player) {
        if (groups.isEmpty()) return
        WorldRegistryWarningEvent.post(WorldRegistryWarningEvent(groups))
    }
}

@SubscribeEvent
fun onPlayerJoinNotifyMissingRegistryTypes(event: PlayerEvent.Join) {
    val player = event.player as? ServerPlayer ?: return
    val server = player.server
    val diff = ServerRuntimeState.contextOrNull(server)?.currentRegistryDiff() ?: return
    if (!diff.hasMissing) return
    if (!server.isSingleplayerOwner(player.gameProfile) && !player.hasPermissions(PlayerPermissions.GAMEMASTER)) return
    WorldRegistryWarningPacket(diff.missingGroups()).send(player)
}
