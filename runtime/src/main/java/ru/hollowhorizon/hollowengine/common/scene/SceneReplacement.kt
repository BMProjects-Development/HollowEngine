package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import net.minecraft.Util
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** A visual exclusion in views presenting this scene. The original need not be loaded or even exist. */
@Registerable
@SerialName(SceneReplacement.ID)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.ENVIRONMENT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.View.PREVIEW_ID)
class SceneReplacement(@EditorNotAnimated var original: UUID = Util.NIL_UUID) : Component() {
    companion object {
        const val ID = "hollowengine:scene_replacement"
    }
}
