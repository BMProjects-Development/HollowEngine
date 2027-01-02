@file:OptIn(ExperimentalSerializationApi::class)

package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.serializer
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.schema.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidget
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3d
import java.util.UUID
import kotlin.reflect.KType
import ru.hollowhorizon.hollowengine.generated.Lang

/** The descriptor supplies labels and the visible projection. Generated indices belong to the full schema. */
@Composable
internal fun <T : Any> AutoFields(
    owner: ResourceLocation?,
    descriptor: SerialDescriptor,
    value: T,
    path: String,
    query: String = "",
    excluded: Set<String> = emptySet(),
    allowReset: Boolean = true,
    componentId: UUID? = null,
    onChange: (T) -> Unit,
) {
    val schema = if (value is ComponentConfig) value.type.schema else ComponentSchema.of(value) ?: return
    val indices = remember(schema, descriptor) {
        schema.fields.mapNotNull { field -> descriptor.getElementIndex(field.key).takeIf { it >= 0 } }
    }
    if (value is ComponentConfig) {
        val groups = InspectorWidgets.groups(value, descriptor, excluded, indices)
        val animated = LocalAnimatedFields.current
        @Suppress("UNCHECKED_CAST")
        val change: (ComponentConfig) -> Unit = { onChange(it as T) }
        FieldRows(owner, descriptor, value, componentId, query, excluded, indices, groups) { index, name, label, hints ->
            val field = value.type.schema[name] ?: return@FieldRows
            val widget = groups[name]
            if (widget != null) {
                widget.Content(InspectorComponentField(value, name, label, path, allowReset, animated, change, componentId, hints.query))
            } else {
                ConfigField(owner, descriptor, index, label, hints, value, field, "$path/$name", allowReset, change)
            }
        }
        return
    }
    FieldRows(owner, descriptor, value, componentId, query, excluded, indices) { index, name, label, hints ->
        val field = schema[name] ?: return@FieldRows
        SchemaValue(owner, descriptor, index, label, hints, value as GeneratedAccess, field, "$path/$name") {
            @Suppress("UNCHECKED_CAST")
            onChange(it as T)
        }
    }
}

/** Copy the edited path without changing a live binding or a timeline's sampled value. */
internal fun GeneratedAccess.withInspectorValue(field: SchemaField, next: Any?): Any =
    when (this) {
        is GeneratedData -> heCopy { i -> heCopyField(i, if (i == field.index) next else heRead(i)) }
        else -> error("Missing generated copy operation for ${javaClass.name}")
    }

@Composable
private fun SchemaValue(
    owner: ResourceLocation?, parent: SerialDescriptor, index: Int, label: String?, hints: FieldHints,
    data: GeneratedAccess, field: SchemaField, path: String, onChange: (Any) -> Unit,
) {
    FieldControl(owner, parent, index, label, hints, data.heRead(field.index), field, path) { next ->
        val edited = try {
            data.withInspectorValue(field, next)
        } catch (_: IllegalArgumentException) {
            // A data class can reject a combination of otherwise valid field values.
            return@FieldControl
        }
        onChange(edited)
    }
}

@Composable
private fun ConfigField(
    owner: ResourceLocation?, parent: SerialDescriptor, index: Int, label: String, hints: FieldHints,
    data: ComponentConfig, field: SchemaField, path: String, allowReset: Boolean, onChange: (ComponentConfig) -> Unit,
) {
    val descriptor = parent.getElementDescriptor(index)
    if (!allowReset && field in data) {
        FieldControl(owner, parent, index, label, hints, data[field], field, path) { onChange(data.with(field, it)) }
        return
    }
    if (field !in data) {
        Row(tags = listOf("insp-input-row")) {
            FieldLabel(label, ComponentLabels.fieldDescription(parent, index))
            InspectorButton(Lang.Hollowengine.Gui.Inspector.DEFAULT_VALUE.lang, icon = InspectorIcons.ADD,
                id = "$path-override") {
                val initial = data[field] ?: field.initialValue(owner, descriptor.nonNullOriginal, hints)
                if (initial != null || descriptor.isNullable) onChange(data.with(field, initial))
            }
        }
        return
    }
    Row(tags = listOf("insp-input-row")) {
        Column(modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)) {
            FieldControl(owner, parent, index, label, hints, data[field], field, path) {
                onChange(data.with(field, it))
            }
        }
        InspectorIconButton(InspectorIcons.REMOVE, Lang.Hollowengine.Gui.Inspector.RESET_VALUE.lang,
            id = "$path-reset") { onChange(data.reset(field)) }
    }
}

