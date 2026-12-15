package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import kotlinx.serialization.json.*
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextEffect
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaderDeclarations
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import java.util.UUID

private val defaultStops = listOf(UiGradientStop(0f, UiColor.White), UiGradientStop(1f, UiColor(0f, 0f, 0f)))

@Composable
internal fun PaintFields(state: SceneEditorState, node: SceneObject, id: UUID, spec: UiBackground) {
    state.prefabDocument.revision
    val paint = SceneStyleModifiers.read(spec, UiProps.Background)
    fun set(value: UiPaint?) = state.ui.edits.change(node, id, spec.edited {
        SceneStyleModifiers.write(this, UiProps.Background, value)
    })
    val kind = when (paint) {
        null -> "inherit"
        UiPaint.None -> "no_paint"
        is UiPaint.Color -> "color"
        is UiPaint.LinearGradient -> "linear"
        is UiPaint.RadialGradient -> "radial"
        is UiPaint.Image -> "texture"
        is UiPaint.Shader -> "graph"
    }
    val stops = when (paint) {
        is UiPaint.LinearGradient -> paint.stops
        is UiPaint.RadialGradient -> paint.gradient.stops
        else -> defaultStops
    }
    var open by remember(id) { mutableStateOf(false) }
    UiDropdown("paint-$id", surfaceText(kind), open, { open = it }, listOf(
        "inherit" to null, "no_paint" to UiPaint.None,
        "color" to UiPaint.Color(stops.firstOrNull()?.color ?: UiColor.White),
        "linear" to UiPaint.LinearGradient(0f, stops),
        "radial" to UiPaint.RadialGradient(UiRadialGradient(stops = stops)),
        "texture" to UiPaint.Image(""), "graph" to UiPaint.Shader(""),
    ).map { (key, value) ->
        UiDropdownItem(surfaceText(key), mark = UiMenuParts.radio(kind == key)) { if (key != kind) set(value) }
    })
    when (paint) {
        null, UiPaint.None -> Unit
        is UiPaint.Color -> ColorSwatch("fill-$id", surfaceText("color"), paint.color) { set(it?.let(UiPaint::Color)) }
        is UiPaint.Image -> VfxAssetRow(surfaceText("texture"), paint.source, uiImageExtensions, id = "fill-$id") {
            set(UiPaint.Image(it))
        }
        is UiPaint.Shader -> {
            VfxAssetRow(surfaceText("graph"), paint.name, id = "fill-$id",
                candidates = { VfxShaderAssets.list(ShaderTarget.POST) },
                exists = { VfxShaderDeclarations.of(it)?.target == ShaderTarget.POST },
            ) { set(UiPaint.Shader(it)) }
            surfaceHint(surfaceText("graph_pending"))
        }
        is UiPaint.LinearGradient -> {
            NumberField(paint.angleDegrees.toDouble(), "angle-$id", surfaceText("rotation"), step = 1.0,
                onGestureStart = state::beginGesture, onGestureEnd = state::endGesture) {
                set(paint.copy(angleDegrees = it.toFloat()))
            }
            ColorStops(state, id, stops) { set(paint.copy(stops = it)) }
        }
        is UiPaint.RadialGradient -> {
            val gradient = paint.gradient
            val rect = state.ui.current?.layouts?.get(node.address)?.rect
            for ((key, value) in listOf("X" to gradient.centerX, "Y" to gradient.centerY, "radius" to gradient.radius)) {
                val reference = when (key) {
                    "X" -> rect?.width
                    "Y" -> rect?.height
                    else -> rect?.let { minOf(it.width, it.height) }
                }
                LengthField(state, "gradient-$id-$key", if (key == "radius") surfaceText(key) else key,
                    value, null, reference, contentSizing = false) { length ->
                    val next = length ?: 50.percent
                    set(UiPaint.RadialGradient(when (key) {
                        "X" -> gradient.copy(centerX = next)
                        "Y" -> gradient.copy(centerY = next)
                        else -> gradient.copy(radius = next)
                    }))
                }
            }
            ColorStops(state, id, stops) { set(UiPaint.RadialGradient(gradient.copy(stops = it))) }
        }
    }
}

