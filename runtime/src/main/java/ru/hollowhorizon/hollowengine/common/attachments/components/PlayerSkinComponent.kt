package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.scene.RequiresCapability
import ru.hollowhorizon.hollowengine.common.scene.RootOnly

/** Arm shape of a vanilla player model: three pixels wide, or four. */
@Serializable
enum class PlayerArms { WIDE, SLIM }

/**
 * Appearance overrides for a vanilla [Player]: skin, cape, elytra (accepting resource locations or
 * `#skin`/`#cape`/`#elytra` texture presets) and arm shape.
 */
@Registerable
@RootOnly
@RequiresCapability(Player::class)
@Syncable
@Serializable
@SerialName("hollowengine:player_skin")
data class PlayerSkinComponent(
    @EditorAsset("png")
    val skin: String = "",
    @EditorAsset("png")
    val cape: String = "",
    @EditorAsset("png")
    val elytra: String = "",
    val arms: PlayerArms? = null,
) {
    val isEmpty: Boolean get() = skin.isBlank() && cape.isBlank() && elytra.isBlank() && arms == null
}
