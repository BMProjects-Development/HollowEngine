@file:OptIn(ExperimentalSerializationApi::class)

package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*
import net.minecraft.resources.ResourceLocation
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.InspectorTextureSource
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidget
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.VectorDescriptors
import java.util.UUID
import kotlin.math.abs
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

@Composable
internal fun AutoFields(
    owner: ResourceLocation?,
    descriptor: SerialDescriptor,
    value: JsonObject,
    path: String,
    query: String = "",
    excluded: Set<String> = emptySet(),
    componentId: UUID? = null,
    onChange: (JsonObject) -> Unit,
) = FieldRows(owner, descriptor, value, componentId, query, excluded) { index, name, label, hints ->
    val element = descriptor.getElementDescriptor(index)
    ValueEditor(label, ComponentLabels.fieldDescription(descriptor, index), owner, element, hints,
        value[name] ?: ComponentJson.defaultJson(element), "$path/$name") {
        onChange(value.withField(name, it))
    }
}

@Composable
internal fun FieldRows(
    owner: ResourceLocation?, descriptor: SerialDescriptor, value: Any, componentId: UUID?, query: String, excluded: Set<String>,
    indices: Iterable<Int> = 0 until descriptor.elementsCount,
    groups: Map<String, InspectorComponentWidget> = emptyMap(),
    content: @Composable (Int, String, String, FieldHints) -> Unit,
) {
    val animated = LocalAnimatedFields.current
    for (index in indices) {
        if (ComponentLabels.isHidden(descriptor, index)) continue
        val name = descriptor.getElementName(index)
        if (name in excluded || groups.values.any { name in it.siblings }) continue
        val label = ComponentLabels.fieldName(owner, descriptor, index)
        val matches = matchesQuery(query, label, name) || groups[name]?.siblings.orEmpty().any { sibling ->
            matchesQuery(query, sibling, ComponentLabels.fieldName(owner, descriptor, descriptor.getElementIndex(sibling)))
        }
        if (!matches && !matchesInspectorChild(owner, descriptor, index, value, query)) continue
        key(name) {
            CompositionLocalProvider(LocalAnimatedFields provides animated?.nested(name)) {
                AnimatedField(animated, name) {
                    content(index, name, label, fieldHints(owner, descriptor, index, componentId, if (matches) "" else query))
                }
            }
        }
    }
}

internal fun fieldHints(
    owner: ResourceLocation?, descriptor: SerialDescriptor, index: Int, componentId: UUID? = null, query: String = "",
) = FieldHints(
    componentId = componentId,
    query = query,
    range = ComponentLabels.range(descriptor, index),
    multiline = ComponentLabels.isMultiline(descriptor, index),
    asset = ComponentLabels.asset(descriptor, index),
    bone = ComponentLabels.isBone(descriptor, index),
    widget = ComponentLabels.widget(descriptor, index),
    initialValue = ComponentLabels.initialValue(descriptor, index),
    componentField = descriptor.getElementName(index),
    enumKey = ComponentLabels.fieldKey(owner, descriptor, index),
)

/**
 * The fields of what an inspector shows that a timeline can animate. A field it animates shows the timeline's
 * value and its key button is lit; while keys are recorded an edit of it keys it there, otherwise the edit holds
 * until the playhead moves.
 */
interface AnimatedFields {
    /** Null when [name] cannot be animated; otherwise whether it is. */
    fun isAnimated(name: String): Boolean?

    /** Starts animating [name], keyed where the timeline is, or stops and lets the authored value back. */
    fun toggle(name: String)

    /** The same, for what lies inside the field [name], named by their paths under it. */
    fun nested(name: String): AnimatedFields = PrefixedAnimatedFields(this, "$name.")
}

private class PrefixedAnimatedFields(private val parent: AnimatedFields, private val prefix: String) : AnimatedFields {
    override fun isAnimated(name: String): Boolean? = parent.isAnimated(prefix + name)
    override fun toggle(name: String) = parent.toggle(prefix + name)
    override fun nested(name: String): AnimatedFields = PrefixedAnimatedFields(parent, "$prefix$name.")
}

/** What the fields [AutoFields] shows at its top level can be animated by, if anything. */
val LocalAnimatedFields = compositionLocalOf<AnimatedFields?> { null }

