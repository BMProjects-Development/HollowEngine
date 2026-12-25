package ru.hollowhorizon.hollowengine.common.ui.scene

import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.player.Player
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.network.HollowPacket
import ru.hollowhorizon.hollowengine.common.network.HollowPacketHandler
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelPicking
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelRaycast
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID

/** Registered by the server. An action must explicitly accept the sender, binding and payload. */
interface SceneUiAction {
    fun accepts(player: ServerPlayer, projection: UiProjection, widget: SceneObject, payload: CompoundTag): Boolean
    fun invoke(player: ServerPlayer, projection: UiProjection, widget: SceneObject, payload: CompoundTag)

    companion object {
        val registry = ExtensionPoints.create("hollowengine:ui/actions".rl, SceneUiAction::class)
    }
}

@Serializable
@HollowPacketHandler(HollowPacketHandler.Direction.TO_SERVER)
class SceneUiActionPacket(
    val level: String,
    val owner: @Serializable(ForUuid::class) UUID,
    val sourceOwner: @Serializable(ForUuid::class) UUID,
    val request: SceneUiRequest,
) : HollowPacket {
    override fun handle(player: Player) {
        val sender = player as? ServerPlayer ?: return
        val world = sender.serverLevel()
        if (world.dimension().location().toString() != level || !sender.isAlive || sender.isSpectator) return
        val entity = world.getEntity(owner)?.takeUnless { it.isRemoved } ?: return
        val scene = entity.sceneObjectOrNull?.scene ?: return
        if (scene.extensionOrNull<Entity>() !== entity) return
        val projection = scene.resolve(request.projectionNode)?.component(request.projectionId) as? UiProjection ?: return
        val surface = projection.resolveSurface() ?: return
        if (surface.scene.extensionOrNull<Entity>()?.uuid != sourceOwner) return
        if (projection.reachable(sender, entity, surface)) request.dispatch(sender, projection, surface)
    }
}

/** The transport establishes the viewer and the projection's owner. Widget authorization is shared. */
@Serializable
class SceneUiRequest(
    val projectionNode: SceneAddress,
    @Serializable(with = ForUuid::class) val projectionId: UUID,
    @Serializable(with = ForUuid::class) val sourceId: UUID,
    val widget: SceneAddress,
    @Serializable(with = ForUuid::class) val binding: UUID,
    val action: String,
    @Serializable(with = ForCompoundNBT::class) val payload: CompoundTag,
) {
    fun dispatch(sender: ServerPlayer, projection: UiProjection, surface: UiSurface) {
        val node = validatedWidget(projection, surface) ?: return
        if (node.component(binding) is UiWidget && action.startsWith("hollowengine:click/")) {
            val inputs = node.scene.extensionOrNull<SceneWidgetInput>() ?: return
            val token = inputs.token(node) ?: return
            if (action == widgetClickAction(token)) inputs.click(node, sender)
            return
        }
        val name = ResourceLocation.tryParse(action) ?: return
        val handler = SceneUiAction.registry.find(name) ?: return
        if (handler.accepts(sender, projection, node, payload)) handler.invoke(sender, projection, node, payload)
    }

    internal fun validatedWidget(projection: UiProjection, surface: UiSurface): SceneObject? {
        if (widget.isExternal || projectionNode.isExternal) return null
        val host = projection.sceneObject ?: return null
        if (host.address != projectionNode || !host.isActive || !host.isVisible ||
            host.component(projectionId) !== projection || !host.componentEnabled(projectionId) || host.isLocal(projectionId)
        ) return null
        if (projection.resolveSurface() !== surface || surface.componentId != sourceId || surface.owner.isLocal(sourceId)) return null
        val node = surface.scene.resolve(widget) ?: return null
        if (!node.isActive || !node.isVisible || !node.isInBranch(surface.sceneObject ?: return null) ||
            !node.componentEnabled(binding) || node.isLocal(binding)
        ) return null
        val component = node.component(binding) ?: return null
        if (!ComponentHierarchy.permitsActivation(node, component)) return null
        return when (component) {
            is UiAction -> node.takeIf {
                component.server && component.action == SurfaceAction.EVENT && component.event == action && payload.isEmpty
            }
            is UiScriptPanel if component.server && component.panel == action -> node
            is UiWidget -> node.takeIf {
                val token = node.scene.extensionOrNull<SceneWidgetInput>()?.token(node)
                component.isActive && token != null && action == widgetClickAction(token) && payload.isEmpty
            }
            else -> null
        }
    }
}

private fun UiProjection.reachable(sender: ServerPlayer, entity: Entity, source: UiSurface): Boolean {
    if (!isActive || !source.isActive) return false
    val node = sceneObject ?: return false
    val eye = sender.eyePosition
    val look = sender.lookAngle
    fun visible(target: SceneObject, influence: ViewInfluence): Boolean {
        val point = target.worldPoint()
        return influence.visibility(sender, eye, point) { point.subtract(eye).dot(look) > 0.0 } > 0f
    }
    return when (this) {
        is ScreenProjection -> {
            if (!interactive || !accepts(entity.uuid, sender.uuid)) return false
            val marker = node.componentOfType<UiMarker>()
            val target = if (marker == null) node else marker.resolveTarget() ?: return false
            if (marker != null && source.resolution?.valid() != true) return false
            if (marker != null && !marker.clampToEdge && target.worldPoint().subtract(eye).dot(look) <= 0.0) return false
            visible(target, influence)
        }
        is UiPanel -> {
            if (!interactive || !reach.isFinite() || reach <= 0f || !visible(node, influence)) return false
            val height = source.resolution?.panelHeight(width) ?: return false
            if (height <= 0f || !height.isFinite()) return false
            val placement = node.relativePlacement(eye).scale(width, height, 1f)
            val direction = Vector3f(look.x.toFloat(), look.y.toFloat(), look.z.toFloat())
            val hit = UiPanelPicking.hitOf(placement, 0.0, 0.0, 0.0, direction, doubleSided) ?: return false
            hit.first <= reach && !UiPanelRaycast(sender, eye, look).isOccluded(hit.first)
        }
        else -> false
    }
}
