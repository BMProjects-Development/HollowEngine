package ru.hollowhorizon.hollowengine.common.ui.scene

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.UiBoxMode
import ru.hollowhorizon.hollowengine.client.ui.style.UiImageFit
import ru.hollowhorizon.hollowengine.common.scene.*
import kotlin.reflect.KClass

/** Restricts a modifier to any one of these widget families. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.RUNTIME)
annotation class RequiresWidget(vararg val types: KClass<out UiWidget>)

/** A scene node may supply one widget. Only containers accept child widgets. */
abstract class UiWidget : Component()
abstract class UiContainer : UiWidget()
abstract class UiWidgetModifier : Component()

@Registerable
@Syncable
@SerialName("hollowengine:ui/box")
class UiBox(var mode: UiBoxMode = UiBoxMode.STACK) : UiContainer()

@Registerable
@Syncable
@SerialName("hollowengine:ui/row")
class UiRow : UiContainer()

@Registerable
@Syncable
@SerialName("hollowengine:ui/column")
class UiColumn : UiContainer()

@Registerable
@Syncable
@SerialName("hollowengine:ui/inline_flow")
class UiInlineFlow : UiContainer()

@Registerable
@Syncable
@SerialName("hollowengine:ui/text")
class UiText(
    var text: String = "",
    var translate: Boolean = false,
    var formatted: Boolean = false,
) : UiWidget()

@Registerable
@Syncable
@SerialName("hollowengine:ui/image")
class UiImage(
    var texture: String = "",
    var fit: UiImageFit = UiImageFit.CONTAIN,
) : UiWidget(), ComponentValidation {
    var surface: UiSurface? by componentRef()

    override fun configurationProblem(node: SceneObject) = SurfaceImages.problem(node, this)
}

@Registerable
@Syncable
@SerialName("hollowengine:ui/button")
class UiButton(
    var label: String = "",
    var translate: Boolean = false,
) : UiWidget()

@Registerable
@Syncable
@SerialName("hollowengine:ui/script_panel")
class UiScriptPanel(var panel: String = "", var server: Boolean = false) : UiWidget()

@Registerable
@Syncable
@SerialName("hollowengine:ui/action")
class UiAction(
    var action: SurfaceAction = SurfaceAction.TOGGLE,
    var event: String = "",
    var server: Boolean = false,
) : UiWidgetModifier() {
    var target: SceneObject? by nodeRef()
}