@Composable
internal fun AnimatedField(
    animated: AnimatedFields?, name: String, driverDefaults: String? = null, prepareDriver: (() -> Unit)? = null,
    editor: @Composable () -> Unit,
) {
    val state = animated?.isAnimated(name)
    val content: @Composable () -> Unit = {
        if (state == null) editor() else KeyedField(name, state, onToggle = { animated.toggle(name) }, editor = editor)
    }
    val drivers = LocalDriverMenu.current ?: return content()
    val prefix = LocalDriverPath.current
    val path = if (prefix.isEmpty()) name else "$prefix.$name"
    val menu = Modifier.driverMenu(name, defaults = driverDefaults, prepare = prepareDriver)
    CompositionLocalProvider(LocalDriverPath provides path) {
        if (menu === Modifier) content()
        else Column(id = "driver-field-${drivers.componentId}-$path", modifier = Modifier.size(100.percent).then(menu)) { content() }
    }
}

/** A field with a key button beside it, lit while a timeline animates the field. */
@Composable
fun KeyedField(id: String, animated: Boolean, onToggle: () -> Unit, editor: @Composable () -> Unit) {
    Row(tags = listOf("insp-animated-field")) {
        Box(
            tags = listOf("insp-animated-value"),
            modifier = Modifier.grow(1f),
        ) {
            Column(modifier = Modifier.size(100.percent)) { editor() }
        }
        Image(
            KeyIcon,
            id = "animate-$id",
            tags = if (animated) listOf("insp-key-toggle", "active") else listOf("insp-key-toggle"),
            modifier = Modifier.input(hoverable = true, clickable = true)
                .tooltipOnHover(if (animated) InspectorLang.stopAnimating else InspectorLang.animate).onClick { event ->
                    onToggle()
                    event.consume()
                },
        )
    }
}

private const val KeyIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.KEY_ADD_ID

@Composable
fun FieldLabel(label: String?, description: String?) {
    if (label == null) return FieldHelp(description)

    Row(tags = listOf("insp-field-head")) {
        Text(label, tags = listOf("insp-label"), modifier = Modifier.grow(1f))
        FieldHelp(description)
    }
}

@Composable
fun FieldHelp(description: String?) {
    val text = description ?: return

    Image(
        HelpIcon,
        tags = listOf("insp-help"),
        modifier = Modifier.size(9.px, 9.px).input(hoverable = true).tooltipOnHover(text),
    )
}

private const val HelpIcon = Assets.Hollowengine.Textures.Gui.Icons.INFO_ID

/** Lets a dragged slider hand on its value no more often than every [SliderIntervalNanos]. */
private class SliderPace {
    private var last = 0L

    fun due(): Boolean {
        val now = System.nanoTime()
        if (now - last < SliderIntervalNanos) return false
        last = now
        return true
    }
}

private const val SliderIntervalNanos = 100_000_000L

/** How many kinds a polymorphic field shows as a row of pills before it lists them in a dropdown. */
private const val MaxKindPills = 4

internal data class FieldRange(val min: Double, val max: Double, val slider: Boolean)

internal data class FieldHints(
    val range: FieldRange? = null,
    val multiline: Boolean = false,
    val asset: List<String> = emptyList(),
    val bone: Boolean = false,
    /** The registered editor the field asks for; see [InspectorWidgets]. */
    val widget: String? = null,
    val initialValue: String? = null,
    val componentField: String? = null,
    val enumKey: String? = null,
    val componentId: UUID? = null,
    val query: String = "",
)

private fun matchesQuery(query: String, vararg candidates: String): Boolean {
    if (query.isBlank()) return true
    return candidates.any { it.contains(query, ignoreCase = true) }
}

