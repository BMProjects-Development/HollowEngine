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
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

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
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.CONTAINERS)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.BOX_ID)
class UiBox : UiContainer()

@Registerable
@Syncable
@SerialName("hollowengine:ui/row")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.CONTAINERS)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Actions.ALIGN_ID)
class UiRow : UiContainer()

@Registerable
@Syncable
@SerialName("hollowengine:ui/column")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.CONTAINERS)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.View.SPLIT_ID)
class UiColumn : UiContainer()

@Registerable
@Syncable
@SerialName("hollowengine:ui/inline_flow")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.CONTAINERS)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.AUTO_SCROLL_ID)
class UiInlineFlow : UiContainer()

internal const val SCENE_VIEW_ID = "hollowengine:ui/scene_view"

/** A layout leaf with a local 3D camera. Zero rotation looks down -Z, the default faces the model. */
@AllowsChildren(Component::class)
@Registerable
@Syncable
@SerialName(SCENE_VIEW_ID)
@Runtime(ClientUiSceneView::class, LogicalSide.CLIENT)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.EMBEDDED)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.FILE_MODEL_ID)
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
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.CONTENT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.View.TEXT_ID)
class UiText(
    var text: String = "",
    var translate: Boolean = false,
    var formatted: Boolean = false,
) : UiWidget()

@Registerable
@Syncable
@SerialName("hollowengine:ui/image")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.CONTENT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.FILE_IMAGE_ID)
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
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.CONTENT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.INTERACTION_ID)
class UiButton(
    var label: String = "",
    var translate: Boolean = false,
) : UiWidget()

@Registerable
@Syncable
@SerialName("hollowengine:ui/script_panel")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.EMBEDDED)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.FILE_KTS_ID)
class UiScriptPanel(var panel: String = "", var server: Boolean = false) : UiWidget()

@Registerable
@Syncable
@SerialName("hollowengine:ui/action")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.INPUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.EVENTS_ID)
class UiAction(
    var action: SurfaceAction = SurfaceAction.TOGGLE,
    var event: String = "",
    var server: Boolean = false,
) : UiWidgetModifier() {
    var target: SceneObject? by nodeRef()
}
