@file:UseSerializers(ForResourceLocation::class, ForCompoundNBT::class, ForUuid::class)

package ru.hollowhorizon.hollowengine.common.attachments.editor

import kotlinx.serialization.Polymorphic
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.json.JsonObject
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.client.ui.entity.EntityEditorClient
import ru.hollowhorizon.hollowengine.common.attachments.api.scene
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.attachments.sync.EntityStateSync
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.entities.objects.WorldObjectEntity
import ru.hollowhorizon.hollowengine.common.network.HollowPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.NODE_SCRIPT_EXTENSION
import ru.hollowhorizon.hollowengine.common.scripting.execution.ServerScriptAccessDenied
import ru.hollowhorizon.hollowengine.common.scripting.execution.canControlServerScripts
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeTypes
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptRuntime
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import ru.hollowhorizon.hollowengine.common.slots.*
import ru.hollowhorizon.hollowengine.common.ui.net.UiSessionManager
import ru.hollowhorizon.hollowengine.common.utils.PlayerPermissions
import ru.hollowhorizon.hollowengine.common.utils.mcTranslate
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForResourceLocation
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID

/**
 * Everything the editor needs about one entity, in one packet: its full [SceneObject] tree
 * (including server-only components), virtual Minecraft entity state, and attached scripts.
 */
@Serializable
data class EntityEditorSnapshot(
    val entityId: Int,
    val entityUuid: UUID = UUID(0L, 0L),
    val title: String = "",
    val typeId: String = "",
    val isPlayer: Boolean = false,
    val sceneData: ScenePrefab = ScenePrefab.empty(),
    val virtual: List<@Polymorphic Any> = emptyList(),
    val attachedScripts: List<ScriptEditorInfo> = emptyList(),
    val availableScripts: List<String> = emptyList(),
    val scriptFiles: List<String> = emptyList(),
    val hasSlots: Boolean = false,
    val primary: String? = null,
    val sceneSource: SceneSource? = null,
)

fun Player.canEditEntities(): Boolean = hasPermissions(PlayerPermissions.GAMEMASTER)

object EntityEditorService {
    fun snapshot(entity: Entity): EntityEditorSnapshot {
        val files = ScriptRegistry.list()
        val sceneData = ScenePrefab.capture(entity.scene)

        return EntityEditorSnapshot(
            entityId = entity.id,
            entityUuid = entity.uuid,
            title = entity.displayName?.string ?: entity.name.string,
            typeId = BuiltInRegistries.ENTITY_TYPE.getKey(entity.type).toString(),
            isPlayer = entity is Player,
            sceneData = sceneData,
            primary = entity.sceneObjectOrNull?.name,
            sceneSource = entity.scene.sceneSource,
            virtual = VirtualComponentRegistry.read(entity),
            attachedScripts = NodeScriptRuntime.editors(entity),
            availableScripts = files.mapNotNull { script ->
                if (!script.path.endsWith(".$NODE_SCRIPT_EXTENSION")) return@mapNotNull null
                val key = NodeTypes.key(script)
                val type = ComponentRegistry.ofOrNull(key) ?: return@mapNotNull NodeTypes.clientPath(key)
                if (NodeTypes.acceptsEntity(type, entity, entity.sceneObjectOrNull)) ScriptRegistry.display(script) else null
            }.sorted(),
            scriptFiles = files.map(ScriptRegistry::display).sorted(),
            hasSlots = entity is LivingEntity,
        )
    }

    fun sendState(player: ServerPlayer, entity: Entity) {
        EntityEditorStatePacket(snapshot(entity)).send(player)
    }

    fun applySceneEdit(entity: Entity, edit: SceneEdit): Boolean {
        val applied = runCatching {
            SceneWorldVariant.edit(entity.scene, edit, syncOnly = false)
        }.getOrDefault(false)
        if (!applied) return false
        EntityStateSync.markDirty(entity)
        (entity as? WorldObjectEntity)?.onComponentsChanged()
        return true
    }