@Composable
internal fun ValueEditor(
    label: String?,
    description: String?,
    owner: ResourceLocation?,
    descriptor: SerialDescriptor,
    hints: FieldHints,
    value: JsonElement,
    path: String,
    onChange: (JsonElement) -> Unit,
) {
    if (descriptor.nonNullOriginal.serialName == SceneAddress.serializer().descriptor.serialName) {
        val current = if (value is JsonNull) null else runCatching {
            ComponentJson.format.decodeFromJsonElement(SceneAddress.serializer(), value)
        }.getOrNull()
        val type = hints.componentField?.let { key -> owner?.let(ComponentRegistry::ofOrNull)?.schema?.get(key)?.componentTarget }
        SceneAddressField(label, description, current, nullable = descriptor.isNullable, id = path, type = type) { next ->
            val encoded = if (next == null) JsonNull else ComponentJson.format.encodeToJsonElement(
                SceneAddress.serializer(), next,
            )
            onChange(encoded)
        }
        return
    }
    if (descriptor.isNullable) {
        NullableEditor(label, description, owner, descriptor, hints, value, path, onChange)
        return
    }
    val widgetId = hints.widget ?: descriptor.annotations.filterIsInstance<EditorWidget>().firstOrNull()?.id
    widgetId?.let(InspectorWidgets::find)?.let { widget ->
        widget.Content(InspectorWidgetField(label, description, descriptor, value, path, onChange, hints.componentId, hints.query))
        return
    }
    if (descriptor.serialName == TextureSource.serializer().descriptor.serialName) {
        val codec = TextureSource.serializer()
        val current = remember(value) { runCatching { ComponentJson.format.decodeFromJsonElement(codec, value) }.getOrNull() }
        FieldLabel(label, description)
        InspectorTextureSource(path, label.orEmpty(), current, hints.asset.ifEmpty { EditorAssetRegistry.textureExtensions }, presets = true) { next ->
            onChange(ComponentJson.format.encodeToJsonElement(codec, next))
        }
        return
    }

    when (val kind = descriptor.kind) {
        PrimitiveKind.BOOLEAN -> BooleanField(label, description, (value as? JsonPrimitive)?.booleanOrNull ?: false) {
            onChange(JsonPrimitive(it))
        }

        PrimitiveKind.STRING, PrimitiveKind.CHAR -> StringField(
            label, description, hints, (value as? JsonPrimitive)?.contentOrNull.orEmpty(), path,
        ) { onChange(JsonPrimitive(it)) }

        PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT, PrimitiveKind.LONG,
        PrimitiveKind.FLOAT, PrimitiveKind.DOUBLE,
            -> AutoNumberField(label, description, kind as PrimitiveKind, hints,
                (value as? JsonPrimitive)?.doubleOrNull ?: 0.0, path) { onChange(numberJson(kind, it)) }

        SerialKind.ENUM -> EnumField(label, description, descriptor,
            (value as? JsonPrimitive)?.contentOrNull, path, hints.enumKey) { onChange(JsonPrimitive(it)) }

        StructureKind.LIST -> {
            val size = VectorDescriptors.components(descriptor)
            if (size != null) ListVectorField(label, description, descriptor, size, value, path, onChange)
            else ListField(label, owner, descriptor, hints, value, path, onChange)
        }

        StructureKind.MAP -> MapField(label, owner, descriptor, hints, value, path, onChange)

        StructureKind.CLASS, StructureKind.OBJECT -> {
            val singleIndex = if (!isCompactVector(descriptor)) singleVisibleElementIndex(descriptor) else null
            when {
                isCompactVector(descriptor) -> VectorField(label, description, descriptor, value, path, onChange)
                singleIndex != null -> {
                    val elemName = descriptor.getElementName(singleIndex)
                    val elemDesc = descriptor.getElementDescriptor(singleIndex)
                    val body = value as? JsonObject ?: JsonObject(emptyMap())
                    val innerValue = body[elemName] ?: ComponentJson.defaultJson(elemDesc)
                    ValueEditor(
                        label = label,
                        description = description ?: ComponentLabels.fieldDescription(descriptor, singleIndex),
                        owner = owner,
                        descriptor = elemDesc,
                        hints = fieldHints(owner, descriptor, singleIndex, hints.componentId, hints.query),
                        value = innerValue,
                        path = "$path/$elemName",
                        onChange = { next -> onChange(body.withField(elemName, next)) },
                    )
                }

                else -> NestedField(label, owner, descriptor, hints, value, path, onChange)
            }
        }

        PolymorphicKind.SEALED, PolymorphicKind.OPEN -> PolymorphicField(
            label, owner, descriptor, value, path, hints, onChange
        )

        else -> UnsupportedField(label, descriptor)
    }
}

@Composable
private fun NullableEditor(
    label: String?,
    description: String?,
    owner: ResourceLocation?,
    descriptor: SerialDescriptor,
    hints: FieldHints,
    value: JsonElement,
    path: String,
    onChange: (JsonElement) -> Unit,
) {
    val inner = descriptor.nonNullOriginal
    val boolean = inner.kind == PrimitiveKind.BOOLEAN && hints.widget == null
    val current = if (boolean) (value as? JsonPrimitive)?.booleanOrNull else value.takeUnless { it is JsonNull }
    OptionalField(label, description, path, current, boolean,
        initial = { hints.componentField?.let { ComponentJson.modifierDefault(owner, it) }
            ?: ComponentJson.initialValue(inner, hints.initialValue) },
        onChange = { next -> onChange(when (next) {
            is Boolean -> JsonPrimitive(next)
            is JsonElement -> next
            else -> JsonNull
        }) },
    ) { ValueEditor(null, null, owner, inner, hints, value, path, onChange) }
}

