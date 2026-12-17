package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.AssetPathField
import ru.hollowhorizon.hollowengine.client.ui.render.MASK_MATERIAL
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxAssetRow
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxTextureExtensions
import ru.hollowhorizon.hollowengine.client.ui.style.UiFilterEffect.Shader
import ru.hollowhorizon.hollowengine.client.ui.style.problems
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceImages
import ru.hollowhorizon.hollowengine.common.ui.scene.UiFilter
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import java.util.UUID

private fun Shader.without(key: String) = copy(
    arguments = arguments - key, vectors = vectors - key, textures = textures - key,
    colors = colors - key, bindings = bindings - key,
)

private fun Shader.override(property: ShaderGraphProperty): Shader {
    val key = property.name
    val defaults = property.defaults()
    return when (property.type) {
        ShaderType.TEXTURE -> copy(textures = textures + (key to property.texture))
        ShaderType.FLOAT -> copy(arguments = arguments + (key to defaults.first()))
        else -> copy(vectors = vectors + (key to defaults))
    }
}

@Composable
internal fun MaterialPicker(id: UUID, name: String, backdrop: Boolean = false, change: (String) -> Unit) {
    val graphs = ShaderMaterials.graphs
    fun accepts(path: String, graph: ShaderGraph?) =
        graph?.target == ShaderTarget.POST && !(backdrop && path == MASK_MATERIAL)
    key(ShaderMaterials.version, backdrop) {
        AssetPathField(name, surfaceText("graph"), id = "material-$id", canOpen = true, placeholder = surfaceText("graph"),
            candidates = { graphs.filter { (path, graph) -> accepts(path, graph) }.keys.sorted() },
            exists = { accepts(it, ShaderMaterials.read(it)) },
            onChange = change,
        )
    }
}

