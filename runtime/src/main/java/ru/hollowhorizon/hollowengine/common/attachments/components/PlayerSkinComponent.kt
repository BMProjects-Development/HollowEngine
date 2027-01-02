package ru.hollowhorizon.hollowengine.common.attachments.components

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import kotlinx.serialization.Serializable
import net.minecraft.world.entity.player.Player
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresExtension
import ru.hollowhorizon.hollowengine.common.scene.RootOnly
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** Arm shape of a vanilla player model: three pixels wide, or four. */
@Serializable
enum class PlayerArms { WIDE, SLIM }

/**
 * Appearance overrides for a vanilla [Player]: skin, cape, elytra (accepting resource locations or
 * `#skin`/`#cape`/`#elytra` texture presets) and arm shape.
 */
@Registerable
@RootOnly
@RequiresExtension(Player::class)
@Syncable
@SerialName("hollowengine:player_skin")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ENTITIES)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.PLAYERS_ID)
class PlayerSkinComponent(
    @EditorAsset("png")
    @Persistent var skin: String = "",
    @EditorAsset("png")
    @Persistent var cape: String = "",
    @EditorAsset("png")
    @Persistent var elytra: String = "",
    @Persistent var arms: PlayerArms? = null,
) : Component() {
    val isEmpty: Boolean get() = skin.isBlank() && cape.isBlank() && elytra.isBlank() && arms == null
}