@Composable
internal fun OptionalField(
    label: String?, description: String?, path: String, value: Any?, boolean: Boolean,
    initial: () -> Any?, onChange: (Any?) -> Unit, content: @Composable () -> Unit,
) {
    val present = value != null
    if (boolean) {
        var open by remember(path) { mutableStateOf(false) }
        val choices = listOf(null to InspectorLang.notSet, true to "gui.yes".lang,
            false to "gui.no".lang)
        Row(tags = listOf("insp-input-row")) {
            if (label != null) Text(label, tags = listOf("insp-label"), modifier = Modifier.size(0.px).grow(1f))
            FieldHelp(description)
            UiDropdown("insp-optional$path", choices.firstOrNull { it.first == value }?.second ?: InspectorLang.notSet,
                open, { open = it }, choices.map { (item, title) ->
                    UiDropdownItem(title, mark = UiMenuParts.radio(value == item)) { onChange(item) }
                })
        }
        return
    }

    Column(tags = listOf("insp-field")) {
        Row(tags = listOf("insp-field-head")) {
            if (label != null) Text(label, tags = listOf("insp-label"), modifier = Modifier.grow(1f))
            FieldHelp(description)
            Checkbox(
                id = "insp-optional$path",
                checked = present,
                onCheckedChange = { checked -> onChange(if (checked) initial() else null) },
                tags = listOf("insp-checkbox"),
                modifier = Modifier.input(hoverable = true, clickable = true),
            )
        }
        if (present) {
            content()
        }
    }
}

@Composable
internal fun BooleanField(
    label: String?,
    description: String?,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Column(tags = listOf("insp-field")) {
        Row(
            tags = listOf("insp-check-row"),
            modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
                .onClick { onChange(!checked) },
        ) {
            Checkbox(
                checked = checked,
                onCheckedChange = onChange,
                tags = listOf("insp-checkbox"),
            )
            if (label != null) Text(label, tags = listOf("insp-check-label"), modifier = Modifier.grow(1f))
            FieldHelp(description)
        }
    }
}

@Composable
internal fun StringField(
    label: String?,
    description: String?,
    hints: FieldHints,
    text: String,
    path: String,
    onChange: (String) -> Unit,
) {
    if (hints.bone) return BoneField(label, description, text) { onChange(it) }

    val host = LocalInspectorHost.current
    val candidates = if (hints.asset.isEmpty()) emptyList() else remember(hints.asset, host) {
        host?.assets(hints.asset).orEmpty()
    }

    Column(tags = listOf("insp-field")) {
        FieldLabel(label, description)
        Row(tags = listOf("insp-input-row")) {
            TextField(
                value = text,
                id = "insp-input$path",
                mode = if (hints.multiline) UiTextFieldMode.MULTI_LINE else UiTextFieldMode.SINGLE_LINE,
                fontSize = 9f,
                insight = UiCodeInsight(
                    completions = if (candidates.isEmpty()) null else assetCompletions(candidates),
                ),
                onChange = { typed ->
                    onChange(if (hints.asset.isEmpty()) typed else sanitizeAssetPath(typed))
                },
                tags = listOf("insp-input"),
                modifier = if (hints.multiline) Modifier.size(100.percent, 66.px) else Modifier.grow(1f),
            )
            hints.asset.takeIf { it.isNotEmpty() }?.let { extension ->
                AssetPickerButton(extension, text, label ?: extension.first()) { picked ->
                    onChange(picked)
                }
                AssetActionButton(extension, text) { created ->
                    onChange(created)
                }
            }
        }
    }
}


internal fun sanitizeAssetPath(text: String): String = buildString {
    text.forEach { char ->
        val folded = char.lowercaseChar()
        val accepted =
            folded in 'a'..'z' || folded in '0'..'9' || folded == '_' || folded == '.' || folded == '-' || folded == '/' || folded == ':'
        if (accepted) append(folded)
    }
}

@Composable
internal fun AutoNumberField(
    label: String?,
    description: String?,
    kind: PrimitiveKind,
    hints: FieldHints,
    number: Double,
    path: String,
    onChange: (Double) -> Unit,
) {
    val whole =
        kind == PrimitiveKind.BYTE || kind == PrimitiveKind.SHORT || kind == PrimitiveKind.INT || kind == PrimitiveKind.LONG
    val range = hints.range
    val pace = remember(path) { SliderPace() }
    val pending = remember(path) { arrayOfNulls<Double>(1) }

    NumberRow(
        label = label.orEmpty(),
        value = number,
        whole = whole,
        id = path,
        min = range?.min ?: Double.NEGATIVE_INFINITY,
        max = range?.max ?: Double.POSITIVE_INFINITY,
        slider = range?.slider == true,
        help = description,
        onGestureEnd = {
            pending[0]?.let(onChange)
            pending[0] = null
        },
    ) { next ->
        pending[0] = next
        if (pace.due()) {
            onChange(next)
            pending[0] = null
        }
    }
}

