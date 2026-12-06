package ru.hollowhorizon.hollowengine.common.entities.objects.registry

import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.common.coroutines.Ref
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.utils.currentServer
import java.util.UUID

/**
 * Stable UUID handle to a [WorldObjectEntity] that works before its chunk loads and after its chunk unloads.
 *
 * Implements [Ref] so existing coroutine, editor, and cutscene reference infrastructure can await or read it
 * without forcing chunk loading.
 */
class WorldObjectRef(
    val uuid: UUID,
    private val serverProvider: () -> MinecraftServer = ::currentServer,
) : Ref<WorldObjectEntity> {
    private val objects: ServerWorldObjects get() = serverProvider().worldObjects

    /** Whether the world object still exists in this server's index or loaded levels. */
    val exists: Boolean get() = objects.record(uuid) != null

    /** Whether the world object's live entity is currently loaded in a chunk. */
    val isLoaded: Boolean get() = objects.isLoaded(uuid)

    override val isLinkAlive: Boolean get() = isLoaded

    /** Current metadata (live when loaded, persisted when unloaded), or null if absent; never loads chunks. */
    val metadata: WorldObjectRecord? get() = objects.record(uuid)

    val name: String? get() = metadata?.name

    val dimension: ResourceKey<Level>? get() = metadata?.dimension

    val position: Vec3? get() = metadata?.position

    /** Returns the live loaded entity when its chunk is loaded, or null without forcing chunk loading. */
    fun loadedOrNull(): WorldObjectEntity? = objects.loadedEntity(uuid)

    /**
     * Returns the live entity immediately when loaded, otherwise suspends until it genuinely attaches to a server
     * level without forcing chunk loading.
     */
    override suspend fun resolve(): WorldObjectEntity = objects.awaitLoaded(uuid)

    /**
     * Discards this world object and forgets its metadata if currently loaded; returns `false` and retains
     * metadata when unloaded or absent.
     */
    fun remove(): Boolean = objects.remove(uuid)

    override fun equals(other: Any?): Boolean = other is WorldObjectRef && other.uuid == uuid

    override fun hashCode(): Int = uuid.hashCode()

    override fun toString(): String = "WorldObjectRef($uuid)"
}

/** Handle to this world object in its owning server's UUID index. */
val WorldObjectEntity.ref: WorldObjectRef
    get() = WorldObjectRef(uuid) { requireNotNull(server) { "WorldObjectEntity $uuid is not bound to a server" } }

/** Handle to the world object with [uuid] scoped to this server. */
fun MinecraftServer.worldObjectRef(uuid: UUID): WorldObjectRef = WorldObjectRef(uuid) { this }
