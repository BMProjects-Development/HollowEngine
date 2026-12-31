package ru.hollowhorizon.hollowengine.client.ui.scene

import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneUiActionPacket
import ru.hollowhorizon.hollowengine.common.ui.scene.UiProjection
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneUiRequest

internal fun routeSceneUiEvent(projection: UiProjection, event: SceneUiEvent) {
    if (event.serverBinding == null) {
        SceneUiEvent.post(event)
        return
    }
    val node = projection.sceneObject ?: return
    val owner = node.scene.extensionOrNull<Entity>() ?: return
    val level = Minecraft.getInstance().level ?: return
    if (owner.isRemoved || owner.level() !== level || owner.sceneObjectOrNull?.scene !== node.scene) return
    val source = projection.resolveSurface() ?: return
    val sourceOwner = source.scene.extensionOrNull<Entity>() ?: return
    SceneUiActionPacket(
        level.dimension().location().toString(), owner.uuid, sourceOwner.uuid, event.request(projection) ?: return,
    ).send()
}

fun SceneUiEvent.request(projection: UiProjection): SceneUiRequest? {
    val host = projection.sceneObject ?: return null
    val source = projection.resolveSurface() ?: return null
    return SceneUiRequest(host.address, projection.componentId, source.componentId, node, serverBinding ?: return null, name, payload)
}
