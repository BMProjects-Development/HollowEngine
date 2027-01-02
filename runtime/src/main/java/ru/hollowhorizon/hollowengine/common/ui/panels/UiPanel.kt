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
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

enum class UiPanelBackdrop { UI_ONLY, WORLD }


/** A plane facing local +Z. An explicit surface wins, then a script panel, then the carrier's surface. */
@Registerable
@FormerComponentId("hollowengine:ui/world_projection")
@AllowMultiple
@Syncable
@SerialName(UiPanel.TYPE_ID)
@EditorName(Lang.Hollowengine.Gui.RigEditor.KIND_UI_PANEL)
@Runtime(ClientUiPanel::class, LogicalSide.CLIENT)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.INTERFACE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.FILM_ID)
open class UiPanel(
    @EditorName(Lang.Hollowengine.Gui.UiPanel.PANEL)
    @EditorDescription(Lang.Hollowengine.Gui.UiPanel.Panel.HINT)
    @EditorNotAnimated
    var panel: String = "",
    @EditorName(Lang.Hollowengine.Gui.UiPanel.WIDTH)
    @EditorDescription(Lang.Hollowengine.Gui.UiPanel.Width.HINT)
    @EditorRange(min = 0.05)
    var width: Float = 1f,
    @EditorName(Lang.Hollowengine.Gui.UiPanel.INTERACTIVE)
    @EditorNotAnimated
    var interactive: Boolean = true,
    @EditorName(Lang.Hollowengine.Gui.UiPanel.REACH)
    @EditorDescription(Lang.Hollowengine.Gui.UiPanel.Reach.HINT)
    @EditorRange(min = 0.5)
    var reach: Float = 5f,
    @EditorName(Lang.Hollowengine.Gui.UiPanel.EMISSIVE)
    var emissive: Boolean = true,
    @EditorName(Lang.Hollowengine.Gui.UiPanel.DOUBLE_SIDED)
    var doubleSided: Boolean = false,
    @EditorName(Lang.Hollowengine.Gui.UiPanel.INFLUENCE)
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
