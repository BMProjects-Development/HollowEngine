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
import ru.hollowhorizon.hollowengine.common.ui.scene.ViewInfluence

private const val LANG = "hollowengine.gui.ui_panel"

/** Geometry and input settings shared by script panels and scene surfaces. Distances are in blocks. */
interface WorldPanelSpec {
    val width: Float
    val interactive: Boolean
    val reach: Float
    val emissive: Boolean
    val doubleSided: Boolean get() = false
    val influence: ViewInfluence get() = ViewInfluence.Unrestricted
}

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
    override var width: Float = 1f,
    @EditorName("$LANG.interactive")
    @EditorNotAnimated
    override var interactive: Boolean = true,
    @EditorName("$LANG.reach")
    @EditorRange(min = 0.5)
    override var reach: Float = 5f,
    @EditorName("$LANG.emissive")
    override var emissive: Boolean = true,
) : Component(), WorldPanelSpec {
    companion object {
        const val TYPE_ID = "hollowengine:rig/ui_panel"
    }
}
