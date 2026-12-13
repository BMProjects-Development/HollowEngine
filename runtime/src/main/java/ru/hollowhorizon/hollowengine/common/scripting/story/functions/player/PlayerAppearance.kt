package ru.hollowhorizon.hollowengine.common.scripting.story.functions.player

import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.common.attachments.api.componentOrNull
import ru.hollowhorizon.hollowengine.common.attachments.api.removeComponent
import ru.hollowhorizon.hollowengine.common.attachments.api.set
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
    set(value) = editSkinComponent { arms = value }

/**
 * Overrides this player's vanilla skin texture (a resource location or `#skin` / `#skin:<name>`).
 */
var Player.skin: String?
    get() = skinComponent()?.skin?.takeIf(String::isNotBlank)
    set(value) = editSkinComponent { skin = value.orEmpty() }

/**
 * Overrides this player's vanilla cape texture (a resource location or `#cape` / `#cape:<name>`).
 */
var Player.cape: String?
    get() = skinComponent()?.cape?.takeIf(String::isNotBlank)
    set(value) = editSkinComponent { cape = value.orEmpty() }

/**
 * Overrides this player's vanilla elytra texture (a resource location or `#elytra` / `#elytra:<name>`).
 */
var Player.elytra: String?
    get() = skinComponent()?.elytra?.takeIf(String::isNotBlank)
    set(value) = editSkinComponent { elytra = value.orEmpty() }

private fun Player.skinComponent(): PlayerSkinComponent? = componentOrNull()

private fun Player.editSkinComponent(change: PlayerSkinComponent.() -> Unit) {
    val existing = skinComponent()
    if (existing != null) {
        existing.change()
        if (existing.isEmpty) removeComponent<PlayerSkinComponent>()
        return
    }
    val created = PlayerSkinComponent().apply(change)
    if (!created.isEmpty) this set created
}
