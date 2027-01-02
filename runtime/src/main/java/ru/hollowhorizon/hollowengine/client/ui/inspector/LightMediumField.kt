package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.LocalTextureConsumer
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.MaterialReferencePicker
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.generated.Lang

internal object LightMediumField : InspectorComponentWidget {
    override val siblings = emptySet<String>()
    private val serializer = LightMedium.serializer()
    private val enabled = LightMedium::enabled.name

    override fun accepts(config: ComponentConfig) = config.isType<LightSource>()

    override fun matches(value: Any, query: String) =
        ((value as? LightMedium)?.material as? MaterialRef.Inline)?.material?.matchesParameter(query) == true ||
            matchesInspectorFields(null, serializer.descriptor, value, query)

    @Composable
    override fun Content(field: InspectorComponentField) {
        val config = field.config
        val property = config.type.schema.property(field.name)
        val reset: (() -> Unit)? = if (field.allowReset && property in config) {
            { field.onChange(config.reset(property)) }
        } else null
        CompositionLocalProvider(LocalTextureConsumer provides field.componentId) {
            Settings("${field.componentPath}/${field.name}", config[property] as? LightMedium ?: LightMedium(), field.query, reset) {
                field.onChange(config.with(LightSource::volume, it))
            }
        }
    }

    @Composable
    override fun Content(field: InspectorWidgetField) {
        val format = ComponentJson.format
        val current = remember(field.value, format) {
            runCatching { format.decodeFromJsonElement(serializer, field.value) }.getOrNull()
        } ?: return UnsupportedField(field.label, field.descriptor)
        CompositionLocalProvider(LocalTextureConsumer provides field.componentId) {
            Settings(field.path, current, field.query, null) { field.onChange(format.encodeToJsonElement(serializer, it)) }
        }
    }

    @Composable
    private fun Settings(path: String, value: LightMedium, query: String, reset: (() -> Unit)?, change: (LightMedium) -> Unit) {
        var open by remember(path) { mutableStateOf(value.enabled) }
        val owner = LocalInspectorSceneOwner.current as? SceneObject
        val animated = LocalAnimatedFields.current
        CollapsibleSection(
            MEDIUM_LANG.lang, open || query.isNotBlank(), path, trailing = {
                if (reset != null) InspectorIconButton(
                    InspectorIcons.REMOVE, Lang.Hollowengine.Gui.Inspector.RESET_VALUE.lang, "$path-reset", onClick = reset,
                )
                Box(tags = listOf("insp-shadow-switch"), attributes = mapOf("keyed" to (animated?.isAnimated(enabled) != null).toString())) {
                    AnimatedField(animated, enabled) {
                        Checkbox(
                            checked = value.enabled, variant = UiCheckboxVariant.SWITCH, id = "$path/$enabled",
                            modifier = Modifier.input(hoverable = true, clickable = true).tooltipOnHover("$MEDIUM_LANG.enabled".lang),
                            onCheckedChange = { open = it; change(value.copy(enabled = it)) },
                        )
                    }
                }
            },
            onToggle = { open = !open },
        ) {
            var menu by remember(path) { mutableStateOf(false) }
            fun label(shared: Boolean) = (if (shared) "$MEDIUM_LANG.shared" else "$MEDIUM_LANG.beam").lang
            val modes = listOf(false, true).map { shared ->
                UiDropdownItem(label(shared), mark = UiMenuParts.radio(value.shared == shared)) {
                    change(value.copy(shared = shared))
                }
            }
            AnimatedField(animated, LightMedium::shared.name) {
                Box(id = "$path-mode", modifier = Modifier.input(hoverable = true).tooltipOnHover("$MEDIUM_LANG.hint".lang)) {
                    UiDropdown("$path/shared", label(value.shared), menu, { menu = it }, modes)
                }
            }
            val ref = value.material
            MaterialReferencePicker(path, owner, owner?.enclosingSourceRoot(), ref, MaterialEditorTarget.VOLUME) {
                change(value.copy(material = it))
            }
            if (ref is MaterialRef.Inline) {
                MaterialSpecEditor(path, ref.material, defaults = null, prefix = "material.material", query = query,
                    target = MaterialEditorTarget.VOLUME) {
                    change(value.copy(material = MaterialRef.Inline(it)))
                }
            }
            val graph = when (ref) {
                is MaterialRef.Inline -> null
                is MaterialRef.Resource -> ref.id
                is MaterialRef.Instance -> owner?.let { ref.target.resolveComponent(it)?.materialSpecOrNull()?.graph }
                MaterialRef.Default -> null
            }
            if (graph != null && ShaderMaterials.read(graph)?.hasVolume != true) Hint("$MEDIUM_LANG.missing".lang)
        }
    }
}