@Composable
internal fun EnumField(
    label: String?,
    description: String?,
    descriptor: SerialDescriptor,
    current: String?,
    path: String,
    fieldKey: String?,
    onChange: (String) -> Unit,
) {
    if (descriptor.elementsCount > MaxKindPills) {
        var open by remember(path) { mutableStateOf(false) }
        val choices = descriptor.elementNames.mapIndexed { i, name ->
            UiDropdownItem(ComponentLabels.enumValueName(descriptor, i, fieldKey), mark = UiMenuParts.radio(name == current)) {
                onChange(name)
            }
        }
        val selected = current?.let(descriptor::getElementIndex) ?: -1
        Column(tags = listOf("insp-field")) {
            FieldLabel(label, description)
            UiDropdown("insp-enum$path", choices.getOrNull(selected)?.label.orEmpty(), open, { open = it }, choices)
        }
        return
    }
    Column(tags = listOf("insp-field")) {
        FieldLabel(label, description)
        PillFlow {
            descriptor.elementNames.forEachIndexed { index, name ->
                Pill(
                    ComponentLabels.enumValueName(descriptor, index, fieldKey),
                    name == current,
                    id = "insp-choice$path/$name"
                ) {
                    onChange(name)
                }
            }
        }
    }
}

@Composable
private fun VectorField(
    label: String?,
    description: String?,
    descriptor: SerialDescriptor,
    value: JsonElement,
    path: String,
    onChange: (JsonElement) -> Unit,
) {
    val body = value as? JsonObject ?: JsonObject(emptyMap())
    val components = (0 until descriptor.elementsCount).mapNotNull { index ->
        val name = descriptor.getElementName(index)
        val kind = descriptor.getElementDescriptor(index).kind as? PrimitiveKind ?: return@mapNotNull null
        VectorComponent(name, kind, (body[name] as? JsonPrimitive)?.doubleOrNull ?: 0.0) { next ->
            onChange(body.withField(name, numberJson(kind, next)))
        }
    }
    VectorRow(label, description, path, components)
}

/** A vector written as a list of numbers, such as `Vec3f`: its components side by side, never added or removed. */
@Composable
private fun ListVectorField(
    label: String?,
    description: String?,
    descriptor: SerialDescriptor,
    size: Int,
    value: JsonElement,
    path: String,
    onChange: (JsonElement) -> Unit,
) {
    val kind = descriptor.getElementDescriptor(0).kind as? PrimitiveKind ?: return UnsupportedField(label, descriptor)
    val items = value as? JsonArray ?: JsonArray(emptyList())
    val numbers = List(size) { index -> (items.getOrNull(index) as? JsonPrimitive)?.doubleOrNull ?: 0.0 }
    NumericVector(label, description, path, numbers, kind) { index, next ->
        onChange(JsonArray(numbers.mapIndexed { other, old -> numberJson(kind, if (other == index) next else old) }))
    }
}

@Composable
internal fun NumericVector(
    label: String?, description: String?, path: String, numbers: List<Double>, kind: PrimitiveKind,
    onChange: (Int, Double) -> Unit,
) {
    val components = numbers.mapIndexed { index, number ->
        VectorComponent(VectorAxes[index], kind, number) { next -> onChange(index, next) }
    }
    VectorRow(label, description, path, components)
}

/** Three numbers on one row, the way a vector field of a component is shown; [step] for angles is a degree. */
@Composable
internal fun Vec3Row(
    label: String,
    value: Vec3f,
    path: String,
    description: String? = null,
    step: Double? = null,
    uniformLockable: Boolean = false,
    driverPath: String? = null,
    onChange: (Vec3f) -> Unit,
) {
    val numbers = floatArrayOf(value.x, value.y, value.z)
    var uniformLock by remember(path) { mutableStateOf(false) }
    VectorRow(
        label = label,
        description = description,
        path = path,
        driverPath = driverPath,
        components = numbers.indices.map { index ->
            VectorComponent(VectorAxes[index], PrimitiveKind.FLOAT, numbers[index].toDouble(), step) { next ->
                val nextFloat = next.toFloat()
                if (uniformLockable && uniformLock) {
                    val old = numbers[index]
                    if (abs(old) > 1e-4f) {
                        val ratio = nextFloat / old
                        onChange(Vec3f(numbers[0] * ratio, numbers[1] * ratio, numbers[2] * ratio))
                    } else {
                        onChange(Vec3f(nextFloat, nextFloat, nextFloat))
                    }
                } else {
                    val changed = numbers.copyOf().also { it[index] = nextFloat }
                    onChange(Vec3f(changed[0], changed[1], changed[2]))
                }
            }
        },
        headerTail = if (!uniformLockable) null else {
            {
                InspectorIconButton(
                    id = "insp-scale-lock-$path",
                    icon = if (uniformLock) VectorScaleLockIcon else VectorScaleUnlockIcon,
                    tooltip = Lang.Hollowengine.Gui.RigEditor.SCALE_UNIFORM_LOCK.lang,
                    active = uniformLock,
                    tags = listOf("inline"),
                ) { uniformLock = !uniformLock }
            }
        },
    )
}

