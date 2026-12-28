@file:OptIn(ExperimentalSerializationApi::class)

package ru.hollowhorizon.hollowengine.client.ui.inspector

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidget
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig

internal fun matchesInspectorFields(
    owner: ResourceLocation?, descriptor: SerialDescriptor, value: Any?, query: String,
): Boolean = (0 until descriptor.elementsCount).any { index ->
    if (ComponentLabels.isHidden(descriptor, index)) return@any false
    val name = descriptor.getElementName(index)
    name.contains(query, true) || ComponentLabels.fieldName(owner, descriptor, index).contains(query, true) ||
        matchesInspectorChild(owner, descriptor, index, value, query)
}

internal fun matchesInspectorChild(
    owner: ResourceLocation?, parent: SerialDescriptor, index: Int, value: Any?, query: String,
): Boolean {
    val name = parent.getElementName(index)
    val child = when (value) {
        is JsonObject -> value[name]
        is ComponentConfig -> value[name]
        is GeneratedAccess -> ComponentSchema.of(value)?.get(name)?.let { value.heRead(it.index) }
        else -> null
    } ?: return false
    return matchesValue(owner, parent.getElementDescriptor(index), child, query, ComponentLabels.widget(parent, index))
}

internal fun subtypeName(value: Any): String? = when (value) {
    is JsonElement -> ComponentJson.discriminatorOf(value)
    else -> value.javaClass.getAnnotation(SerialName::class.java)?.value ?: value::class.qualifiedName
}

private fun matchesValue(
    owner: ResourceLocation?, descriptor: SerialDescriptor, value: Any?, query: String, widget: String? = null,
): Boolean {
    if (value == null || value is JsonNull) return false
    val type = descriptor.nonNullOriginal
    val id = widget ?: type.annotations.filterIsInstance<EditorWidget>().firstOrNull()?.id
    id?.let(InspectorWidgets::find)?.let { return it.matches(value, query) }
    return when (type.kind) {
        is PolymorphicKind -> {
            val name = subtypeName(value)
            val selected = ComponentJson.subclassDescriptors(type).firstOrNull { it.serialName == name } ?: return false
            matchesInspectorFields(owner, selected, value, query)
        }
        StructureKind.CLASS -> matchesInspectorFields(owner, type, value, query)
        StructureKind.LIST -> (value as? List<*>)?.any { matchesValue(owner, type.getElementDescriptor(0), it, query) } == true
        StructureKind.MAP -> (value as? Map<*, *>)?.values?.any { matchesValue(owner, type.getElementDescriptor(1), it, query) } == true
        else -> false
    }
}
