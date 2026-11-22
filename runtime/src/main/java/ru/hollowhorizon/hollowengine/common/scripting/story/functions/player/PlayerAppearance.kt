package ru.hollowhorizon.hollowengine.common.scripting.story.functions.player

import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.PlayerArms
import ru.hollowhorizon.hollowengine.common.attachments.components.PlayerSkinComponent

/**
 * The arm shape this player renders with.
 *
 * ```kotlin
 * player.arms = PlayerArms.SLIM
 * player.arms = null // back to default player profile
 * ```
 */
var Player.arms: PlayerArms?
    get() = skinComponent()?.arms
    set(value) = editSkinComponent { it.copy(arms = value) }

/**
 * Overrides this player's vanilla skin texture (a resource location or `#skin` / `#skin:<name>`).
 */
var Player.skin: String?
    get() = skinComponent()?.skin?.takeIf(String::isNotBlank)
    set(value) = editSkinComponent { it.copy(skin = value.orEmpty()) }

/**
 * Overrides this player's vanilla cape texture (a resource location or `#cape` / `#cape:<name>`).
 */
var Player.cape: String?
    get() = skinComponent()?.cape?.takeIf(String::isNotBlank)
    set(value) = editSkinComponent { it.copy(cape = value.orEmpty()) }

/**
 * Overrides this player's vanilla elytra texture (a resource location or `#elytra` / `#elytra:<name>`).
 */
var Player.elytra: String?
    get() = skinComponent()?.elytra?.takeIf(String::isNotBlank)
    set(value) = editSkinComponent { it.copy(elytra = value.orEmpty()) }

private fun Player.skinComponent(): PlayerSkinComponent? {
    val id = ComponentDescriptorRegistry.idFor(PlayerSkinComponent::class) ?: return null
    return AttachmentRegistry.componentsById(this)[id] as? PlayerSkinComponent
}

private fun Player.editSkinComponent(change: (PlayerSkinComponent) -> PlayerSkinComponent) {
    val id = ComponentDescriptorRegistry.idFor(PlayerSkinComponent::class) ?: return
    val components = AttachmentRegistry.componentsById(this)
    val current = components[id] as? PlayerSkinComponent ?: PlayerSkinComponent()
    val updated = change(current)
    if (updated == current) return
    if (updated.isEmpty) components.remove(id) else components[id] = updated
}