internal class VectorComponent(
    val name: String,
    val kind: PrimitiveKind,
    val value: Double,
    val step: Double? = null,
    val onChange: (Double) -> Unit,
)

private val VectorAxes = listOf("x", "y", "z", "w")
private const val VectorScaleLockIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.LOCK_ID
private const val VectorScaleUnlockIcon = Assets.Hollowengine.Textures.Gui.Icons.Timeline.LOCK_OPEN_ID

@Composable
internal fun VectorRow(
    label: String?,
    description: String?,
    path: String,
    components: List<VectorComponent>,
    headerTail: HollowUiContent? = null,
    driverPath: String? = null,
) {
    Column(modifier = Modifier.driverMenu(driverPath), tags = listOf("insp-field")) {
        if (headerTail != null) {
            Row(tags = listOf("insp-field-head")) {
                FieldLabel(label, description)
                Box(modifier = Modifier.grow(1f))
                headerTail()
            }
        } else {
            FieldLabel(label, description)
        }
        Row(tags = listOf("insp-vector")) {
            components.forEach { component ->
                NumberField(
                    value = component.value,
                    id = "insp-number$path/${component.name}",
                    label = component.name,
                    whole = component.kind == PrimitiveKind.INT || component.kind == PrimitiveKind.LONG,
                    step = component.step,
                    modifier = Modifier.size(0.px, UiLength.Fit).grow(1f),
                    onChange = component.onChange,
                )
            }
        }
    }
}

@Composable
private fun NestedField(
    label: String?,
    owner: ResourceLocation?,
    descriptor: SerialDescriptor,
    hints: FieldHints,
    value: JsonElement,
    path: String,
    onChange: (JsonElement) -> Unit,
) {
    val body = value as? JsonObject ?: JsonObject(emptyMap())
    NestedFields(label, descriptor, path) {
        AutoFields(owner, descriptor, body, path, hints.query, componentId = hints.componentId, onChange = onChange)
    }
}

@Composable
internal fun NestedFields(label: String?, descriptor: SerialDescriptor, path: String, content: @Composable () -> Unit) {
    var expanded by remember(path) { mutableStateOf(true) }
    val title = label ?: ComponentLabels.prettify(descriptor.serialName.substringAfterLast('.'))

    Column(tags = listOf("insp-nested")) {
        Row(
            tags = listOf("insp-nested-head"),
            modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
                .onClick { expanded = !expanded },
        ) {
            DisclosureArrow(expanded)
            Text(title, tags = listOf("insp-label"))
        }
        if (expanded) Column(tags = listOf("insp-nested-body")) {
            content()
        }
    }
}

@Composable
private fun ListField(
    label: String?,
    owner: ResourceLocation?,
    descriptor: SerialDescriptor,
    hints: FieldHints,
    value: JsonElement,
    path: String,
    onChange: (JsonElement) -> Unit,
) {
    val items = value as? JsonArray ?: JsonArray(emptyList())
    val element = descriptor.getElementDescriptor(0)
    ListRows(label, element, items, path,
        add = { onChange(items.withItemAdded(it)) },
        remove = { onChange(items.withoutItem(it)) },
        summary = { item, index -> listItemSummary(element, item, index) },
    ) { index, item, title ->
        ValueEditor(title, null, owner, element, hints, item, "$path[$index]") {
            onChange(items.withItem(index, it))
        }
    }
}

