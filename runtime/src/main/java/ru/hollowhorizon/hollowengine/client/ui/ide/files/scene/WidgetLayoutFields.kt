package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSize
import ru.hollowhorizon.hollowengine.common.ui.scene.UiAlign
import ru.hollowhorizon.hollowengine.common.ui.scene.UiBorder
import java.util.UUID
import ru.hollowhorizon.hollowengine.client.ui.UiAlign as Alignment
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.math.*

@Composable
internal fun WidgetLayout(state: SceneEditorState, node: SceneObject) {
    state.prefabDocument.revision
    val key = node.address.toString()
    val size = node.componentOfType<UiSize>(true)
    val sizeId = remember(node, size?.componentId) { size?.componentId ?: UUID.randomUUID() }
    val shown = size?.let { state.animations.inspectorSpec(node, sizeId, it) as UiSize }
    val frame = state.ui.current
    val item = frame?.layouts?.get(node.address)
    val parent = frame?.parentOf(node)
    val available = parent?.content?.let { item?.availableIn(it) ?: it }
    var transform by remember(key) { mutableStateOf(false) }
    Column(tags = listOf("insp-section")) {
        PoseFields(state, node, NodeTrackProperty.POSITION)
        for (horizontal in listOf(true, false)) {
            val prop = if (horizontal) UiProps.Width else UiProps.Height
            val length = shown?.let { SceneStyleModifiers.read(it, prop) }
            val measured = if (horizontal) item?.rect?.width else item?.rect?.height
            val reference = if (horizontal) available?.width else available?.height
            LengthField(state, "$key-${prop.name}", surfaceText(if (horizontal) "width" else "height"),
                length, measured, reference) { value ->
                val next = (shown?.cloneConfig() ?: UiSize()).apply { SceneStyleModifiers.write(this, prop, value) }
                state.ui.edits.write(node, sizeId, next)
            }
        }
        CollapsibleSection(surfaceText("transform"), transform, "pose-$key", onToggle = { transform = !transform }) {
            PoseFields(state, node, NodeTrackProperty.ROTATION)
            PoseFields(state, node, NodeTrackProperty.SCALE)
        }
    }
}

@Composable
private fun PoseFields(state: SceneEditorState, node: SceneObject, property: NodeTrackProperty) {
    state.prefabDocument.revision
    val session = state.animations.session?.takeUnless { state.animations.document?.readOnly == true }
    val address = session?.addressFor(PrefabOpEditor.relativePath(state.root, node), node.name)
    val animated = address != null && session.isBoneAnimated(address, property)
    val driven = address != null && (session.isRecording || animated || session.hasHeldBone(address))
    val pose = node.localTransform
    val angle = property == NodeTrackProperty.ROTATION
    val scale = property == NodeTrackProperty.SCALE
    val v = if (driven) session.boneValue(address, property) else when {
        angle -> pose.rotation.eulerDegreesXyz()
        scale -> Vec3f(pose.scale)
        else -> Vec3f(pose.translation)
    }
    val key = "${node.address}-$property"
    val fields: @Composable () -> Unit = {
        Row(tags = listOf("insp-input-row")) {
            for (axis in if (angle) listOf("Z") else listOf("X", "Y")) {
                val label = when {
                    angle -> surfaceText("rotation")
                    scale -> surfaceText("scale") + " $axis"
                    else -> axis
                }
                val value = when (axis) { "X" -> v.x; "Y" -> v.y; else -> v.z }
                NumberField(value.toDouble(), "$key-$axis", label, step = if (scale) 0.01 else 1.0,
                    modifier = Modifier.size(0.px).grow(1f), onGestureStart = state::beginGesture, onGestureEnd = state::endGesture) {
                    val next = when (axis) {
                        "X" -> Vec3f(it.toFloat(), v.y, v.z)
                        "Y" -> Vec3f(v.x, it.toFloat(), v.z)
                        else -> Vec3f(v.x, v.y, it.toFloat())
                    }
                    if (driven) session.editBone(address, property, next)
                    else {
                        val change = TrsTransformF().setCompositionOf(
                            if (property == NodeTrackProperty.POSITION) next else pose.translation,
                            if (angle) eulerRotationXyz(next) else pose.rotation,
                            if (scale) next else pose.scale,
                        ).copyValidatedPoseTo(TrsTransformF()) ?: return@NumberField
                        state.prefabDocument.edit(SceneEdit.Pose(node.address, node.editPoseData(),
                            SceneTransformSerializer.writePose(change)), key)
                    }
                }
            }
        }
    }
    if (session != null && address != null) KeyedField(key, animated, { session.toggleBone(address, property) }, fields)
    else fields()
}

