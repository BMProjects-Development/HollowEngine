package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import kotlinx.serialization.Serializable
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor.BindingRequests
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.editor.canEditEntities
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.worldObjects
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.network.HollowAddonPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.npcs.registry.npcs
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID

@Serializable
internal enum class BodyState { LIVE, UNLOADED, DEAD, INVALID }

@Serializable
internal data class BindingField(val type: String, val channels: Int)

@Serializable
internal data class BindingComponent(
    @Serializable(with = ForUuid::class) val id: UUID,
    val type: String,
    val fields: Map<String, BindingField>,
)

@Serializable
internal data class BindingNode(val address: SceneAddress, val components: List<BindingComponent>)

@Serializable
internal data class BindingEntry(
    val key: CutsceneLandmark, val name: String, val authorId: String?, val dimension: String,
    val state: BodyState, val basis: CutsceneBasis? = null, val nodes: List<BindingNode> = emptyList(),
    val source: ScenePrefab? = null, val rootName: String? = null, val body: CutsceneBasis? = null,
    val networkId: Int? = null,
) {
    val label get() = listOfNotNull(
        name.takeIf { it.isNotBlank() },
        authorId?.let { if(name.isNotBlank()) "($it)" else it }
    ).distinct().joinToString(" ").ifEmpty { key.uuid.toString() }

    fun inspect(entity: Entity?): BindingEntry {
        if (state == BodyState.DEAD) return this
        if (entity == null) return copy(state = BodyState.INVALID)
        if (!entity.isAlive) return copy(state = BodyState.DEAD)
        val root = entity.sceneObjectOrNull
        val pose = CutsceneLandmarks.pose(entity) ?: return copy(state = BodyState.INVALID)
        val hierarchy = buildList {
            fun describe(owner: ComponentOwner, address: SceneAddress) {
                val components = owner.components.mapNotNull { (id, value) ->
                    val type = ComponentRegistry.idFor(value::class) ?: return@mapNotNull null
                    BindingComponent(id, type.toString(), ComponentFields.animatable(value).associate {
                        it.name to BindingField(it.type.id, it.values.size)
                    })
                }
                add(BindingNode(address, components))
            }
            fun visit(node: SceneObject, address: SceneAddress) {
                describe(node, address)
                for (child in node.children) visit(child, address.child(child.name))
            }
            if (root != null) {
                describe(root.scene, SceneAddress.scene())
                visit(root, SceneAddress.self())
            }
        }
        val space = SceneWorldSpace.ofEntity(entity)
        return copy(name = name.ifBlank { entity.name.string }, dimension = entity.level().dimension().location().toString(),
            basis = pose, nodes = hierarchy, source = root?.let(ScenePrefab::capturePrimary), rootName = root?.name,
            body = CutsceneBasis(space.position.x, space.position.y, space.position.z, space.rotation))
    }
}

/** Only explicitly requested entries materialize unloaded bodies. No chunks or tickets are acquired. */
@Serializable
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
internal class BindingQuery(
    val request: String, val inspect: List<CutsceneLandmark>, val listAll: Boolean,
) : HollowAddonPacket {
    override fun handle(player: Player) {
        if (player !is ServerPlayer) return
        if (!player.canEditEntities()) {
            BindingReply(request, false, emptyList()).send(player)
            return
        }
        val server = player.serverLevel().server
        val npcs = server.npcs
        val objects = server.worldObjects
        val details = inspect.mapTo(hashSetOf()) { it.uuid }
        val rows = buildList {
            for (id in if (listAll) npcs.all.map { it.uuid } else details) {
                val record = npcs.record(id) ?: continue
                val state = when {
                    record.isDead -> BodyState.DEAD
                    npcs.isLoaded(id) -> BodyState.LIVE
                    else -> BodyState.UNLOADED
                }
                val live = server.getLevel(record.dimension)?.getEntity(id)
                val name = live?.name?.string ?: record.name.orEmpty()
                val row = BindingEntry(CutsceneLandmark(id, LandmarkKind.NPC), name, record.id,
                    record.dimension.location().toString(), state, networkId = live?.id)
                add(if (id in details && !record.isDead) row.inspect(npcs.resolve(id)) else row)
            }
            for (id in if (listAll) objects.all.map { it.uuid } else details) {
                val record = objects.record(id) ?: continue
                val state = if (objects.isLoaded(id)) BodyState.LIVE else BodyState.UNLOADED
                val row = BindingEntry(CutsceneLandmark(id, LandmarkKind.OBJECT), record.name, record.id,
                    record.dimension.location().toString(), state, networkId = objects.loadedEntity(id)?.id)
                add(if (id in details) row.inspect(objects.resolve(id)) else row)
            }
        }
        BindingReply(request, true, rows).send(player)
    }
}

@Serializable
@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
internal class BindingReply(val request: String, val allowed: Boolean, val entries: List<BindingEntry>) : HollowAddonPacket {
    override fun handle(player: Player) {
        if (isPhysicalClient && player.level().isClientSide) BindingRequests.receive(this)
    }
}