@Composable
internal fun <T> ListRows(
    label: String?, element: SerialDescriptor, items: List<T>, path: String,
    add: (JsonElement) -> Unit, remove: (Int) -> Unit, summary: (T, Int) -> String,
    content: @Composable (Int, T, String?) -> Unit,
) {
    val animated = LocalAnimatedFields.current

    Column(tags = listOf("insp-nested")) {
        Row(tags = listOf("insp-nested-head")) {
            Text("${label.orEmpty()} (${items.size})", tags = listOf("insp-label"), modifier = Modifier.grow(1f))
            val kinds = if (element.kind is PolymorphicKind) ComponentJson.subclassDescriptors(element) else emptyList()
            var picking by remember { mutableStateOf(false) }
            var anchor by remember { mutableStateOf(UiRect.Zero) }
            Box(modifier = Modifier.onPlaced { anchor = it }) {
                InspectorIconButton(InspectorIcons.ADD, InspectorLang.add) {
                    if (kinds.size > 1) picking = true
                    else add(ComponentJson.defaultJson(element))
                }
            }
            if (picking) ContextMenu(
                "insp-add$path", anchor,
                kinds.map { kind ->
                    UiDropdownItem(ComponentLabels.typeName(kind)) {
                        add(ComponentJson.defaultOfSubclass(kind))
                    }
                },
                onExpandedChange = { picking = it },
            )
        }
        Column(tags = listOf("insp-nested-body")) {
            val collapsibleItems = element.kind is StructureKind.CLASS || element.kind is PolymorphicKind
            items.forEachIndexed { index, item ->
                key(index) {
                    if (collapsibleItems) {
                        var itemExpanded by remember(index) { mutableStateOf(items.size <= 2 || index == items.lastIndex) }
                        Column(tags = listOf("insp-list-card")) {
                            Row(
                                tags = listOf("insp-list-card-head"),
                                modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
                                    .onClick { event ->
                                        if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) itemExpanded = !itemExpanded
                                        event.consume()
                                    },
                            ) {
                                DisclosureArrow(itemExpanded)
                                Text(
                                    summary(item, index),
                                    tags = listOf("insp-list-card-title"),
                                )
                                InspectorIconButton(InspectorIcons.REMOVE, InspectorLang.remove) {
                                    remove(index)
                                }
                            }
                            if (itemExpanded) {
                                Column(tags = listOf("insp-list-card-body")) {
                                    CompositionLocalProvider(
                                        LocalAnimatedFields provides animated?.nested(index.toString()),
                                    ) {
                                        content(index, item, null)
                                    }
                                }
                            }
                        }
                    } else {
                        Row(tags = listOf("insp-list-item")) {
                            Column(modifier = Modifier.grow(1f).gap(4.px)) {
                                CompositionLocalProvider(LocalAnimatedFields provides animated?.nested(index.toString())) {
                                    content(index, item, "#${index + 1}")
                                }
                            }
                            InspectorIconButton(InspectorIcons.REMOVE, InspectorLang.remove) {
                                remove(index)
                            }
                        }
                    }
                }
            }
            if (items.isEmpty()) Text(InspectorLang.emptyList, tags = listOf("insp-hint"))
        }
    }
}

@Composable
private fun MapField(
    label: String?,
    owner: ResourceLocation?,
    descriptor: SerialDescriptor,
    hints: FieldHints,
    value: JsonElement,
    path: String,
    onChange: (JsonElement) -> Unit,
) {
    val body = value as? JsonObject ?: JsonObject(emptyMap())
    val valueDescriptor = descriptor.getElementDescriptor(1)

    Column(tags = listOf("insp-nested")) {
        Row(tags = listOf("insp-nested-head")) {
            Text("${label.orEmpty()} (${body.size})", tags = listOf("insp-label"), modifier = Modifier.grow(1f))
            InspectorIconButton(InspectorIcons.ADD, InspectorLang.add) {
                val name = generateSequence(1) { it + 1 }.first { "key$it" !in body }
                onChange(body.withField("key$name", ComponentJson.defaultJson(valueDescriptor)))
            }
        }
        Column(tags = listOf("insp-nested-body")) {
            body.forEach { (mapKey, mapValue) ->
                key(mapKey) {
                    Row(tags = listOf("insp-list-item")) {
                        Column(modifier = Modifier.grow(1f).gap(4.px)) {
                            TextField(
                                value = mapKey,
                                id = "insp-key$path/$mapKey",
                                fontSize = 9f,
                                onChange = { renamed -> onChange(body.withKeyRenamed(mapKey, renamed)) },
                                tags = listOf("insp-input"),
                                modifier = Modifier.size(100.percent, 22.px),
                            )
                            ValueEditor(
                                label = null,
                                description = null,
                                owner = owner,
                                descriptor = valueDescriptor,
                                hints = FieldHints(componentId = hints.componentId, query = hints.query),
                                value = mapValue,
                                path = "$path/$mapKey",
                                onChange = { onChange(body.withField(mapKey, it)) },
                            )
                        }
                        InspectorIconButton(InspectorIcons.REMOVE, InspectorLang.remove) {
                            onChange(body.withoutField(mapKey))
                        }
                    }
                }
            }
            if (body.isEmpty()) Text(InspectorLang.emptyList, tags = listOf("insp-hint"))
        }
    }
}