@Composable
internal fun LengthField(
    state: SceneEditorState, id: String, label: String, value: UiLength?, measured: Float?, reference: Float?,
    contentSizing: Boolean = true, showMeasured: Boolean = true, onChange: (UiLength?) -> Unit,
) {
    var open by remember(id) { mutableStateOf(false) }
    val pixels = measured ?: value?.resolve(reference ?: 0f)
    val percent = value as? UiLength.Percent
    val px = value as? UiLength.Px
    val mode = when (value) {
        is UiLength.Percent -> "%"
        is UiLength.Px -> "px"
        UiLength.Fit -> surfaceText("content")
        UiLength.Fill -> surfaceText("fill")
        UiLength.Auto -> surfaceText("auto")
        null -> surfaceText("inherit")
        else -> surfaceText("expression")
    }
    Row(tags = listOf("insp-input-row")) {
        Text(label, tags = listOf("insp-label"), modifier = Modifier.size(49.px))
        val number = percent?.value?.times(100f) ?: px?.value ?: pixels?.takeIf { showMeasured }
        if (number != null) {
            NumberField(number.toDouble(), "$id-value", step = 1.0, min = 0.0, modifier = Modifier.size(0.px).grow(1f),
                onGestureStart = state::beginGesture, onGestureEnd = state::endGesture) {
                onChange(if (percent != null) it.percent else it.px)
            }
        } else Box(modifier = Modifier.size(0.px).grow(1f))
        UiDropdown("$id-unit", mode, open, { open = it }, buildList {
            add(UiDropdownItem("px") { onChange((pixels ?: 0f).px) })
            add(UiDropdownItem("%") {
                onChange(if (reference != null && reference > 0 && pixels != null) UiLength.Percent(pixels / reference) else 100.percent)
            })
            if (contentSizing) {
                add(UiDropdownItem(surfaceText("content")) { onChange(UiLength.Fit) })
                add(UiDropdownItem(surfaceText("fill")) { onChange(UiLength.Fill) })
                add(UiDropdownItem(surfaceText("auto")) { onChange(UiLength.Auto) })
            }
            add(UiDropdownItem(surfaceText("inherit")) { onChange(null) })
        })
    }
}

@Composable
internal fun SurfaceOptions(state: SceneEditorState, node: SceneObject, id: UUID, surface: UiSurface) {
    state.prefabDocument.revision
    val fixed = surface.resolution
    val viewport = LocalUiViewport.current
    fun set(next: UiSurface) = state.ui.edits.change(node, id, next)
    ToggleRow(surfaceText("fixed"), fixed != null) { enabled ->
        set(surface.edited {
            resolution = if (enabled) SurfaceResolution(viewport.width.roundToInt().coerceAtLeast(1),
                viewport.height.roundToInt().coerceAtLeast(1)) else null
        })
    }
    if (fixed != null) ResolutionFields("source-$id", fixed) { set(surface.edited { resolution = it }) }
    ColorSwatch("background-$id", surfaceText("background"), surface.background) { set(surface.edited { background = it }) }
}

@Composable
internal fun ResolutionFields(id: String, size: SurfaceResolution, change: (SurfaceResolution) -> Unit) {
    Row(modifier = Modifier.size(100.percent).gap(4.px).alignItems(vertical = Alignment.CENTER)) {
        for (width in listOf(true, false)) {
            NumberField((if (width) size.width else size.height).toDouble(), "$id-$width",
                whole = true, min = 1.0, step = 1.0, modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
                change(if (width) size.copy(width = it.toInt()) else size.copy(height = it.toInt()))
            }
            if (width) Text("×")
        }
        IconButton("hollowengine:textures/gui/icons/swap_axes.svg", surfaceText("swap"), "$id-swap", iconSize = 12f) {
            change(SurfaceResolution(size.height, size.width))
        }
    }
}

@Composable
internal fun ColorSwatch(id: String, label: String, color: UiColor?, clearable: Boolean = true, change: (UiColor?) -> Unit) {
    var expanded by remember(id) { mutableStateOf(false) }
    Row(tags = listOf("insp-input-row")) {
        Text(label, tags = listOf("insp-label"), modifier = Modifier.grow(1f))
        Box(id = "$id-chip", modifier = Modifier.size(54.px, 17.px).checkerboard(4f)
            .input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND).onClick {
                expanded = !expanded
                it.consume()
            }.tooltipOnHover(label)) {
            if (color != null) Box(modifier = Modifier.size(100.percent, 100.percent).background(color).inputTransparent())
        }
        if (clearable && color != null) InspectorIconButton(PartIcons.REMOVE, surfaceText("inherit"), "$id-clear") { change(null) }
    }
    if (expanded) ColorPicker(color ?: UiColor.White, { change(it) }, id = id, modifier = Modifier.size(100.percent))
}