    fun applyVirtual(entity: Entity, component: Any): Boolean =
        VirtualComponentRegistry.apply(entity, component)
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class RequestEntityEditorPacket(val entityId: Int) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val target = player.level().getEntity(entityId) ?: return
        EntityEditorService.sendState(player as? ServerPlayer ?: return, target)
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class EntityEditorStatePacket(val state: EntityEditorSnapshot) : HollowPacket {
    override fun handle(player: Player) = EntityEditorClient.accept(state)
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class EditEntityScenePacket(
    val entityId: Int,
    val entityUuid: UUID,
    val edit: SceneEdit,
) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val requester = player as? ServerPlayer ?: return
        val target = player.level().getEntity(entityId)?.takeIf { it.uuid == entityUuid } ?: return
        EntityEditorService.applySceneEdit(target, edit)
        EntityEditorService.sendState(requester, target)
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class SetEntityVirtualComponentPacket(
    val entityId: Int,
    val component: @Polymorphic Any,
) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val requester = player as? ServerPlayer ?: return
        val target = player.level().getEntity(entityId) ?: return
        EntityEditorService.applyVirtual(target, component)
        EntityEditorService.sendState(requester, target)
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class EntityNodeScriptPacket(val entityId: Int, val path: String, val attach: Boolean) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val requester = player as? ServerPlayer ?: return
        val target = player.level().getEntity(entityId) ?: return
        if (!requester.canControlServerScripts()) {
            requester.sendSystemMessage(ServerScriptAccessDenied.mcTranslate())
            EntityEditorService.sendState(requester, target)
            return
        }
        val script = ScriptRegistry.parse(path)
        if (attach) NodeScriptRuntime.attach(target, script) else NodeScriptRuntime.detach(target, script)
        EntityEditorService.sendState(requester, target)
    }
}


@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class SetEntityScriptValuesPacket(val entityId: Int, val path: String, val values: String) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val requester = player as? ServerPlayer ?: return
        val target = player.level().getEntity(entityId) ?: return
        if (!requester.canControlServerScripts()) {
            requester.sendSystemMessage(ServerScriptAccessDenied.mcTranslate())
            EntityEditorService.sendState(requester, target)
            return
        }
        val parsed = runCatching { ScriptEditorJson.parseToJsonElement(values) as? JsonObject }.getOrNull() ?: return
        NodeScriptRuntime.applyEditorValues(target, path, parsed)
    }
}


object EntityEditorSlots {
    const val EQUIPMENT = "equipment"
    const val INVENTORY = "inventory"

    val SURFACE: ResourceLocation = ResourceLocation.fromNamespaceAndPath("hollowengine", "entity_editor_slots")
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
@Serializable
class RequestEntitySlotsPacket(val entityId: Int) : HollowPacket {
    override fun handle(player: Player) {
        if (!player.canEditEntities()) return
        val owner = player as? ServerPlayer ?: return
        val target = owner.level().getEntity(entityId) ?: return
        val living = target as? LivingEntity
        val inventory = (target as? NpcEntity)?.inventory
        if (living == null || inventory == null) return

        val equipmentSlots = EquipmentSource.All

        val session = UiSessionManager.openHeadless(owner, EntityEditorSlots.SURFACE) {
            slots {
                zone(EntityEditorSlots.EQUIPMENT, EquipmentSource(living, equipmentSlots)) {
                    role = SlotZoneRole.NONE
                    copyOnClick = true
                }
                zone(EntityEditorSlots.INVENTORY, NpcInventorySource(inventory)) {
                    role = SlotZoneRole.NONE
                    copyOnClick = true
                }

                playerZones(owner, storage = SlotZoneRole.NONE, armor = null, offhand = null)
            }
        }
        EntitySlotsSessionPacket(entityId, session.id).send(owner)
    }
}

@HollowPacketHandler(HollowPacketHandler.Direction.TO_CLIENT)
@Serializable
class EntitySlotsSessionPacket(val entityId: Int, val sessionId: Int) : HollowPacket {
    override fun handle(player: Player) = EntityEditorClient.acceptSlots(entityId, sessionId)
}
