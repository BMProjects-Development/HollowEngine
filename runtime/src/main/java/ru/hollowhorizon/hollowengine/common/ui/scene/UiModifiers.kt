package ru.hollowhorizon.hollowengine.common.ui.scene

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.scene.ModifierBindings
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterMask
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.common.animation.ClipTimed
import ru.hollowhorizon.hollowengine.common.scene.*

/** Component identity and attachment rules live here. The schema plugin derives the fields below. */
abstract class UiStyleModifier : UiWidgetModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/gap")
@RequiresComponent(UiContainer::class)
@EditorCategory("hollowengine.gui.component_categories.layout")
@EditorIcon("hollowengine:textures/gui/icons/swap_axes.svg")
class UiGap : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/size")
@EditorCategory("hollowengine.gui.component_categories.layout")
@EditorIcon("hollowengine:textures/gui/icons/gizmo_scale.svg")
class UiSize : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/padding")
@EditorCategory("hollowengine.gui.component_categories.layout")
@EditorIcon("hollowengine:textures/gui/icons/compress.svg")
class UiPadding : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/margin")
@EditorCategory("hollowengine.gui.component_categories.layout")
@EditorIcon("hollowengine:textures/gui/icons/maximize.svg")
class UiMargin : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/align")
@EditorCategory("hollowengine.gui.component_categories.layout")
@EditorIcon("hollowengine:textures/gui/icons/actions/align.svg")
class UiAlign : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/layer")
@EditorCategory("hollowengine.gui.component_categories.layout")
@EditorIcon("hollowengine:textures/gui/icons/layers.svg")
class UiLayer : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/style")
@EditorCategory("hollowengine.gui.component_categories.appearance")
@EditorIcon("hollowengine:textures/gui/icons/options.svg")
class UiStyle(var tags: List<String> = emptyList()) : UiWidgetModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/background")
@EditorCategory("hollowengine.gui.component_categories.appearance")
@EditorIcon("hollowengine:textures/gui/icons/graph/color.svg")
class UiBackground : UiStyleModifier(), ClipTimed, ComponentValidation {
    override fun configurationProblem(owner: ComponentOwner) = SurfaceImages.problem(owner as SceneObject, this)
}

@Registerable
@Syncable
@SerialName("hollowengine:ui/border")
@EditorCategory("hollowengine.gui.component_categories.appearance")
@EditorIcon("hollowengine:textures/gui/icons/timeline/frame.svg")
class UiBorder : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/corners")
@EditorCategory("hollowengine.gui.component_categories.appearance")
@EditorIcon("hollowengine:textures/gui/icons/corners.svg")
class UiCorners : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/shadow")
@EditorCategory("hollowengine.gui.component_categories.appearance")
@EditorIcon("hollowengine:textures/gui/icons/shadow.svg")
class UiBoxShadow : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/text_effects")
@RequiresComponent(UiText::class, UiButton::class, match = ComponentMatch.ANY)
@EditorCategory("hollowengine.gui.component_categories.appearance")
@EditorIcon("hollowengine:textures/gui/icons/view/text.svg")
class UiTextEffects : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/opacity")
@EditorCategory("hollowengine.gui.component_categories.appearance")
@EditorIcon("hollowengine:textures/gui/icons/graph/blend.svg")
class UiOpacity : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/clip")
@EditorCategory("hollowengine.gui.component_categories.appearance")
@EditorIcon("hollowengine:textures/gui/icons/graph/mask.svg")
class UiClip : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/text_style")
@RequiresComponent(UiText::class, UiButton::class, match = ComponentMatch.ANY)
@EditorCategory("hollowengine.gui.component_categories.appearance")
@EditorIcon("hollowengine:textures/gui/icons/view/text.svg")
class UiTextStyle : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/scroll")
@RequiresComponent(UiContainer::class)
@EditorCategory("hollowengine.gui.component_categories.input")
@EditorIcon("hollowengine:textures/gui/icons/auto_scroll.svg")
class UiScroll(var vertical: Boolean = true, var horizontal: Boolean = false) : UiWidgetModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/focus")
@EditorCategory("hollowengine.gui.component_categories.input")
@EditorIcon("hollowengine:textures/gui/icons/keyboard.svg")
class UiFocus : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/input")
@EditorCategory("hollowengine.gui.component_categories.input")
@EditorIcon("hollowengine:textures/gui/icons/mouse.svg")
class UiInput : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/input_transparent")
@EditorCategory("hollowengine.gui.component_categories.input")
@EditorIcon("hollowengine:textures/gui/icons/invisible.svg")
class UiInputTransparent : UiWidgetModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/pivot")
@EditorCategory("hollowengine.gui.component_categories.layout")
@EditorIcon("hollowengine:textures/gui/icons/gizmo_rotate.svg")
class UiPivot : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/anchor")
@EditorCategory("hollowengine.gui.component_categories.layout")
@EditorIcon("hollowengine:textures/gui/icons/timeline/pin.svg")
class UiAnchor(
    var targetPoint: AnchorPoint = AnchorPoint(),
    var selfPoint: AnchorPoint = AnchorPoint(),
    var inheritPosition: Boolean = true,
    var inheritRotation: Boolean = false,
    var inheritScale: Boolean = false,
) : UiWidgetModifier(), ComponentValidation {
    /** An unset reference uses the parent's content box. A broken reference keeps the normal layout. */
    var target: SceneObject? by nodeRef()

    override fun configurationProblem(owner: ComponentOwner): String? {
        val node = owner as SceneObject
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
@EditorCategory("hollowengine.gui.component_categories.appearance")
@EditorIcon("hollowengine:textures/gui/icons/timeline/filter.svg")
class UiFilter(
    var effect: UiFilterEffect = UiFilterEffect.Grayscale(0f),
    var backdrop: Boolean = false,
    @EditorNotAnimated
    var order: Int = 0,
    var surfaces: Map<String, SceneAddress> = emptyMap(),
    var mask: UiFilterMask? = null,
) : UiWidgetModifier(), ClipTimed, ComponentValidation {
    override fun configurationProblem(owner: ComponentOwner) = SurfaceImages.problem(owner as SceneObject, this)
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
        registerModifier<UiBoxShadow>(UiProps.Shadows)
        registerModifier<UiCorners>(UiProps.BorderRadius)
        registerModifier<UiTextEffects>(UiProps.TextEffects)
        registerModifier<UiOpacity>(UiProps.Opacity)
        registerModifier<UiClip>(UiProps.Clip)
        registerModifier<UiTextStyle>(
            UiProps.Foreground, UiProps.FontFamily, UiProps.FontSize, UiProps.TextWrap,
            UiProps.TextOverflow, UiProps.TextAlign, UiProps.Whitespace, UiProps.LineSpacing, UiProps.SpaceWidth,
        )
        registerModifier<UiFocus>(UiProps.Focusable, UiProps.FocusScope)
        registerModifier<UiInput>(UiProps.Hoverable, UiProps.Clickable, UiProps.Draggable)
        registerModifier<UiPivot>(UiProps.Pivot)
        registerModifier<UiGap>(UiProps.Gap)
    }
}
