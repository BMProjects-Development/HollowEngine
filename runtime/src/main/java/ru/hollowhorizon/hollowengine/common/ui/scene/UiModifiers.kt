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
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** Component identity and attachment rules live here. The schema plugin derives the fields below. */
abstract class UiStyleModifier : UiWidgetModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/gap")
@RequiresComponent(UiContainer::class)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.LAYOUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.SWAP_AXES_ID)
class UiGap : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/size")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.LAYOUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.GIZMO_SCALE_ID)
class UiSize : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/padding")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.LAYOUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.COMPRESS_ID)
class UiPadding : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/margin")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.LAYOUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.MAXIMIZE_ID)
class UiMargin : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/align")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.LAYOUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Actions.ALIGN_ID)
class UiAlign : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/layer")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.LAYOUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.LAYERS_ID)
class UiLayer : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/style")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.APPEARANCE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.OPTIONS_SVG_ID)
class UiStyle(var tags: List<String> = emptyList()) : UiWidgetModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/background")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.APPEARANCE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Graph.COLOR_ID)
class UiBackground : UiStyleModifier(), ClipTimed, ComponentValidation {
    override fun configurationProblem(owner: ComponentOwner) = SurfaceImages.problem(owner as SceneObject, this)
}

@Registerable
@Syncable
@SerialName("hollowengine:ui/border")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.APPEARANCE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Timeline.FRAME_ID)
class UiBorder : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/corners")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.APPEARANCE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.CORNERS_ID)
class UiCorners : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/shadow")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.APPEARANCE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.SHADOW_ID)
class UiBoxShadow : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/text_effects")
@RequiresComponent(UiText::class, UiButton::class, match = ComponentMatch.ANY)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.APPEARANCE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.View.TEXT_ID)
class UiTextEffects : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/opacity")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.APPEARANCE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Graph.BLEND_ID)
class UiOpacity : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/clip")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.APPEARANCE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Graph.MASK_ID)
class UiClip : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/text_style")
@RequiresComponent(UiText::class, UiButton::class, match = ComponentMatch.ANY)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.APPEARANCE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.View.TEXT_ID)
class UiTextStyle : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/scroll")
@RequiresComponent(UiContainer::class)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.INPUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.AUTO_SCROLL_ID)
class UiScroll(var vertical: Boolean = true, var horizontal: Boolean = false) : UiWidgetModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/focus")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.INPUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.KEYBOARD_ID)
class UiFocus : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/input")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.INPUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.MOUSE_SVG_ID)
class UiInput : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/input_transparent")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.INPUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.INVISIBLE_ID)
class UiInputTransparent : UiWidgetModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/pivot")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.LAYOUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.GIZMO_ROTATE_ID)
class UiPivot : UiStyleModifier()

@Registerable
@Syncable
@SerialName("hollowengine:ui/anchor")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.LAYOUT)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Timeline.PIN_ID)
class UiAnchor(
    var targetPoint: AnchorPoint = AnchorPoint(),
    var selfPoint: AnchorPoint = AnchorPoint(),
    var inheritPosition: Boolean = true,
    var inheritRotation: Boolean = false,
    var inheritScale: Boolean = false,
) : UiWidgetModifier(), ComponentValidation {
    /** An unset reference uses the parent's content box. A broken reference keeps the normal layout. */
    var target: SceneObject? by nodeRef()

    override fun configurationProblem(owner: ComponentOwner) =
        UiHierarchy.anchorProblem(owner as SceneObject, refAddress("target"))
}

@Registerable
@Syncable
@AllowMultiple
@SerialName("hollowengine:ui/filter")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.APPEARANCE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Timeline.FILTER_ID)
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
