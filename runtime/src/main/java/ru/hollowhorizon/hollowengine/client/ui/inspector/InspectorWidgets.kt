package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.Composable
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.*
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionPoints
import ru.hollowhorizon.hollowengine.client.ui.Column
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneSourceSection
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.ExpressionField
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidget
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidgets
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Lang

/** A field handed to a registered editor: what it is called, its type, its value as JSON, and where edits go. */
class InspectorWidgetField(
    val label: String?,
    val description: String?,
    val descriptor: SerialDescriptor,
    val value: JsonElement,
    val path: String,
    val onChange: (JsonElement) -> Unit,
    val componentId: UUID? = null,
    val query: String = "",
)

/** An editor for a field that asks for it by [EditorWidget], drawn in place of the one its type would get. */
interface InspectorWidget {
    /** Search inside this field. Schema editors supply the typed value, document editors its JSON. */
    fun matches(value: Any, query: String): Boolean = false

    @Composable
    fun Content(field: InspectorWidgetField)
}

/** The first widget in schema order claims its [siblings]. Incomplete groups use the single-field editor. */
interface InspectorComponentWidget : InspectorWidget {
    val siblings: Set<String>
    fun accepts(config: ComponentConfig): Boolean = true

    @Composable
    fun Content(field: InspectorComponentField)
}

class InspectorComponentField(
    val config: ComponentConfig,
    val name: String,
    val label: String,
    val componentPath: String,
    val allowReset: Boolean,
    val animated: AnimatedFields?,
    val onChange: (ComponentConfig) -> Unit,
    val componentId: UUID? = null,
    val query: String = "",
)

/** The field editors fields can ask for by id; addons add their own. */
object InspectorWidgets {
    val point = ExtensionPoints.create<InspectorWidget>("hollowengine:inspector/widgets".rl)

    init {
        register(EditorWidgets.COLOR, InspectorColorField)
        register(EditorWidgets.MATERIAL, InspectorMaterialField)
        register(EditorWidgets.DRIVER, DriverField)
        register(EditorWidgets.LIGHT_RANGE, LightRangeField)
        register(EditorWidgets.LIGHT_SHADOWS, LightShadowsField)
        register(EditorWidgets.LIGHT_MEDIUM, LightMediumField)
        register(EditorWidgets.HUD_LAYERS, HudLayersField)
        register(EditorWidgets.SCENE_SOURCE, object : InspectorWidget {
            @Composable
            override fun Content(field: InspectorWidgetField) = SceneSourceSection(
                id = "scene-source/${field.path}",
                title = field.label ?: Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE.lang,
                placeholder = Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE_PLACEHOLDER.lang,
                clearTooltip = Lang.Hollowengine.Gui.Ide.Objects.SCENE_SOURCE_CLEAR.lang,
                current = (field.value as? JsonPrimitive)?.contentOrNull.orEmpty(),
            ) { field.onChange(JsonPrimitive(it)) }
        })
        register(EditorWidgets.COLLIDERS, object : InspectorWidget {
            @Composable
            override fun Content(field: InspectorWidgetField) =
                CollidersField(field.label, field.description, field.value, field.onChange)
        })
        register(EditorWidgets.SOUND_SOURCE, object : InspectorWidget {
            @Composable
            override fun Content(field: InspectorWidgetField) = SoundSourceField(
                field.label, field.description, (field.value as? JsonPrimitive)?.contentOrNull.orEmpty(), "insp-sound${field.path}",
            ) { field.onChange(JsonPrimitive(it)) }
        })
        register(EditorWidgets.ANIMATION_EXPRESSION, object : InspectorWidget {
            @Composable
            override fun Content(field: InspectorWidgetField) {
                val source = (field.value as? JsonObject)?.get("source")?.jsonPrimitive?.content.orEmpty()
                Column(tags = listOf("insp-field")) {
                    FieldLabel(field.label, field.description)
                    ExpressionField("", source, id = "insp-expression${field.path}") { field.onChange(JsonObject(mapOf("source" to JsonPrimitive(it)))) }
                }
            }
        })
    }

    fun register(id: String, widget: InspectorWidget): ExtensionHandle = point.register(id.rl, widget)

    /** The editor registered under [id], or null, and the field gets the editor of its type. */
    fun find(id: String): InspectorWidget? = point.find(id.rl)

    @OptIn(ExperimentalSerializationApi::class)
    internal fun groups(
        config: ComponentConfig, descriptor: SerialDescriptor, excluded: Set<String>, indices: List<Int>,
    ): Map<String, InspectorComponentWidget> = buildMap {
        fun available(name: String): Boolean {
            if (name in excluded || name in keys || values.any { name in it.siblings }) return false
            val index = descriptor.getElementIndex(name)
            return index >= 0 && !ComponentLabels.isHidden(descriptor, index)
        }
        for (index in indices) {
            val id = ComponentLabels.widget(descriptor, index) ?: continue
            val widget = find(id) as? InspectorComponentWidget ?: continue
            val name = descriptor.getElementName(index)
            if (name in widget.siblings || !available(name) || !widget.accepts(config)) continue
            if (widget.siblings.all(::available)) put(name, widget)
        }
    }
}
