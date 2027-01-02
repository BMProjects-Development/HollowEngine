package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.entity.ComponentEditors
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSize
import ru.hollowhorizon.hollowengine.common.ui.scene.UiBorder
import ru.hollowhorizon.hollowengine.common.ui.scene.UiAlign
import java.util.UUID
import ru.hollowhorizon.hollowengine.client.ui.UiAlign as Alignment
import ru.hollowhorizon.hollowengine.generated.Lang

private fun <C : UiStyleModifier, T> SceneComponentScope<C>.set(prop: UiStyleProp<T>, value: T?) {
    change(SceneStyleModifiers.write(current, prop, value))
}

private fun <T> SceneComponentScope<out UiStyleModifier>.get(prop: UiStyleProp<T>) = SceneStyleModifiers.read(current, prop)

internal fun ComponentEditors.registerLayoutEditors() {
    register(UiSize::class) {
        SizeLimits(state, node, id, current)
        Fields(exclude = setOf("width", "height", "minWidth", "minHeight", "maxWidth", "maxHeight"))
    }
    register(UiGap::class) { GapField(state, node, id, current) }
    register(UiRow::class) { NewGap() }
    register(UiColumn::class) { NewGap() }
    register(UiInlineFlow::class) { NewGap() }
    register(UiAlign::class) {
        for (horizontal in listOf(true, false)) {
            val prop = if (horizontal) UiProps.AlignHorizontal else UiProps.AlignVertical
            val value = get(prop) ?: Alignment.AUTO
            val key = "$id-$horizontal"
            var open by remember(key) { mutableStateOf(false) }
            Row(tags = listOf("insp-input-row")) {
                Text(if (horizontal) "X" else "Y", tags = listOf("insp-label"))
                UiDropdown(key, surfaceText(value.name.lowercase()), open, { open = it },
                    listOf(Alignment.AUTO, Alignment.START, Alignment.CENTER, Alignment.END, Alignment.STRETCH).map { item ->
                        UiDropdownItem(surfaceText(item.name.lowercase()), mark = UiMenuParts.radio(value == item)) { set(prop, item) }
                    })
            }
        }
    }
    register(UiMargin::class) { Insets(UiProps.Margin, outer = true) }
    register(UiPadding::class) { Insets(UiProps.Padding) }
    register(UiBorder::class) {
        Insets(UiProps.BorderWidth)
        if (get(UiProps.BorderRadius) != null) NumberField((get(UiProps.BorderRadius) ?: 0f).toDouble(), "$id-radius", Lang.Hollowengine.Gui.SceneUi.RADIUS.lang, min = 0.0) {
            set(UiProps.BorderRadius, it.toFloat())
        }
        ColorSwatch("$id-border", Lang.Hollowengine.Gui.SceneUi.COLOR.lang, (get(UiProps.BorderPaint) as? UiPaint.Color)?.color) {
            set(UiProps.BorderPaint, it?.let(UiPaint::Color))
        }
        Details("details") { Fields() }
    }
}

@Composable
private fun SceneComponentScope<*>.NewGap() {
    GapField(state, node, remember(node) { UUID.randomUUID() }, null)
}

@Composable
private fun <C : UiStyleModifier> SceneComponentScope<C>.Insets(prop: UiStyleProp<UiInsets>, outer: Boolean = false) {
    val v = get(prop) ?: UiInsets.Zero
    val values = listOf(v.left, v.top, v.right, v.bottom)

    var separate by remember(id) { mutableStateOf(values.distinct().size > 1) }
    val frame = state.ui.current
    val referenceRect = if (outer) {
        frame?.parentOf(node)?.content
    } else frame?.layouts?.get(node.address)?.rect
    ToggleRow(Lang.Hollowengine.Gui.SceneUi.SEPARATE.lang, separate) { split ->
        if (!split) set(prop, UiInsets.all(v.left))
        separate = split
    }
    val labels = if (separate) listOf("left", "top", "right", "bottom") else listOf("all_sides")
    for ((index, key) in labels.withIndex()) {
        val reference = if (index % 2 == 0) referenceRect?.width else referenceRect?.height
        LengthField("$id-$index", surfaceText(key), values[index], null, reference, contentSizing = false) { next ->
            if (!separate) set(prop, next?.let(UiInsets::all))
            else {
                val all = values.toMutableList()
                all[index] = next ?: 0.px
                set(prop, UiInsets(all[0], all[1], all[2], all[3]))
            }
        }
    }
}

internal fun ComponentEditors.registerPaintEditors() {
    register(UiBackground::class) { PaintFields(state, node, id, current) }
    register(UiBoxShadow::class) { ShadowFields(state, node, id, current) }
    register(UiOpacity::class) {
        NumberField((get(UiProps.Opacity) ?: 1f).toDouble(), "opacity-$id", min = 0.0,
            max = 1.0, slider = true, step = 0.01) { set(UiProps.Opacity, it.toFloat()) }
    }
    register(UiLayer::class) {
        NumberField((get(UiProps.Layer) ?: 0).toDouble(), "layer-$id", whole = true) {
            set(UiProps.Layer, it.toInt())
        }
    }
    register(UiCorners::class) {
        NumberField((get(UiProps.BorderRadius) ?: 0f).toDouble(), "radius-$id", Lang.Hollowengine.Gui.SceneUi.RADIUS.lang,
            min = 0.0) {
            set(UiProps.BorderRadius, it.toFloat())
        }
    }
    register(UiTextStyle::class) {
        ColorSwatch("foreground-$id", Lang.Hollowengine.Gui.SceneUi.TEXT_COLOR.lang, get(UiProps.Foreground)) {
            set(UiProps.Foreground, it)
        }
        FontSizeField(state, node, id, current)
        Fields(exclude = setOf("foreground", "fontSize"))
    }
    register(UiTextEffects::class) { TextEffectFields(id, current, ::change) }
    register(UiFilter::class) {
        if (current[UiFilter::effect] !is UiFilterEffect.LinearMask || current[UiFilter::backdrop]) Fields(only = setOf("backdrop"))
        FilterSection(state, node, id, current)
    }
}
