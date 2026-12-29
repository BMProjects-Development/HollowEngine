package ru.hollowhorizon.hollowengine.common.ui.scene

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSpace
import ru.hollowhorizon.hollowengine.client.ui.UiInsets
import ru.hollowhorizon.hollowengine.client.ui.scene.ClientUiSceneView
import ru.hollowhorizon.hollowengine.client.ui.style.UiImageFit
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/** May run on a UI node whose transform is measured in pixels. Owner requirements still apply. */
interface UiCompatible

/** A scene node may supply one widget. Only containers accept child widgets. */
@RequiresComponent(UiSurface::class, search = ComponentSearch.SCOPE)
@RequiresComponent(UiSurface::class, UiContainer::class, search = ComponentSearch.PARENT, match = ComponentMatch.ANY)
@ExcludesComponent(UiWidget::class)
@AllowsChildren
abstract class UiWidget : Component(), UiCompatible

@AllowsChildren(UiCompatible::class)
abstract class UiContainer : UiWidget()

@RequiresComponent(UiWidget::class)
abstract class UiWidgetModifier : Component(), UiCompatible

@Registerable
@Syncable
@SerialName("hollowengine:ui/box")
@EditorCategory("hollowengine.gui.component_categories.containers")
@EditorIcon("hollowengine:textures/gui/icons/box.svg")
class UiBox : UiContainer()

@Registerable
@Syncable
@SerialName("hollowengine:ui/row")
@EditorCategory("hollowengine.gui.component_categories.containers")
@EditorIcon("hollowengine:textures/gui/icons/actions/align.svg")
class UiRow : UiContainer()

@Registerable
@Syncable
@SerialName("hollowengine:ui/column")
@EditorCategory("hollowengine.gui.component_categories.containers")
@EditorIcon("hollowengine:textures/gui/icons/view/split.svg")
class UiColumn : UiContainer()

@Registerable
@Syncable
@SerialName("hollowengine:ui/inline_flow")
@EditorCategory("hollowengine.gui.component_categories.containers")
@EditorIcon("hollowengine:textures/gui/icons/auto_scroll.svg")
class UiInlineFlow : UiContainer()

internal const val SCENE_VIEW_ID = "hollowengine:ui/scene_view"

/** A layout leaf with a local 3D camera. Zero rotation looks down -Z, the default faces the model. */
@AllowsChildren(Component::class)
@Registerable
@Syncable
@SerialName(SCENE_VIEW_ID)
@Runtime(ClientUiSceneView::class, LogicalSide.CLIENT)
@EditorCategory("hollowengine.gui.component_categories.embedded")
@EditorIcon("hollowengine:textures/gui/icons/file_model.svg")
open class UiSceneView(
    var fov: Float = 50f,
    var transparent: Boolean = true,
    var cameraPosition: Vec3f = DEFAULT_CAMERA_POSITION,
    var cameraRotation: Vec3f = DEFAULT_CAMERA_ROTATION,
) : UiWidget(), LocalSceneScope {
    var camera: SceneCamera? by componentRef()

    fun localCamera(): SceneCamera? = camera?.takeIf { it.sceneObject?.spatialScope === this }

    companion object {
        internal val DEFAULT_CAMERA_POSITION = Vec3f(0f, 1f, -3f)
        internal val DEFAULT_CAMERA_ROTATION = Vec3f(0f, ModelSpace.FRONT_CAMERA_YAW, 0f)
    }
}

@Registerable
@Syncable
@SerialName("hollowengine:ui/text")
@EditorCategory("hollowengine.gui.component_categories.content")
@EditorIcon("hollowengine:textures/gui/icons/view/text.svg")
class UiText(
    var text: String = "",
    var translate: Boolean = false,
    var formatted: Boolean = false,
) : UiWidget()

@Registerable
@Syncable
@SerialName("hollowengine:ui/image")
@EditorCategory("hollowengine.gui.component_categories.content")
@EditorIcon("hollowengine:textures/gui/icons/file_image.svg")
class UiImage(
    @EditorAsset("png", "svg")
    var texture: String = "",
    var fit: UiImageFit = UiImageFit.CONTAIN,
    var slice: UiInsets? = null,
    var provider: TextureSource.Output? = null,
) : UiWidget(), ComponentValidation {
    var surface: UiSurface? by componentRef()

    override fun configurationProblem(owner: ComponentOwner) = SurfaceImages.problem(owner as SceneObject, this)
}

@Registerable
@Syncable
@SerialName("hollowengine:ui/button")
@EditorCategory("hollowengine.gui.component_categories.content")
@EditorIcon("hollowengine:textures/gui/icons/interaction.svg")
class UiButton(
    var label: String = "",
    var translate: Boolean = false,
) : UiWidget()

@Registerable
@Syncable
@SerialName("hollowengine:ui/script_panel")
@EditorCategory("hollowengine.gui.component_categories.embedded")
@EditorIcon("hollowengine:textures/gui/icons/file_kts.svg")
class UiScriptPanel(var panel: String = "", var server: Boolean = false) : UiWidget()

@Registerable
@Syncable
@SerialName("hollowengine:ui/action")
@EditorCategory("hollowengine.gui.component_categories.input")
@EditorIcon("hollowengine:textures/gui/icons/events.svg")
class UiAction(
    var action: SurfaceAction = SurfaceAction.TOGGLE,
    var event: String = "",
    var server: Boolean = false,
) : UiWidgetModifier() {
    var target: SceneObject? by nodeRef()
}
