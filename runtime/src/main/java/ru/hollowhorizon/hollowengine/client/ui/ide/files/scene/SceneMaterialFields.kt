package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.MaterialParameterMenu
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.formatValue
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect.Shader
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterPresets
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.client.ui.style.UiProps
import ru.hollowhorizon.hollowengine.client.ui.style.problems
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneStyleModifiers
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.ui.scene.UiBackground
import ru.hollowhorizon.hollowengine.common.ui.scene.UiFilter
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun Shader.overridesParameter(key: String): Boolean =
    key in arguments || key in vectors || key in colors || key in bindings || source(key) != null

internal fun Shader.withoutParameter(key: String) = copy(
    arguments = arguments - key, vectors = vectors - key, textures = textures - key,
    providers = providers - key, colors = colors - key, bindings = bindings - key,
)

internal fun Shader.withParameter(property: ShaderGraphProperty): Shader {
    val key = property.name
    val defaults = property.defaults()
    return when (property.type) {
        ShaderType.TEXTURE -> withSource(key, TextureSource.Asset(property.texture))
        ShaderType.COLOR -> copy(colors = colors + (key to Color(defaults[0], defaults[1], defaults[2], defaults[3])))
        ShaderType.FLOAT -> copy(arguments = arguments + (key to defaults.first()))
        else -> copy(vectors = vectors + (key to defaults))
    }
}

@Composable
internal fun MaterialPicker(id: UUID, name: String, backdrop: Boolean = false, change: (String) -> Unit) =
    GraphPicker(id.toString(), name, ShaderTarget.POST, backdrop, change = change)

@Composable
internal fun GraphPicker(
    id: String, name: String, target: ShaderTarget, backdrop: Boolean = false,
    compatible: (ShaderGraph) -> Boolean = { true }, change: (String) -> Unit,
) {
    val graphs = ShaderMaterials.graphs
    fun accepts(path: String, graph: ShaderGraph?) =
        graph?.target == target && compatible(graph) && (target != ShaderTarget.POST || ShaderMaterials.supportsUi(path)) &&
            (!backdrop || UiFilterPresets.supportsBackdrop(path))
    key(ShaderMaterials.version, target, backdrop) {
        AssetPathField(name, Lang.Hollowengine.Gui.SceneUi.GRAPH.lang, id = "material-$id", canOpen = true, placeholder = Lang.Hollowengine.Gui.SceneUi.GRAPH.lang,
            candidates = { graphs.filter { (path, graph) -> accepts(path, graph) }.keys.sorted() },
            exists = { accepts(it, ShaderMaterials.read(it)) },
            onChange = change,
        )
    }
}

internal fun SceneEditorState.sampledMaterialComponent(node: SceneObject, id: UUID): ComponentConfig? {
    val session = animations.session ?: return null
    val base = node.component(id) ?: return null
    return session.shownSpec(animations.componentKey(node, id), base) as? ComponentConfig
}

private fun SceneEditorState.sampledShader(node: SceneObject, id: UUID): Shader? {
    val shown = sampledMaterialComponent(node, id) ?: return null
    return when {
        shown.isType<UiBackground>() -> (SceneStyleModifiers.read(shown, UiProps.Background) as? UiPaint.Shader)?.material
        shown.isType<UiFilter>() -> shown[UiFilter::effect] as? Shader
        else -> null
    }
}

internal fun SceneEditorState.materialTracks(node: SceneObject, id: UUID, prefix: String): List<String> {
    val relativePath = PrefabOpEditor.relativePath(root, node)
    return animations.document?.animation?.properties.orEmpty().mapNotNull { track ->
        track.property.takeIf {
            track.componentId == id && track.target?.isScene != true && track.target?.path.orEmpty() == relativePath &&
                it.startsWith("$prefix.")
        }
    }
}

