package ru.hollowhorizon.hollowengine.common.ui.panels

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.panels.ClientUiPanel
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.RigAttachmentType
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach

private const val LANG = "hollowengine.gui.ui_panel"

/**
 * A panel declared in a `.ui.kts` script, hung on a scene node: a flat screen facing along +Z of its
 * place, [width] blocks across and as tall as the proportions of the panel make it.
 */
@Registerable
@Syncable
@Attach(SceneObject::class)
@Serializable
@SerialName("hollowengine:rig/ui_panel")
@EditorName("hollowengine.gui.rig_editor.kind_ui_panel")
@Runtime(ClientUiPanel::class, LogicalSide.CLIENT)
data class UiPanel(
    @EditorHidden
    val id: String = "panel",
    @EditorName("$LANG.panel")
    @EditorDescription("$LANG.panel.hint")
    @EditorNotAnimated
    val panel: String = "",
    @EditorName("$LANG.width")
    @EditorRange(min = 0.05)
    val width: Float = 1f,
    @EditorName("$LANG.interactive")
    @EditorNotAnimated
    val interactive: Boolean = true,
    @EditorName("$LANG.reach")
    @EditorRange(min = 0.5)
    val reach: Float = 5f,
    @EditorName("$LANG.emissive")
    val emissive: Boolean = true,
) {
    companion object {
        val TYPE = RigAttachmentType(
            "hollowengine:rig/ui_panel", UiPanel::class, UiPanel::id, serializer(),
            "hollowengine.gui.rig_editor.kind_ui_panel", { UiPanel(id = it) },
            allowedOnModel = true, editorColor = 0x5FB3E6,
        )
    }
}