@Composable
internal fun MaterialFields(
    state: SceneEditorState, node: SceneObject, id: UUID, effect: Shader, prefix: String,
    filter: UiFilter? = null, set: (Shader) -> Unit,
) {
    if (filter == null) MaterialPicker(id, effect.name) { set(effect.copy(name = it)) }
    if (effect.name.isBlank()) return
    val graph = ShaderMaterials.read(effect.name)
    if (graph == null || graph.target != ShaderTarget.POST) {
        surfaceHint(surfaceText(if (graph == null) "missing_graph" else "wrong_graph"))
        return
    }

    val samplers = graph.properties.filter { it.type == ShaderType.TEXTURE }.map { it.name }
    val sources = filter?.surfaces.orEmpty()
    val invalid = effect.problems(graph).keys + (sources.keys - samplers.toSet())
    fun update(shader: Shader, links: Map<String, SceneAddress>) {
        if (filter == null || links == sources) set(shader)
        else state.ui.edits.change(node, id, filter.edited {
            this.effect = shader
            surfaces = links
        }, null)
    }
    if (invalid.isNotEmpty()) {
        surfaceHint(surfaceText("changed") + " " + invalid.joinToString())
        Button(surfaceText("align"), "material-align-$id") { update(invalid.fold(effect, Shader::without), sources - invalid) }
    }
    val relativePath = PrefabOpEditor.relativePath(state.root, node)
    val tracks = state.animations.document?.animation?.properties.orEmpty().filter {
        it.componentId == id && it.target?.path.orEmpty() == relativePath &&
            it.property.startsWith("$prefix.")
    }
    val unmatched = tracks.filter {
        val field = it.property.removePrefix("$prefix.")
        ComponentFields.read(effect, field) == null || invalid.any { key ->
            val segment = ComponentFields.mapSegment(key, effect.arguments[key] ?: effect.vectors[key])
            field.substringAfter('.').substringBefore('.') == segment
        }
    }
    if (unmatched.isNotEmpty()) surfaceHint(surfaceText("stale") + " " + unmatched.joinToString { it.property })

    val typeTags = if (samplers.isEmpty()) listOf("insp-shader-type") else listOf("insp-shader-type", "with-samplers")
    for (property in graph.properties) {
        val key = property.name
        if (key in invalid) continue
        val overridden = key in effect.arguments || key in effect.vectors || key in effect.textures || key in effect.colors || key in sources
        val vector = effect.vectors[key]
        val segment = ComponentFields.mapSegment(key, vector ?: effect.arguments[key])
        val path = if (vector == null) "$prefix.arguments.$segment" else "$prefix.vectors.$segment"
        val tracked = tracks.firstOrNull { it.property == path || it.property.startsWith("$path.") }
        Row(tags = listOf("insp-input-row")) {
            Checkbox(overridden, id = "material-override-$id-$key", onCheckedChange = {
                if (it) set(effect.override(property)) else update(effect.without(key), sources - key)
            })
            Text("$key:", tags = listOf("insp-shader-name"), modifier = Modifier.tooltipOnHover(key))
            Text(property.type.glsl, tags = typeTags, modifier = Modifier.tooltipOnHover(property.type.glsl))
            if (!overridden) {
                val value = when (property.type) {
                    ShaderType.TEXTURE -> property.texture.substringAfterLast('/')
                    else -> property.defaults().joinToString(", ") { it.toString().removeSuffix(".0") }
                }
                Text(value, tags = listOf("insp-shader-value"), modifier = Modifier.tooltipOnHover(property.defaultLiteral()))
            } else Box(tags = listOf("insp-shader-value"))
            if (tracked != null) IconButton("hollowengine:textures/gui/icons/timeline/filter.svg", key, "track-$id-$key") {
                state.animations.focusField(node, id, tracked.property)
            }
        }
        if (!overridden) continue
        if (filter != null && property.type == ShaderType.TEXTURE) {
            SamplerSource(state.root, node, "source-$id-$key", sources[key]) { address ->
                if (address != null) update(effect, sources + (key to address))
                else update(if (key in effect.textures) effect else effect.override(property), sources - key)
            }
        }
        if (key !in sources) effect.textures[key]?.let { texture ->
            VfxAssetRow(key, texture, VfxTextureExtensions, id = "material-$id-$key") {
                set(effect.copy(textures = effect.textures + (key to it)))
            }
        }
        effect.colors[key]?.let { color ->
            ColorSwatch("material-$id-$key", key, color, showAlpha = property.type.width == 4) {
                set(if (it == null) effect.without(key) else effect.copy(colors = effect.colors + (key to it)))
            }
        }
        if (vector != null && vector.size in 3..4) {
            val color = UiColor(vector[0], vector[1], vector[2], vector.getOrElse(3) { 1f })
            ColorSwatch("vector-$id-$key", key, color, clearable = false, showAlpha = vector.size == 4) { next ->
                if (next != null) {
                    val channels = listOf(next.red, next.green, next.blue, next.alpha).take(vector.size)
                    set(effect.copy(vectors = effect.vectors + (key to channels)))
                }
            }
        }
        val values = vector ?: listOfNotNull(effect.arguments[key])
        for ((channel, value) in values.withIndex()) {
            val field = if (vector == null) path else "$path.$channel"
            NumberField(value.toDouble(), "material-$id-$field", if (vector == null) key else "XYZW"[channel].toString(),
                step = 0.01, onGestureStart = { state.animations.focusField(node, id, field) },
            ) {
                val next = it.toFloat()
                if (vector == null) set(effect.copy(arguments = effect.arguments + (key to next)))
                else set(effect.copy(vectors = effect.vectors + (key to vector.toMutableList().apply { set(channel, next) })))
            }
        }
    }
}

internal fun SceneObject.samplerSources(root: SceneObject): List<SceneAddress> = buildList {
    fun visit(candidate: SceneObject) {
        if (candidate.componentOfType<UiSurface>(true) != null) {
            val address = targetAddressOf(candidate)
            if (SurfaceImages.cycle(this@samplerSources, listOf(address)) == null) add(address)
        }
        candidate.children.forEach(::visit)
    }
    visit(root)
}

@Composable
private fun SamplerSource(
    root: SceneObject, node: SceneObject, id: String, selected: SceneAddress?, select: (SceneAddress?) -> Unit,
) {
    var open by remember(id) { mutableStateOf(false) }
    val texture = surfaceText("texture")
    fun SceneAddress.label() = path.joinToString("/").ifBlank { root.name }
    val items = if (!open) emptyList() else buildList {
        add(UiDropdownItem(texture, mark = UiMenuParts.radio(selected == null)) { select(null) })
        for (address in node.samplerSources(root)) {
            add(UiDropdownItem(address.label(), mark = UiMenuParts.radio(address == selected)) { select(address) })
        }
    }
    UiDropdown(id, selected?.label() ?: texture, open, { open = it }, items)
}
