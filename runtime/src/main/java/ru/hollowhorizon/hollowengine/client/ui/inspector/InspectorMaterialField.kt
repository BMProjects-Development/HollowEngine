package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaderDeclarations
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxShaderRow
import kotlinx.serialization.json.JsonElement
import ru.hollowhorizon.hollowengine.client.models.gltf.resolveEmbeddedTextures
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.models.internal.specification
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.MaterialAlphaCutoff
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.ShaderRenderSettings
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.graphText
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect.Shader
import ru.hollowhorizon.hollowengine.client.ui.style.problems
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun Any.meshLayers(): List<*> = when (this) {
    is Mesh -> layers
    is ComponentConfig if isType<Mesh>() -> this[Mesh::layers.name] as? List<*>
    else -> null
}.orEmpty()

internal fun Any.materialSpecOrNull(layer: Int? = null): MaterialSpec? {
    if (layer != null) return (meshLayers().getOrNull(layer) as? MaterialRef.Inline)?.material
    return when (this) {
        is MaterialInstance -> material
        is Mesh -> (material as? MaterialRef.Inline)?.material
        is Decal -> (material as? MaterialRef.Inline)?.material
        is LightSource -> (volume.material as? MaterialRef.Inline)?.material
        is ComponentConfig if isType<MaterialInstance>() -> this[MaterialInstance::material.name] as? MaterialSpec
        is ComponentConfig if isType<Mesh>() -> (this[Mesh::material.name] as? MaterialRef.Inline)?.material
        is ComponentConfig if isType<Decal>() -> (this[Decal::material.name] as? MaterialRef.Inline)?.material
        is ComponentConfig if isType<LightSource>() ->
            ((this[LightSource::volume.name] as? LightMedium)?.material as? MaterialRef.Inline)?.material
        else -> null
    }
}

private fun ShaderGraphProperty.matches(query: String) = query.isBlank() ||
    name.contains(query, true) || title.contains(query, true) || group.lang.contains(query, true)

internal fun MaterialSpec.matchesParameter(query: String): Boolean =
    graph.contains(query, true) || ShaderMaterials.modelParameters(graph, null).any { it.matches(query) } ||
        (arguments.keys + vectors.keys + textures.keys + colors.keys).any { it.contains(query, true) }

/** An imported material is initially populated with the model's values, including its scalar factors. */
internal fun MaterialSpec.hasImportedValue(key: String, source: MaterialSpec?): Boolean =
    source != null && graph == source.graph && arguments[key] == source.arguments[key] &&
        vectors[key] == source.vectors[key] && colors[key] == source.colors[key] && textures[key] == source.textures[key]

/** The entity editor owns a document mirror. It can read imported values even without a live mount. */
@Composable
internal fun materialDefaults(node: SceneObject?, id: UUID?, layer: Int? = null): MaterialSpec? {
    if (node == null || id == null) return null
    val current = node.component(id)
    val source = when (current) {
        is Mesh -> current.source
        is ComponentConfig if current.isType<Mesh>() -> current[Mesh::source.name]
        else -> null
    } as? MeshSource.Asset
    val material = if (source == null) {
        val model = ClientModelMount.ofRoot(node)?.model ?: node.sceneSource?.location
            ?.let(ResourceLocation::tryParse)?.let(HollowModelManager::getLoadedOrNull)
        model?.importedMaterials?.get(id)
    } else {
        val model = source.model.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)
            ?.let(HollowModelManager::getLoadedOrNull)
        val definition = model?.nodes?.firstOrNull {
            if (source.node.isBlank()) it.mesh?.primitives?.isNotEmpty() == true
            else (it.name ?: "Node_${it.index}") == source.node
        } ?: (node.modelSource as? NodeDefinition)?.takeIf { source.model.isBlank() }
        definition?.mesh?.primitives?.getOrNull(source.primitive)?.material
    }
    val imported = node.defaultComponents?.get(id)
    return remember(material, imported, layer) {
        material?.specification() ?: imported?.create()?.data?.materialSpecOrNull(layer)
    }
}

internal object InspectorMaterialField : InspectorWidget {
    override fun matches(value: Any, query: String): Boolean {
        val material = when (value) {
            is MaterialSpec -> value
            is JsonElement -> runCatching { ComponentJson.format.decodeFromJsonElement(MaterialSpec.serializer(), value) }.getOrNull()
            else -> null
        }
        return material?.matchesParameter(query) == true
    }