@Composable
internal fun TextEffectFields(id: UUID, spec: UiTextEffects, change: (UiTextEffects) -> Unit) {
    val codec = UiTextEffect.serializer()
    val json = ComponentJson.format
    val choices = remember { ComponentJson.subclassDescriptors(codec.descriptor) }
    val effects = SceneStyleModifiers.read(spec, UiProps.TextEffects).orEmpty()
    val owner = ComponentJson.idOf(spec)
    val animated = LocalAnimatedFields.current?.nested("textEffects")
    fun set(next: List<UiTextEffect>) = change(spec.edited {
        SceneStyleModifiers.write(this, UiProps.TextEffects, next)
    })
    for ((i, effect) in effects.withIndex()) {
        val fields = json.encodeToJsonElement(codec, effect).jsonObject
        val type = ComponentJson.discriminatorOf(fields)
        val kind = choices.firstOrNull { it.serialName == type } ?: continue
        key(i, type) {
            var expanded by remember { mutableStateOf(true) }
            CollapsibleSection(ComponentLabels.typeName(kind), expanded, "text-effect-$id-$i",
                trailing = {
                    InspectorIconButton(InspectorIcons.REMOVE, InspectorLang.remove, "remove-effect-$id-$i") {
                        set(effects.toMutableList().apply { removeAt(i) })
                    }
                }, onToggle = { expanded = !expanded }) {
                CompositionLocalProvider(LocalAnimatedFields provides animated?.nested(i.toString())) {
                    AutoFields(owner, kind, fields, "/$id/textEffects/$i") { next ->
                        val updated = json.decodeFromJsonElement(codec, ComponentJson.withDiscriminator(next, kind.serialName))
                        set(effects.toMutableList().apply { set(i, updated) })
                    }
                }
            }
        }
    }
    var open by remember(id) { mutableStateOf(false) }
    UiDropdown("add-effect-$id", InspectorLang.add, open, { open = it },
        choices.filterNot(ComponentLabels::isHidden).sortedBy { ComponentLabels.typeName(it) }.map { kind ->
            UiDropdownItem(ComponentLabels.typeName(kind)) {
                set(effects + json.decodeFromJsonElement(codec, ComponentJson.defaultOfSubclass(kind)))
            }
        }, icon = InspectorIcons.ADD)
}

@Composable
private fun ColorStops(state: SceneEditorState, id: UUID, stops: List<UiGradientStop>, change: (List<UiGradientStop>) -> Unit) {
    for ((i, stop) in stops.withIndex()) {
        fun update(next: UiGradientStop) = change(stops.toMutableList().apply { set(i, next) })
        Row(tags = listOf("insp-input-row")) {
            NumberField(stop.offset * 100.0, "offset-$id-$i", "%", min = (stops.getOrNull(i - 1)?.offset ?: 0f) * 100.0,
                max = (stops.getOrNull(i + 1)?.offset ?: 1f) * 100.0, step = 1.0,
                modifier = Modifier.size(0.px).grow(1f), onGestureStart = state::beginGesture,
                onGestureEnd = state::endGesture) { update(stop.copy(offset = it.toFloat() / 100f)) }
            if (stops.size > 2) InspectorIconButton(InspectorIcons.REMOVE, surfaceText("remove_stop"), "remove-$id-$i") {
                change(stops.toMutableList().apply { removeAt(i) })
            }
        }
        ColorSwatch("stop-$id-$i", surfaceText("color"), stop.color, clearable = false) { color ->
            color?.let { update(stop.copy(color = it)) }
        }
    }
    InspectorIconButton(InspectorIcons.ADD, surfaceText("add_stop"), "add-$id") {
        val pair = stops.zipWithNext().maxByOrNull { (a, b) -> b.offset - a.offset }
        if (pair == null) change(defaultStops)
        else {
            val (a, b) = pair
            change((stops + UiGradientStop((a.offset + b.offset) / 2f, a.color.interpolate(b.color, 0.5f))).sortedBy { it.offset })
        }
    }
}