@Composable
internal fun MaterialFields(
    state: SceneEditorState, node: SceneObject, id: UUID, effect: Shader, prefix: String,
    filter: ComponentConfig? = null, set: (Shader) -> Unit,
) {
    if (filter == null) MaterialPicker(id, effect.name) { set(effect.copy(name = it)) }
    if (effect.name.isBlank()) return
    val graph = ShaderMaterials.read(effect.name)
    if (graph == null || graph.target != ShaderTarget.POST) {
        surfaceHint(surfaceText(if (graph == null) "missing_graph" else "wrong_graph"))
        return
    }
    if (state.animations.embedded?.previewWorldBackground == false) {
        val needsPlayer = ShaderMaterials.inspect(effect.name)?.inputs?.any { it in worldInputs } == true
        if (needsPlayer) surfaceHint(Lang.Hollowengine.Gui.SceneUi.PLAYER_VIEW_REQUIRED.lang)
    }

    val samplers = graph.properties.filter { it.type == ShaderType.TEXTURE }.map { it.name }
    val sources = filter?.get(UiFilter::surfaces).orEmpty()
    val invalid = effect.problems(graph).keys + (sources.keys - samplers.toSet())
    fun update(shader: Shader, links: Map<String, SceneAddress>) {
        if (filter == null || links == sources) set(shader)
        else state.ui.edits.change(node, id, filter.with(UiFilter::effect, shader).with(UiFilter::surfaces, links), null)
    }
    if (invalid.isNotEmpty()) {
        surfaceHint(Lang.Hollowengine.Gui.SceneUi.CHANGED.lang + " " + invalid.joinToString())
        Button(Lang.Hollowengine.Gui.SceneUi.ALIGN.lang, "material-align-$id") { update(invalid.fold(effect, Shader::withoutParameter), sources - invalid) }
    }
    val tracks = state.materialTracks(node, id, prefix)
    StaleMaterialTracks(effect, prefix, tracks, invalid)
    val sampled = state.sampledShader(node, id)?.takeIf { it.name == effect.name } ?: effect
    val (edited, available) = graph.properties.filterNot { it.name in invalid }.partition {
        effect.overridesParameter(it.name) || it.name in sources
    }
    fun active(name: String) = graph.usage.active(name, sampled.arguments, effect.bindings.keys)
    for (property in graph.properties) {
        if (graph.usage.invalid(property.name)) surfaceHint("${property.name} • " + Lang.Hollowengine.Gui.Shadergraph.INVALID_CONDITION.lang)
    }
    for (property in edited) key(property.name) {
        val name = property.name
        MaterialParameterRow(
            id.toString(), graph, property, effect, sampled, prefix, tracks, active(name), set,
            reset = {
                val path = effect.parameterPath(prefix, property)
                val keyed = tracks.any { it == path || it.startsWith("$path.") }
                update(effect.resetParameter(property, keyed), sources - name)
            },
            texture = { label, path ->
                TextureSourceField(state, node, "material-$id-$name", label, effect.source(name), sources[name],
                    EditorAssetRegistry.textureExtensions, path) { next ->
                    update(effect.withSource(name, next), sources - name)
                }
            },
        )
    }
    if (available.isNotEmpty()) MaterialParameterMenu("material-add-$id") {
        for (property in available) {
            val label = property.label.ifBlank { property.name }.lang
            val suffix = when (property.type) {
                ShaderType.TEXTURE -> property.texture.substringAfterLast('/').ifEmpty { Lang.Hollowengine.Gui.Shadergraph.TEXTURE.lang }
                ShaderType.COLOR -> Lang.Hollowengine.Gui.Shadergraph.Socket.COLOR.lang
                else -> property.defaults().joinToString(", ", transform = ::formatValue)
            }
            add(UiDropdownItem(
                label, tail = UiMenuParts.shortcut(suffix),
                searchText = "$label ${property.name} ${property.defaultLiteral()}", enabled = active(property.name),
            ) { set(effect.withParameter(property)) })
        }
    }
}
