package ru.hollowhorizon.hollowengine.common.ui.scene

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.scene.ModifierBindings
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.scene.*

/** Component identity and attachment rules live here. The schema plugin derives the fields below. */
abstract class UiStyleModifier : UiWidgetModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/gap")
@RequiresWidget(UiContainer::class)
class UiGap : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/size")
class UiSize : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/padding")
class UiPadding : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/margin")
class UiMargin : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/align")
class UiAlign : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/layer")
class UiLayer : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/style")
class UiStyle(var tags: List<String> = emptyList()) : UiWidgetModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/background")
class UiBackground : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/border")
class UiBorder : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/opacity")
class UiOpacity : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/clip")
class UiClip : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/text_style")
@RequiresWidget(UiText::class, UiButton::class)
class UiTextStyle : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/scroll")
@RequiresWidget(UiContainer::class)
class UiScroll(var vertical: Boolean = true, var horizontal: Boolean = false) : UiWidgetModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/focus")
class UiFocus : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/input")
class UiInput : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/input_transparent")
class UiInputTransparent : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/pivot")
class UiPivot : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/anchor")
class UiAnchor(
    var targetPoint: AnchorPoint = AnchorPoint(),
    var selfPoint: AnchorPoint = AnchorPoint(),
    var inheritPosition: Boolean = true,
    var inheritRotation: Boolean = false,
    var inheritScale: Boolean = false,
) : UiWidgetModifier(), ComponentValidation {
    /** An unset reference uses the parent's content box. A broken reference keeps the normal layout. */
    var target: SceneObject? by nodeRef()

    override fun configurationProblem(node: SceneObject): String? {
        val address = refAddress("target") ?: return null
        if (address.owner != null) return "An anchor must target the same UI surface"
        val target = node.resolveAddress(address) ?: return null
        if (UiHierarchy.surfaceOf(node) !== UiHierarchy.surfaceOf(target))
            return "An anchor must target the same UI surface"
        return null
    }
}

@Registerable
@Syncable
@AllowMultiple
@SerialName("hollowengine:ui/filter")
class UiFilter(
    var effect: UiFilterEffect = UiFilterEffect.Grayscale(0f),
    var backdrop: Boolean = false,
    var order: Int = 0,
    var surfaces: Map<String, SceneAddress> = emptyMap(),
) : UiWidgetModifier(), ComponentValidation {
    override fun configurationProblem(node: SceneObject) = SurfaceImages.problem(node, this)
}

/** Only the client initializes the HollowUi declarations. Generated schemas don't reference UiProps. */
object SceneStyleModifiers : ModifierBindings() {
    init {
        registerModifier<UiSize>(
            UiProps.Width, UiProps.Height, UiProps.MinWidth, UiProps.MinHeight,
            UiProps.MaxWidth, UiProps.MaxHeight, UiProps.AspectRatio,
        )
        registerModifier<UiPadding>(UiProps.Padding)
        registerModifier<UiMargin>(UiProps.Margin)
        registerModifier<UiAlign>(UiProps.AlignHorizontal, UiProps.AlignVertical)
        registerModifier<UiLayer>(UiProps.Layer)
        registerModifier<UiBackground>(UiProps.Background)
        registerModifier<UiBorder>(UiProps.BorderWidth, UiProps.BorderPaint, UiProps.BorderRadius, UiProps.BorderDash)
        registerModifier<UiOpacity>(UiProps.Opacity)
        registerModifier<UiClip>(UiProps.Clip)
        registerModifier<UiTextStyle>(
            UiProps.Foreground, UiProps.FontFamily, UiProps.FontSize, UiProps.TextWrap,
            UiProps.TextOverflow, UiProps.TextAlign, UiProps.Whitespace, UiProps.LineSpacing, UiProps.SpaceWidth,
        )
        registerModifier<UiFocus>(UiProps.Focusable, UiProps.FocusScope)
        registerModifier<UiInput>(UiProps.Hoverable, UiProps.Clickable, UiProps.Draggable)
        registerModifier<UiInputTransparent>(UiProps.InputTransparent)
        registerModifier<UiPivot>(UiProps.Pivot)
        registerModifier<UiGap>(UiProps.Gap)
    }
}