@Composable
internal fun ModifierFields(state: SceneEditorState, node: SceneObject, id: UUID, spec: UiStyleModifier): Boolean {
    state.prefabDocument.revision
    fun <T> set(prop: UiStyleProp<T>, value: T?) = state.ui.edits.change(node, id, spec.edited {
        SceneStyleModifiers.write(this, prop, value)
    })
    fun <T> get(prop: UiStyleProp<T>) = SceneStyleModifiers.read(spec, prop)
    when (spec) {
        is UiOpacity -> NumberField((get(UiProps.Opacity) ?: 1f).toDouble(), "opacity-$id", min = 0.0,
            max = 1.0, slider = true, step = 0.01) { set(UiProps.Opacity, it.toFloat()) }
        is UiLayer -> NumberField((get(UiProps.Layer) ?: 0).toDouble(), "layer-$id", whole = true) {
            set(UiProps.Layer, it.toInt())
        }
        is UiAlign -> {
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
        is UiMargin, is UiPadding, is UiBorder -> {
            val prop = when (spec) {
                is UiMargin -> UiProps.Margin
                is UiPadding -> UiProps.Padding
                else -> UiProps.BorderWidth
            }
            val v = get(prop) ?: UiInsets.Zero
            val values = listOf(v.left, v.top, v.right, v.bottom)

            var separate by remember(id) { mutableStateOf(values.distinct().size > 1) }
            val frame = state.ui.current
            val referenceRect = if (spec is UiMargin) {
                frame?.parentOf(node)?.content
            } else frame?.layouts?.get(node.address)?.rect
            ToggleRow(surfaceText("separate"), separate) { split ->
                if (!split) set(prop, UiInsets.all(v.left))
                separate = split
            }
            val labels = if (separate) listOf("left", "top", "right", "bottom") else listOf("all_sides")
            for ((index, key) in labels.withIndex()) {
                val reference = if (index % 2 == 0) referenceRect?.width else referenceRect?.height
                LengthField(state, "$id-$index", surfaceText(key), values[index], null, reference, contentSizing = false) { next ->
                    if (!separate) set(prop, next?.let(UiInsets::all))
                    else {
                        val all = values.toMutableList()
                        all[index] = next ?: 0.px
                        set(prop, UiInsets(all[0], all[1], all[2], all[3]))
                    }
                }
            }
            if (spec is UiBorder) {
                if (get(UiProps.BorderRadius) != null) NumberField((get(UiProps.BorderRadius) ?: 0f).toDouble(), "$id-radius", surfaceText("radius"), min = 0.0) {
                    set(UiProps.BorderRadius, it.toFloat())
                }
                ColorSwatch("$id-border", surfaceText("color"), (get(UiProps.BorderPaint) as? UiPaint.Color)?.color) {
                    set(UiProps.BorderPaint, it?.let(UiPaint::Color))
                }
            }
        }
        else -> return false
    }
    return true
}

@Composable
internal fun GapField(state: SceneEditorState, node: SceneObject, id: UUID, gap: UiGap?) {
    val value = gap?.let { SceneStyleModifiers.read(it, UiProps.Gap) }
    val item = state.ui.current?.layouts?.get(node.address)
    val reference = if (node.componentOfType<UiColumn>(true) != null) item?.content?.height else item?.content?.width
    val measured = item?.node?.resolvedSnapshot?.get(UiProps.Gap)?.resolve(reference ?: 0f)
    LengthField(state, "$id-gap", surfaceText("gap"), value, measured ?: 0f, reference, contentSizing = false) {
        val next = gap?.cloneConfig() ?: UiGap()
        SceneStyleModifiers.write(next, UiProps.Gap, it)
        state.ui.edits.write(node, id, next)
    }
}

@Composable
internal fun SizeLimits(state: SceneEditorState, node: SceneObject, id: UUID, size: UiSize) {
    val frame = state.ui.current
    val parent = frame?.parentOf(node)
    val rect = frame?.layouts?.get(node.address)?.rect
    for ((label, prop) in listOf("min_w" to UiProps.MinWidth, "min_h" to UiProps.MinHeight,
        "max_w" to UiProps.MaxWidth, "max_h" to UiProps.MaxHeight)) {
        val length = SceneStyleModifiers.read(size, prop)
        val horizontal = prop == UiProps.MinWidth || prop == UiProps.MaxWidth
        val reference = if (horizontal) parent?.content?.width else parent?.content?.height
        val measured = if (length != null) length.resolve(reference ?: 0f) else if (horizontal) rect?.width else rect?.height
        LengthField(state, "$id-$label", surfaceText(label), length, measured, reference, contentSizing = false, showMeasured = false) {
            state.ui.edits.change(node, id, size.edited { SceneStyleModifiers.write(this, prop, it) })
        }
    }
}

@Composable
internal fun FontSizeField(state: SceneEditorState, node: SceneObject, id: UUID, text: UiTextStyle) {
    val current = SceneStyleModifiers.read(text, UiProps.FontSize)
    val pixels = state.ui.current?.layouts?.get(node.address)?.node?.resolvedSnapshot?.get(UiProps.FontSize)?.px
    val unit = when (current) {
        is UiFontSize.Absolute -> current.px.px
        is UiFontSize.Relative -> UiLength.Percent(current.scale)
        null -> null
    }
    val parent = state.ui.current?.parentOf(node)?.node?.resolvedSnapshot?.get(UiProps.FontSize)?.px
    LengthField(state, "$id-font", surfaceText("font_size"), unit, pixels ?: UiFontSize.Default.px, parent,
        contentSizing = false) {
        val value = when (it) {
            is UiLength.Percent -> UiFontSize.scaled(it.value)
            is UiLength.Px -> UiFontSize.of(it.value)
            else -> null
        }
        state.ui.edits.change(node, id, text.edited { SceneStyleModifiers.write(this, UiProps.FontSize, value) })
    }
}
