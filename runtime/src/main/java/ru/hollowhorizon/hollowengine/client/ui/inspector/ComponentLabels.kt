@file:OptIn(ExperimentalSerializationApi::class)

package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.Composable
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor
import net.minecraft.locale.Language
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.Text
import ru.hollowhorizon.hollowengine.client.ui.ide.PartIcons
import ru.hollowhorizon.hollowengine.client.ui.widgets.rememberVideoApi
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.media.VideoPlayerComponent
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.hasComponentType
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeFactory
import ru.hollowhorizon.hollowengine.generated.Lang

@Composable
internal fun ComponentAvailabilityHint(component: Any) {
    if (component.hasComponentType<VideoPlayerComponent>() && rememberVideoApi() == null) {
        Text(Lang.Hollowengine.Gui.Video.MISSING_ADDON.lang, tags = listOf("insp-hint", "warning"))
    }
}

/**
 * What a field or a component is called, and how it wants to be edited.
 */
internal object ComponentLabels {
    fun componentKey(id: ResourceLocation): String =
        "hollowengine.component.${id.namespace}.${id.path.replace('/', '.')}"

    fun componentName(id: ResourceLocation, descriptor: SerialDescriptor, fallbackKey: String? = null): String {
        descriptor.annotations.filterIsInstance<EditorName>().firstOrNull()?.let { return translate(it.name) }
        (ComponentRegistry.ofOrNull(id)?.factory as? NodeFactory)?.let { return it.path }
        return translateOrNull(componentKey(id)) ?: fallbackKey?.let(::translateOrNull)
            ?: prettify(id.path.substringAfterLast('/'))
    }

    fun componentDescription(descriptor: SerialDescriptor): String? =
        descriptor.annotations.filterIsInstance<EditorDescription>().firstOrNull()?.let { translate(it.description) }

    fun componentIcon(descriptor: SerialDescriptor): String? =
        descriptor.annotations.filterIsInstance<EditorIcon>().firstOrNull()?.icon

    fun category(descriptor: SerialDescriptor): String? =
        descriptor.annotations.filterIsInstance<EditorCategory>().firstOrNull()?.category?.takeIf { it.isNotBlank() }

    fun fieldName(owner: ResourceLocation?, descriptor: SerialDescriptor, index: Int): String =
        fieldName(owner, descriptor.getElementName(index), descriptor.getElementAnnotations(index))

    fun fieldName(owner: ResourceLocation?, name: String, annotations: List<Annotation>): String {
        annotations.filterIsInstance<EditorName>().firstOrNull()?.let { return translate(it.name) }
        val key = owner?.let { "${componentKey(it)}.${name}" }
        return key?.let(::translateOrNull) ?: prettify(name)
    }

    /** What a value of an enum is called: its [EditorName] when it has one, its own name otherwise. */
    fun enumValueName(descriptor: SerialDescriptor, index: Int, fieldKey: String? = null): String =
        descriptor.getElementAnnotations(index).filterIsInstance<EditorName>().firstOrNull()?.let { translate(it.name) }
            ?: fieldKey?.let { translateOrNull("$it.${descriptor.getElementName(index).lowercase()}") }
            ?: prettify(descriptor.getElementName(index))

    fun typeName(descriptor: SerialDescriptor, fieldKey: String? = null): String =
        descriptor.annotations.filterIsInstance<EditorName>().firstOrNull()?.let { translate(it.name) }
            ?: fieldKey?.let { translateOrNull("$it.${descriptor.serialName.lowercase()}") }
            ?: prettify(descriptor.serialName.substringAfterLast('/').substringAfterLast('.'))

    fun fieldKey(owner: ResourceLocation?, descriptor: SerialDescriptor, index: Int): String? =
        descriptor.getElementAnnotations(index).filterIsInstance<EditorName>().firstOrNull()?.name
            ?: owner?.let { "${componentKey(it)}.${descriptor.getElementName(index)}" }

    fun initialValue(descriptor: SerialDescriptor, index: Int): String? =
        descriptor.getElementAnnotations(index).filterIsInstance<EditorDefault>().firstOrNull()?.json

    fun fieldDescription(descriptor: SerialDescriptor, index: Int): String? =
        descriptor.getElementAnnotations(index).filterIsInstance<EditorDescription>().firstOrNull()
            ?.let { translate(it.description) }

    fun isHidden(descriptor: SerialDescriptor, index: Int): Boolean =
        descriptor.getElementAnnotations(index).any { it is EditorHidden }

    fun isHidden(descriptor: SerialDescriptor): Boolean = descriptor.annotations.any { it is EditorHidden }

    fun range(descriptor: SerialDescriptor, index: Int): FieldRange? =
        descriptor.getElementAnnotations(index).filterIsInstance<EditorRange>().firstOrNull()?.let {
            FieldRange(min = it.min, max = it.max, slider = it.slider)
        }

    fun isBone(descriptor: SerialDescriptor, index: Int): Boolean =
        descriptor.getElementAnnotations(index).any { it is EditorBone }

    fun widget(descriptor: SerialDescriptor, index: Int): String? =
        descriptor.getElementAnnotations(index).filterIsInstance<EditorWidget>().firstOrNull()?.id

    fun isMultiline(descriptor: SerialDescriptor, index: Int): Boolean =
        descriptor.getElementAnnotations(index).any { it is EditorMultiline }

    fun asset(descriptor: SerialDescriptor, index: Int): List<String> =
        descriptor.getElementAnnotations(index).filterIsInstance<EditorAsset>().flatMap { it.extensions.toList() }
            .distinct()

    fun translate(value: String): String = translateOrNull(value) ?: value

    private fun translateOrNull(key: String): String? =
        Language.getInstance().let { if (it.has(key)) it.getOrDefault(key) else null }

    fun prettify(name: String): String {
        val spaced = buildString {
            name.forEachIndexed { index, char ->
                if (char == '_' || char == '-') {
                    append(' ')
                    return@forEachIndexed
                }
                if (index > 0 && char.isUpperCase() && !name[index - 1].isUpperCase()) {
                    append(' ')
                    append(char.lowercaseChar())
                    return@forEachIndexed
                }
                append(char)
            }
        }
        return spaced.trim().replaceFirstChar { it.uppercase() }
    }
}
