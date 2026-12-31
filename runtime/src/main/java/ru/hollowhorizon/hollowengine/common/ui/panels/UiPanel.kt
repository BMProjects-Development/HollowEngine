package ru.hollowhorizon.hollowengine.common.ui.panels

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.panels.ClientUiPanel
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.FormerComponentId
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.common.scene.componentRef
import ru.hollowhorizon.hollowengine.common.scene.refAddress
import ru.hollowhorizon.hollowengine.common.ui.scene.UiProjection
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.ui.scene.ViewInfluence

enum class UiPanelBackdrop { UI_ONLY, WORLD }

private const val LANG = "hollowengine.gui.ui_panel"

/** A plane facing local +Z. An explicit surface wins, then a script panel, then the carrier's surface. */
@Registerable
@FormerComponentId("hollowengine:ui/world_projection")
@AllowMultiple
@Syncable
@SerialName(UiPanel.TYPE_ID)
@EditorName("hollowengine.gui.rig_editor.kind_ui_panel")
@Runtime(ClientUiPanel::class, LogicalSide.CLIENT)
@EditorCategory("hollowengine.gui.component_categories.interface")
@EditorIcon("hollowengine:textures/gui/icons/film.svg")
open class UiPanel(
    @EditorName("$LANG.panel")
    @EditorDescription("$LANG.panel.hint")
    @EditorNotAnimated
    var panel: String = "",
    @EditorName("$LANG.width")
    @EditorDescription("$LANG.width.hint")
    @EditorRange(min = 0.05)
    var width: Float = 1f,
    @EditorName("$LANG.interactive")
    @EditorNotAnimated
    var interactive: Boolean = true,
    @EditorName("$LANG.reach")
    @EditorDescription("$LANG.reach.hint")
    @EditorRange(min = 0.5)
    var reach: Float = 5f,
    @EditorName("$LANG.emissive")
    var emissive: Boolean = true,
    @EditorName("$LANG.double_sided")
    var doubleSided: Boolean = false,
    @EditorName("$LANG.influence")
    var influence: ViewInfluence = ViewInfluence(),
    @EditorNotAnimated
    var backdrop: UiPanelBackdrop = UiPanelBackdrop.UI_ONLY,
) : UiProjection() {
    override var source: UiSurface? by componentRef()

    internal val usesScript get() = panel.isNotBlank() && refAddress("source") == null

    override fun resolveSurface(): UiSurface? = if (usesScript) null else super.resolveSurface()

    companion object {
        const val TYPE_ID = "hollowengine:rig/ui_panel"
    }
}
