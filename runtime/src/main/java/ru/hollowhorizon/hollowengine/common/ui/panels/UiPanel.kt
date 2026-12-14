package ru.hollowhorizon.hollowengine.common.ui.panels

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.panels.ClientUiPanel
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.WorldSpace
import ru.hollowhorizon.hollowengine.common.scene.Runtime

private const val LANG = "hollowengine.gui.ui_panel"

/**
 * A panel declared in a `.ui.kts` script, hung on a scene node: a flat screen facing along +Z of its
 * place, [width] blocks across and as tall as the proportions of the panel make it.
 */
@Registerable
@AllowMultiple
@Syncable
@SerialName(UiPanel.TYPE_ID)
@EditorName("hollowengine.gui.rig_editor.kind_ui_panel")
@Runtime(ClientUiPanel::class, LogicalSide.CLIENT)
@WorldSpace
open class UiPanel(
    @EditorName("$LANG.panel")
    @EditorDescription("$LANG.panel.hint")
    @EditorNotAnimated
    var panel: String = "",
    @EditorName("$LANG.width")
    @EditorRange(min = 0.05)
    var width: Float = 1f,
    @EditorName("$LANG.interactive")
    @EditorNotAnimated
    var interactive: Boolean = true,
    @EditorName("$LANG.reach")
    @EditorRange(min = 0.5)
    var reach: Float = 5f,
    @EditorName("$LANG.emissive")
    var emissive: Boolean = true,
) : Component() {
    companion object {
        const val TYPE_ID = "hollowengine:rig/ui_panel"
    }
}
