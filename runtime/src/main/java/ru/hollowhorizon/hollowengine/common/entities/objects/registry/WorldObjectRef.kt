package ru.hollowhorizon.hollowengine.common.entities.objects.registry

import kotlinx.coroutines.CancellationException
import net.minecraft.resources.ResourceKey
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.common.coroutines.Ref
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.utils.currentServer
import java.util.UUID

/**
 * Stable UUID handle to a [WorldObjectEntity] owned by [ServerWorldObjects], valid whether its chunk is loaded or not.
 */
class WorldObjectRef(
    val uuid: UUID,
    private val serverProvider: () -> MinecraftServer = ::currentServer,
) : Ref<WorldObjectEntity> {
    private val objects: ServerWorldObjects get() = serverProvider().worldObjects

    /** Whether this object still exists in the server registry. */
    val exists: Boolean get() = objects.record(uuid) != null

    /** Whether this object's live body currently stands in a loaded chunk. */
    val isLoaded: Boolean get() = objects.isLoaded(uuid)

    override val isLinkAlive: Boolean get() = exists

    /** Current metadata (live when instantiated, persisted otherwise), or `null` if absent; never loads chunks. */
    val metadata: WorldObjectRecord? get() = objects.record(uuid)

    val id: String? get() = metadata?.id

    val name: String? get() = metadata?.name

    val dimension: ResourceKey<Level>? get() = metadata?.dimension

    val position: Vec3? get() = metadata?.position

    /** Returns the live loaded body when its chunk is loaded, or `null` without building an off-world instance. */
    fun loadedOrNull(): WorldObjectEntity? = objects.loadedEntity(uuid)

    /**
     * Returns the object's single [WorldObjectEntity]: its live body when loaded, otherwise an off-world instance
     * built from the server registry that becomes the body once its chunk loads. Returns `null` once despawned.
     */
    fun resolveOrNull(): WorldObjectEntity? = objects.resolve(uuid)

    /** Resolves the object immediately (loaded or off-world), or cancels if it no longer exists. */
    override suspend fun resolve(): WorldObjectEntity =
        resolveOrNull() ?: throw CancellationException("WorldObject $uuid no longer exists")

    /** Moves this object to [position] in [level], even across unloaded chunks or dimensions. */
    fun teleportTo(level: ServerLevel, position: Vec3) = objects.teleport(uuid, level, position)

    /** Removes this object for good, whether loaded or unloaded. */
    fun despawn(): Boolean = objects.despawn(uuid)

    /** Alias for [despawn]. */
    fun remove(): Boolean = despawn()

    override fun equals(other: Any?) = other is WorldObjectRef && other.uuid == uuid

    override fun hashCode() = uuid.hashCode()

    override fun toString() = "WorldObjectRef($uuid)"
}

/** Handle to this world object in its owning server's registry. */
val WorldObjectEntity.ref: WorldObjectRef
    get() = WorldObjectRef(uuid) { requireNotNull(server) { "WorldObjectEntity $uuid is not bound to a server" } }

/** Handle to the world object with [uuid] scoped to this server. */
fun MinecraftServer.worldObjectRef(uuid: UUID): WorldObjectRef = WorldObjectRef(uuid) { this }