@Composable
private fun FieldControl(
    owner: ResourceLocation?, parent: SerialDescriptor, index: Int, label: String?, hints: FieldHints,
    current: Any?, field: SchemaField, path: String, update: (Any?) -> Unit,
) {
    val descriptor = parent.getElementDescriptor(index)
    val kind = descriptor.nonNullOriginal
    val description = ComponentLabels.fieldDescription(parent, index)
    if (kind.serialName == SceneAddress.serializer().descriptor.serialName) {
        SceneAddressField(label, description, current as? SceneAddress, descriptor.isNullable, path, field.componentTarget, onChange = update)
        return
    }
    val widget = hints.widget ?: kind.annotations.filterIsInstance<EditorWidget>().firstOrNull()?.id
    if (descriptor.isNullable) {
        OptionalField(label, description, path, current, kind.kind == PrimitiveKind.BOOLEAN && widget == null,
            initial = { field.initialValue(owner, kind, hints) }, onChange = update) {
            if (current != null) SchemaControl(owner, field.declaredType, field.codec, kind, null, null, hints, current, path, widget, update)
        }
    } else if (current != null) {
        SchemaControl(owner, field.declaredType, field.codec, kind, label, description, hints, current, path, widget, update)
    }
}

@Composable
internal fun SchemaControl(
    owner: ResourceLocation?, type: KType?, codec: KSerializer<Any?>?, descriptor: SerialDescriptor,
    label: String?, description: String?, hints: FieldHints, value: Any, path: String, widget: String?,
    onChange: (Any?) -> Unit,
) {
    val kind = descriptor.kind
    fun serializer() = codec ?: ComponentJson.format.serializersModule.serializer(requireNotNull(type))
    if (widget == null) when {
        value is Boolean -> return BooleanField(label, description, value, onChange)
        value is String -> return StringField(label, description, hints, value, path, onChange)
        value is UUID -> return StringField(label, description, hints, value.toString(), path) { text ->
            runCatching { UUID.fromString(text) }.getOrNull()?.takeIf { it.toString().equals(text, true) }?.let(onChange)
        }
        value is Char -> return StringField(label, description, hints, value.toString(), path) {
            it.singleOrNull()?.let(onChange)
        }
        value is Number && kind is PrimitiveKind && kind != PrimitiveKind.STRING ->
            return AutoNumberField(label, description, kind, hints, value.toDouble(), path) {
                onChange(kind.number(it))
            }
        value is Enum<*> && kind == SerialKind.ENUM -> {
            val choices = remember(value.declaringJavaClass) { value.declaringJavaClass.enumConstants }
            return EnumField(label, description, descriptor, descriptor.getElementName(value.ordinal), path, hints.enumKey) {
                choices.getOrNull(descriptor.getElementIndex(it))?.let(onChange)
            }
        }
        value is Vec3f -> return Vec3Row(label.orEmpty(), value, path, description, onChange = onChange)
        value is Vec3d -> {
            val xyz = listOf(value.x, value.y, value.z)
            return NumericVector(label, description, path, xyz, PrimitiveKind.DOUBLE) { index, next ->
                val data = xyz.toMutableList().apply { set(index, next) }
                onChange(Vec3d(data[0], data[1], data[2]))
            }
        }
        value is List<*> && kind == StructureKind.LIST && type?.arguments?.singleOrNull()?.type != null -> {
            val element = descriptor.getElementDescriptor(0)
            val itemType = requireNotNull(type.arguments.single().type)
            if (!element.isNullable && element.kind !is PolymorphicKind &&
                value.all { it is GeneratedData || it is String || it is Number || it is Boolean || it is Enum<*> }
            ) {
                return ListRows(label, element, value, path, add = { initial ->
                    val format = ComponentJson.format
                    val item = runCatching {
                        format.decodeFromJsonElement(format.serializersModule.serializer(itemType), initial)
                    }.getOrNull()
                    if (item != null) onChange(value + item)
                }, remove = { index -> onChange(value.toMutableList().apply { removeAt(index) }) },
                    summary = { item, index ->
                        val schema = item?.let(ComponentSchema::of)
                        itemTitle(index, null) { name ->
                            schema?.get(name)?.let { (item as GeneratedAccess).heRead(it.index)?.toString() }
                        }
                    },
                ) { index, item, title ->
                    val itemWidget = element.annotations.filterIsInstance<EditorWidget>().firstOrNull()?.id
                    SchemaControl(owner, itemType, null, element, title, null, hints, requireNotNull(item),
                        "$path[$index]", itemWidget) { edited ->
                        onChange(value.toMutableList().apply { set(index, edited) })
                    }
                }
            }
        }
        value is GeneratedData && kind is PolymorphicKind -> {
            val alternatives = ComponentJson.subclassDescriptors(descriptor)
            val name = subtypeName(value)
            if (alternatives.any { it.serialName == name }) {
                return KindPicker(label, alternatives, name, path, hints.enumKey, { choice ->
                    val next = runCatching {
                        ComponentJson.format.decodeFromJsonElement(serializer(), ComponentJson.defaultOfSubclass(choice))
                    }.getOrNull()
                    if (next != null) onChange(next)
                }) { selected -> AutoFields(owner, selected, value, path, hints.query, componentId = hints.componentId, onChange = onChange) }
            }
        }
        value is GeneratedData && kind == StructureKind.CLASS && isCompactVector(descriptor) -> {
            val schema = requireNotNull(ComponentSchema.of(value))
            val parts = (0 until descriptor.elementsCount).mapNotNull { index ->
                val name = descriptor.getElementName(index)
                val part = schema[name] ?: return@mapNotNull null
                val number = value.heRead(part.index) as? Number ?: return@mapNotNull null
                val primitive = descriptor.getElementDescriptor(index).kind as PrimitiveKind
                VectorComponent(name, primitive, number.toDouble()) { next ->
                    runCatching { value.withInspectorValue(part, primitive.number(next)) }.getOrNull()?.let(onChange)
                }
            }
            if (parts.size == descriptor.elementsCount) return VectorRow(label, description, path, parts)
        }
        value is GeneratedData && kind == StructureKind.CLASS -> {
            val single = singleVisibleElementIndex(descriptor)
            if (single != null) {
                val name = descriptor.getElementName(single)
                val child = ComponentSchema.of(value)?.get(name)
                if (child != null) return SchemaValue(owner, descriptor, single, label,
                    fieldHints(owner, descriptor, single, hints.componentId, hints.query), value, child, "$path/$name", onChange)
            } else return NestedFields(label, descriptor, path) {
                AutoFields(owner, descriptor, value, path, hints.query, componentId = hints.componentId, onChange = onChange)
            }
        }
    }

    // Legacy widget contracts and custom serializers own only this field's wire representation.
    val adapter = remember(type, codec) { serializer() }
    val format = ComponentJson.format
    val encoded = format.encodeToJsonElement(adapter, value)
    ValueEditor(label, description, owner, descriptor, hints, encoded, path) { next ->
        val decoded = runCatching { format.decodeFromJsonElement(adapter, next) }.getOrElse { return@ValueEditor }
        onChange(decoded)
    }
}

private fun SchemaField.serializer(): KSerializer<Any?> =
    codec ?: ComponentJson.format.serializersModule.serializer(requireNotNull(declaredType))

private fun SchemaField.initialValue(owner: ResourceLocation?, descriptor: SerialDescriptor, hints: FieldHints): Any? {
    ComponentJson.modifierValue(owner, key)?.let { return it }
    return runCatching {
        ComponentJson.format.decodeFromJsonElement(serializer(), ComponentJson.initialValue(descriptor, hints.initialValue))
    }.getOrNull()
}

internal fun PrimitiveKind.number(value: Double): Number = when (this) {
    PrimitiveKind.BYTE -> value.toInt().coerceIn(Byte.MIN_VALUE.toInt(), Byte.MAX_VALUE.toInt()).toByte()
    PrimitiveKind.SHORT -> value.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
    PrimitiveKind.INT -> value.toInt()
    PrimitiveKind.LONG -> value.toLong()
    PrimitiveKind.FLOAT -> value.toFloat()
    else -> value
}