@Composable
private fun PolymorphicField(
    label: String?,
    owner: ResourceLocation?,
    descriptor: SerialDescriptor,
    value: JsonElement,
    path: String,
    hints: FieldHints,
    onChange: (JsonElement) -> Unit,
) {
    val body = value as? JsonObject ?: JsonObject(emptyMap())
    KindPicker(label, ComponentJson.subclassDescriptors(descriptor), ComponentJson.discriminatorOf(body),
        path, hints.enumKey, { onChange(ComponentJson.defaultOfSubclass(it)) }) { selected ->
        AutoFields(owner, selected, body, path, hints.query, componentId = hints.componentId, onChange = { edited ->
            onChange(ComponentJson.withDiscriminator(edited, selected.serialName))
        })
    }
}

@Composable
internal fun KindPicker(
    label: String?, alternatives: List<SerialDescriptor>, current: String?, path: String, fieldKey: String?,
    select: (SerialDescriptor) -> Unit, content: @Composable (SerialDescriptor) -> Unit,
) {
    fun title(kind: SerialDescriptor) = ComponentLabels.typeName(kind, fieldKey)
    val selected = alternatives.firstOrNull { it.serialName == current } ?: alternatives.firstOrNull()

    Column(tags = listOf("insp-nested")) {
        if (label != null) FieldLabel(label, description = null)
        if (alternatives.size > MaxKindPills) {
            var expanded by remember { mutableStateOf(false) }
            UiDropdown(
                id = "insp-kind$path",
                label = selected?.let(::title).orEmpty(),
                expanded = expanded,
                onExpandedChange = { expanded = it },
                items = alternatives.map { alternative ->
                    UiDropdownItem(
                        title(alternative),
                        mark = UiMenuParts.radio(alternative.serialName == current)
                    ) {
                        if (alternative.serialName != current) select(alternative)
                    }
                },
            )
        } else PillFlow {
            alternatives.forEach { alternative ->
                val name = alternative.serialName
                Pill(title(alternative), name == current, id = "insp-choice$path/$name") {
                    if (name != current) select(alternative)
                }
            }
        }
        if (selected != null && selected.elementsCount > 0) Column(tags = listOf("insp-nested-body")) {
            content(selected)
        }
    }
}

@Composable
internal fun UnsupportedField(label: String?, descriptor: SerialDescriptor) {
    Column(tags = listOf("insp-field")) {
        FieldLabel(label, description = null)
        Text(InspectorLang.unsupported(descriptor.serialName), tags = listOf("insp-hint"))
    }
}

internal fun singleVisibleElementIndex(descriptor: SerialDescriptor): Int? {
    var visible: Int? = null
    for (index in 0 until descriptor.elementsCount) {
        if (ComponentLabels.isHidden(descriptor, index)) continue
        if (visible != null) return null
        visible = index
    }
    return visible
}

private fun listItemSummary(descriptor: SerialDescriptor, value: JsonElement, index: Int): String {
    val obj = value as? JsonObject ?: return "#${index + 1}"
    val resolvedType = if (descriptor.kind is PolymorphicKind) {
        val typeName = ComponentJson.discriminatorOf(obj)
        typeName?.let { serial ->
            ComponentJson.subclassDescriptors(descriptor).firstOrNull { it.serialName == serial }
        }?.let(ComponentLabels::typeName)
    } else null
    return itemTitle(index, resolvedType) { name -> (obj[name] as? JsonPrimitive)?.contentOrNull }
}

internal fun itemTitle(index: Int, resolvedType: String?, lookup: (String) -> String?): String {
    val primary = listOf("animation", "name", "bone", "id").firstNotNullOfOrNull { key ->
        lookup(key)?.trim()?.takeIf { it.isNotEmpty() }
    }
    return when {
        resolvedType != null && primary != null -> "$resolvedType: $primary"
        resolvedType != null -> "#${index + 1}: $resolvedType"
        primary != null -> "#${index + 1}: $primary"
        else -> "#${index + 1}"
    }
}

/** A class of two to four numbers is a vector, and reads far better as one row than as four fields. */
internal fun isCompactVector(descriptor: SerialDescriptor): Boolean {
    if (descriptor.elementsCount !in 2..4) return false
    return (0 until descriptor.elementsCount).all { index ->
        val element = descriptor.getElementDescriptor(index)
        val kind = element.kind
        !element.isNullable && (kind == PrimitiveKind.FLOAT || kind == PrimitiveKind.DOUBLE || kind == PrimitiveKind.INT || kind == PrimitiveKind.LONG)
    }
}

private fun numberJson(kind: PrimitiveKind, value: Double): JsonPrimitive = when (kind) {
    PrimitiveKind.BYTE, PrimitiveKind.SHORT, PrimitiveKind.INT -> JsonPrimitive(value.toInt())
    PrimitiveKind.LONG -> JsonPrimitive(value.toLong())
    PrimitiveKind.FLOAT -> JsonPrimitive(value.toFloat())
    else -> JsonPrimitive(value)
}