internal val defaultShadow = UiShadow(UiVec3(0f, 2f), blur = 4f, color = UiColor(0f, 0f, 0f, 0.4f))

@Composable
internal fun ShadowFields(state: SceneEditorState, node: SceneObject, id: UUID, spec: UiBoxShadow) {
    state.prefabDocument.revision
    val shadows = SceneStyleModifiers.read(spec, UiProps.Shadows).orEmpty()
    fun set(value: List<UiShadow>) = state.ui.edits.change(node, id, spec.edited {
        SceneStyleModifiers.write(this, UiProps.Shadows, value)
    })
    for ((i, shadow) in shadows.withIndex()) {
        fun change(next: UiShadow) = set(shadows.toMutableList().apply { set(i, next) })
        Row(tags = listOf("insp-input-row")) {
            for ((axis, value) in listOf("X" to shadow.offset.x, "Y" to shadow.offset.y)) {
                NumberField(value.toDouble(), "$id-$i-$axis", axis, step = 1.0, modifier = Modifier.size(0.px).grow(1f),
                    onGestureStart = state::beginGesture, onGestureEnd = state::endGesture) {
                    val offset = if (axis == "X") shadow.offset.copy(x = it.toFloat()) else shadow.offset.copy(y = it.toFloat())
                    change(shadow.copy(offset = offset))
                }
            }
            InspectorIconButton(InspectorIcons.REMOVE, InspectorLang.remove, "remove-$id-$i") {
                set(shadows.toMutableList().apply { removeAt(i) })
            }
        }
        NumberField(shadow.blur.toDouble(), "blur-$id-$i", surfaceText("blur"), step = 0.5, min = 0.0,
            onGestureStart = state::beginGesture, onGestureEnd = state::endGesture) { change(shadow.copy(blur = it.toFloat())) }
        NumberField(shadow.spread.toDouble(), "spread-$id-$i", surfaceText("spread"), step = 0.5,
            onGestureStart = state::beginGesture, onGestureEnd = state::endGesture) { change(shadow.copy(spread = it.toFloat())) }
        ColorSwatch("shadow-$id-$i", surfaceText("color"), shadow.color, clearable = false) { it?.let { change(shadow.copy(color = it)) } }
        ToggleRow(surfaceText("inset"), shadow.inset) { change(shadow.copy(inset = it)) }
    }
    InspectorIconButton(InspectorIcons.ADD, InspectorLang.add, "add-$id") { set(shadows + defaultShadow) }
}

@Composable
internal fun SliceFields(state: SceneEditorState, node: SceneObject, id: UUID, spec: UiImage) {
    val item = state.ui.current?.layouts?.get(node.address)
    val insets = spec.slice ?: item?.node?.resolvedSnapshot?.imageSlice ?: UiProps.ImageSlice.defaultFor(null)
    for ((key, length) in listOf("left" to insets.left, "right" to insets.right, "top" to insets.top, "bottom" to insets.bottom)) {
        val horizontal = key == "left" || key == "right"
        if (horizontal && spec.fit == UiImageFit.THREE_SLICE_VERTICAL || !horizontal && spec.fit == UiImageFit.THREE_SLICE_HORIZONTAL) continue
        LengthField(state, "slice-$id-$key", surfaceText(key), length, null,
            if (horizontal) item?.rect?.width else item?.rect?.height, contentSizing = false) { value ->
            state.ui.edits.change(node, id, spec.edited {
                slice = if (value == null) null else when (key) {
                    "left" -> insets.copy(left = value)
                    "right" -> insets.copy(right = value)
                    "top" -> insets.copy(top = value)
                    else -> insets.copy(bottom = value)
                }
            })
        }
    }
}