    @Composable
    override fun Content(field: InspectorWidgetField) {
        val format = ComponentJson.format
        val value = remember(field.value, format) {
            runCatching { format.decodeFromJsonElement(MaterialSpec.serializer(), field.value) }.getOrNull()
        } ?: return UnsupportedField(field.label, field.descriptor)
        val defaults = materialDefaults(LocalInspectorSceneOwner.current as? SceneObject, field.componentId)
        CompositionLocalProvider(LocalTextureConsumer provides field.componentId) {
            MaterialSpecEditor(field.path, value, defaults, query = field.query) {
                field.onChange(format.encodeToJsonElement(MaterialSpec.serializer(), it))
            }
        }
    }
}

internal enum class MaterialEditorTarget {
    MESH, RIBBON, DECAL, VOLUME;

    fun accepts(graph: ShaderGraph) = when (this) {
        VOLUME -> graph.hasVolume
        DECAL -> graph.hasSurface
        MESH, RIBBON -> graph.hasVolume || graph.hasSurface
    }
}

@Composable
internal fun MaterialSpecEditor(
    id: String, value: MaterialSpec, defaults: MaterialSpec?, prefix: String = "",
    tracks: List<String> = emptyList(), sampled: MaterialSpec? = null, query: String = "",
    target: MaterialEditorTarget = MaterialEditorTarget.MESH, shaderHint: String? = null,
    edit: (MaterialSpec) -> Unit,
) {
    val core = target == MaterialEditorTarget.RIBBON && !ShaderMaterials.isGraph(value.graph)
    val graph = if (!core) ShaderMaterials.read(value.graph) else {
        val declaration = VfxShaderDeclarations.of(value.graph)
        remember(declaration) { declaration?.materialDefinition() }
    }
    val preview = sampled?.takeIf { it.graph == value.graph }
    Column(id = "material-editor-$id", tags = listOf("material-editor")) {
        if (shaderHint != null) {
            VfxShaderRow(value.graph, shaderHint, "$id-shader", ShaderTarget.SURFACE) {
                edit(value.copy(graph = it ?: DEFAULT_MODEL_MATERIAL))
            }
        } else {
            Label(Lang.Hollowengine.Gui.MaterialRef.GRAPH.lang)
            GraphPicker(id, value.graph, ShaderTarget.SURFACE, compatible = target::accepts) { edit(value.copy(graph = it)) }
        }
        if (graph?.target != ShaderTarget.SURFACE) {
            Hint(surfaceText(if (graph == null) "missing_graph" else "wrong_graph"))
        } else if (!core && !target.accepts(graph)) {
            Hint(graphText(when (target) {
                MaterialEditorTarget.VOLUME -> "requires_volume"
                MaterialEditorTarget.DECAL -> "requires_surface"
                else -> "problem.missing_shading"
            }))
        } else {
            val visible = remember(ShaderMaterials.version, value.graph, target) {
                when {
                    target == MaterialEditorTarget.VOLUME -> ShaderMaterials.inspectVolume(value.graph)?.let(graph::volumeParameterNames)
                    target == MaterialEditorTarget.DECAL && graph.hasVolume ->
                        graph.modelParameters(ShaderMaterials.inspect(value.graph), null, surfaceOnly = true)
                            .mapTo(hashSetOf()) { it.name }
                    else -> null
                }
            }
            if (graph.hasVolume && target != MaterialEditorTarget.DECAL) {
                val mode = graphText("option.volume_mode.${graph.volumeMode.key}")
                val output = if (graph.hasSurface && target != MaterialEditorTarget.VOLUME) "combined" else "volume"
                Hint("hollowengine.gui.shadergraph.material.$output".lang(mode))
            }
            val definition = if (core) graph else remember(ShaderMaterials.version, value.graph, defaults, target) {
                val parameters = ShaderMaterials.modelParameters(value.graph, defaults)
                graph.copy(properties = if (target != MaterialEditorTarget.MESH) parameters.filterNot {
                    it.name == ModelProperties.ENVIRONMENT_MAP && graph.property(it.name) == null
                } else parameters)
            }
            val effect = value.editorValues()
            val animated = LocalAnimatedFields.current
            val current = preview ?: value
            val textures = current.textures.resolveEmbeddedTextures { defaults?.textures?.get(it) }
            val shown = if (current === value && textures === value.textures) effect else current.copy(textures = textures).editorValues()
            val invalid = effect.problems(definition).keys
            val filter = query.takeUnless { value.graph.contains(it, true) }.orEmpty()
            fun change(next: Shader) = edit(value.copy(
                arguments = next.arguments, colors = next.colors, vectors = next.vectors, textures = next.editorTextures(),
            ))
            StaleMaterialTracks(effect, prefix, tracks, invalid, value)
            val groups = definition.properties.filter {
                (visible == null || it.name in visible) && it.name !in invalid && it.matches(filter)
            }.groupBy { it.group }
            for ((index, group) in groups.entries.withIndex()) key(group.key) {
                val name = group.key.ifBlank { Lang.Hollowengine.Gui.MaterialRef.PARAMETERS }
                val section = "material-group-$id-$name"
                var open by remember(id, value.graph) { mutableStateOf(index < 2) }
                CollapsibleSection(name.lang, open || filter.isNotBlank(), section, onToggle = { open = !open }) {
                    for (property in group.value) key(property.name) {
                        val key = property.name
                        if (definition.usage.invalid(key)) Hint(property.title + " • " + Lang.Hollowengine.Gui.Shadergraph.INVALID_CONDITION.lang)
                        val missing = definition.missingModelTexture(property, textures, defaults)
                        val path = effect.parameterPath(prefix, property)
                        val keyed = tracks.any { it == path || it.startsWith("$path.") } ||
                            animated?.isAnimated(path) == true ||
                            effect.vectors[key]?.indices?.any { animated?.isAnimated("$path.$it") == true } == true
                        val canReset = effect.overridesParameter(key) && (keyed || !value.hasImportedValue(key, defaults))
                        fun reset() {
                            change(effect.resetParameter(property, keyed))
                        }
                        MaterialParameterRow(
                            id, definition, property, effect, shown, prefix, tracks,
                            missing == null && definition.usage.active(key, shown.arguments), ::change,
                            reset = if (canReset) ::reset else null,
                            disabledHint = missing?.let { Lang.Hollowengine.Gui.MaterialRef.NEEDS_TEXTURE.lang(it.title) },
                        )
                    }
                }
            }
            val unused = invalid.filter { it.contains(filter, true) }
            if (unused.isNotEmpty()) UnusedParameters(id, effect, unused, filter.isNotEmpty(), ::change)
        }
        if (target == MaterialEditorTarget.VOLUME || (!core && graph?.hasSurface == false)) return@Column
        val cutoff = graph?.state?.alphaCutoff ?: defaults?.state?.alphaCutoff
        val statePath = if (prefix.isEmpty()) MaterialSpec::state.name else "$prefix.${MaterialSpec::state.name}"
        val settings = "material-state-$id"
        if (target == MaterialEditorTarget.DECAL) {
            AnimatedField(LocalAnimatedFields.current, "$statePath.${MaterialState::alphaCutoff.name}") {
                MaterialAlphaCutoff(settings, (preview ?: value).state.alphaCutoff, cutoff) {
                    edit(value.copy(state = value.state.copy(alphaCutoff = it)))
                }
            }
        } else {
            ShaderRenderSettings(settings, value.state, cutoff, preview?.state, statePath, shadows = target == MaterialEditorTarget.MESH) {
                edit(value.copy(state = it))
            }
        }
    }
}

@Composable
private fun UnusedParameters(id: String, effect: Shader, keys: List<String>, searching: Boolean, change: (Shader) -> Unit) {
    var open by remember(id) { mutableStateOf(false) }
    CollapsibleSection(
        Lang.Hollowengine.Gui.MaterialRef.UNUSED.lang, open || searching, "material-unused-$id", onToggle = { open = !open },
        trailing = { Text(keys.size.toString(), tags = listOf("material-state-count")) },
    ) {
        Hint(Lang.Hollowengine.Gui.MaterialRef.UNUSED_HINT.lang)
        for (name in keys) key(name) {
            val value = effect.source(name)?.hint()
                ?: effect.arguments[name]?.toString() ?: effect.colors[name]?.toString()
                ?: effect.vectors[name]?.joinToString().orEmpty()
            Row(tags = listOf("material-property")) {
                Column(tags = listOf("material-fields")) { Readonly(name, value) }
                InspectorIconButton(InspectorIcons.REMOVE, Lang.Hollowengine.Gui.MaterialRef.REMOVE_UNUSED.lang, "material-remove-$id-$name") {
                    change(effect.withoutParameter(name))
                }
            }
        }
    }
}
