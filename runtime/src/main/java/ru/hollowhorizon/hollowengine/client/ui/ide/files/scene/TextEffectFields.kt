package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.api.schema.*
import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.client.ui.text.UiTextEffect
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorHidden
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.edited
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneStyleModifiers
import ru.hollowhorizon.hollowengine.common.ui.scene.UiTextEffects
import java.util.UUID
import kotlin.reflect.KClass
import kotlin.reflect.full.createInstance

internal object TextEffectTypes {
    val choices = UiTextEffect::class.sealedSubclasses.filterNot { it.java.isAnnotationPresent(EditorHidden::class.java) }

    fun create(type: KClass<out UiTextEffect>): UiTextEffect = type.objectInstance ?: type.createInstance()

    fun label(type: KClass<out UiTextEffect>): String =
        type.java.getAnnotation(EditorName::class.java)?.name?.let(ComponentLabels::translate)
            ?: ComponentLabels.prettify(type.java.simpleName)

    fun edit(effect: UiTextEffect, field: SchemaField, value: Any?): UiTextEffect {
        val data = effect as GeneratedData
        return data.heCopy { i ->
            data.heCopyField(i, if (i == field.index) value else data.heRead(i))
        } as UiTextEffect
    }
}

@Composable
internal fun TextEffectFields(id: UUID, spec: UiTextEffects, change: (UiTextEffects, String?) -> Unit) {
    val effects = SceneStyleModifiers.read(spec, UiProps.TextEffects).orEmpty()
    val animated = LocalAnimatedFields.current?.nested("textEffects")
    fun set(next: List<UiTextEffect>, mergeKey: String? = null) = change(spec.edited {
        SceneStyleModifiers.write(this, UiProps.TextEffects, next)
    }, mergeKey)
    for ((i, effect) in effects.withIndex()) key(i, effect::class) {
        var expanded by remember { mutableStateOf(true) }
        CollapsibleSection(TextEffectTypes.label(effect::class), expanded, "text-effect-$id-$i",
            trailing = {
                InspectorIconButton(InspectorIcons.REMOVE, InspectorLang.remove, "remove-effect-$id-$i") {
                    set(effects.toMutableList().apply { removeAt(i) })
                }
            }, onToggle = { expanded = !expanded }) {
            val schema = ComponentSchema.of(effect) ?: return@CollapsibleSection
            val data = effect as GeneratedData
            val owner = ComponentRegistry.idFor(spec::class)
            val keys = animated?.nested(i.toString())
            for (field in schema.configuration) {
                if (field.annotations.any { it is EditorHidden }) continue
                val label = ComponentLabels.fieldName(owner, field.key, field.annotations)
                val path = "/$id/textEffects/$i/${field.key}"
                val value = data.heRead(field.index)
                fun replace(next: Any?, key: String?) {
                    val updated = TextEffectTypes.edit(effect, field, next)
                    set(effects.toMutableList().apply { set(i, updated) }, key)
                }
                fun update(next: Any?) = replace(next, path)
                AnimatedField(keys, field.key) {
                    when (value) {
                        is Float -> NumberRow(label, value, path, onChange = ::update)
                        is Int -> NumberRow(label, value, path, onChange = ::update)
                        is Boolean -> ToggleRow(label, value) { replace(it, null) }
                        is String -> TextRow(label, value, path, onChange = ::update)
                        is UiColor, null -> if (field.declaredType?.classifier == UiColor::class) {
                            ColorSwatch(path, label, value, clearable = field.declaredType.isMarkedNullable, change = ::update)
                        }
                        is Enum<*> -> {
                            FieldLabel(label, null)
                            PillFlow {
                                for (item in value.declaringJavaClass.enumConstants) {
                                    Pill(ComponentLabels.prettify(item.name), value == item, "$path/$item") {
                                        replace(item, null)
                                    }
                                }
                            }
                        }
                        is List<*> -> if (field.declaredType?.arguments?.singleOrNull()?.type?.classifier == UiColor::class) {
                            @Suppress("UNCHECKED_CAST")
                            EffectColors(path, label, value as List<UiColor>, keys?.nested(field.key), ::replace)
                        }
                    }
                }
            }
        }
    }
    var open by remember(id) { mutableStateOf(false) }
    UiDropdown("add-effect-$id", InspectorLang.add, open, { open = it },
        TextEffectTypes.choices.sortedBy(TextEffectTypes::label).map { kind ->
            UiDropdownItem(TextEffectTypes.label(kind)) { set(effects + TextEffectTypes.create(kind)) }
        }, icon = InspectorIcons.ADD)
}

@Composable
private fun EffectColors(
    path: String, label: String, colors: List<UiColor>, animated: AnimatedFields?, change: (List<UiColor>, String?) -> Unit,
) {
    for ((index, color) in colors.withIndex()) key(index) {
        AnimatedField(animated, index.toString()) {
            ColorSwatch("$path/$index", "$label ${index + 1}", color) { next ->
                val updated = colors.toMutableList()
                if (next == null) updated.removeAt(index) else updated[index] = next
                change(updated, next?.let { "$path/$index" })
            }
        }
    }
    InspectorIconButton(InspectorIcons.ADD, InspectorLang.add, "$path/add") { change(colors + UiColor.White, null) }
}
