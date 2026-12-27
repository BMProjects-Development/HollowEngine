package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.graphText
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxAssetRow
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxTextureExtensions
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.writeColor
import ru.hollowhorizon.hollowengine.client.ui.inspector.AnimatedField
import ru.hollowhorizon.hollowengine.client.ui.inspector.AssetPathField
import ru.hollowhorizon.hollowengine.client.ui.inspector.LocalAnimatedFields
import ru.hollowhorizon.hollowengine.client.ui.inspector.resourceExists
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
import ru.hollowhorizon.hollowengine.common.ui.scene.TextureSource
import ru.hollowhorizon.hollowengine.common.ui.scene.UiBackground
import ru.hollowhorizon.hollowengine.common.ui.scene.UiFilter
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.util.UUID

private fun Shader.without(key: String) = copy(
    arguments = arguments - key, vectors = vectors - key, textures = textures - key,
    providers = providers - key, colors = colors - key, bindings = bindings - key,
)

private fun Shader.override(property: ShaderGraphProperty): Shader {
    val key = property.name
    val defaults = property.defaults()
    return when (property.type) {
        ShaderType.TEXTURE -> withSource(key, TextureSource.Asset(property.texture))
        ShaderType.COLOR -> copy(colors = colors + (key to Color(defaults[0], defaults[1], defaults[2], defaults[3])))
        ShaderType.FLOAT -> copy(arguments = arguments + (key to defaults.first()))
        else -> copy(vectors = vectors + (key to defaults))
    }
}

private fun Shader.parameterSegment(key: String) =
    ComponentFields.mapSegment(key, arguments[key] ?: vectors[key] ?: colors[key] ?: source(key))

@Composable
internal fun MaterialPicker(id: UUID, name: String, backdrop: Boolean = false, change: (String) -> Unit) =
    GraphPicker(id, name, ShaderTarget.POST, backdrop, change)

@Composable
internal fun GraphPicker(id: UUID, name: String, target: ShaderTarget, backdrop: Boolean = false, change: (String) -> Unit) {
    val graphs = ShaderMaterials.graphs
    fun accepts(path: String, graph: ShaderGraph?) =
        graph?.target == target && (target != ShaderTarget.POST || ShaderMaterials.supportsUi(path)) &&
            (!backdrop || UiFilterPresets.supportsBackdrop(path))
    key(ShaderMaterials.version, target, backdrop) {
        AssetPathField(name, surfaceText("graph"), id = "material-$id", canOpen = true, placeholder = surfaceText("graph"),
            candidates = { graphs.filter { (path, graph) -> accepts(path, graph) }.keys.sorted() },
            exists = { accepts(it, ShaderMaterials.read(it)) },
            onChange = change,
        )
    }
}

private fun SceneEditorState.sampledShader(node: SceneObject, id: UUID): Shader? {
    val session = animations.session ?: return null
    val base = node.component(id) ?: return null
    val shown = session.shownSpec(animations.componentKey(node, id), base) as? ComponentConfig ?: return null
    return when {
        shown.isType<MaterialInstance>() -> shown[MaterialInstance::material].editorValues()
        shown.isType<Mesh>() -> (shown[Mesh::material] as? MaterialRef.Inline)?.material?.editorValues()
        shown.isType<UiBackground>() -> (SceneStyleModifiers.read(shown, UiProps.Background) as? UiPaint.Shader)?.material
        shown.isType<UiFilter>() -> shown[UiFilter::effect] as? Shader
        else -> null
    }
}

@Composable
internal fun MaterialFields(
    state: SceneEditorState, node: SceneObject, id: UUID, effect: Shader, prefix: String,
    filter: ComponentConfig? = null, set: (Shader) -> Unit,
) {
    GraphFields(state, node, id, effect, prefix, ShaderTarget.POST, filter, set)
}

@Composable
internal fun GraphFields(
    state: SceneEditorState, node: SceneObject, id: UUID, effect: Shader, prefix: String,
    target: ShaderTarget, filter: ComponentConfig? = null, set: (Shader) -> Unit,
) {
    if (filter == null) GraphPicker(id, effect.name, target) { set(effect.copy(name = it)) }
    if (effect.name.isBlank()) return
    val definition = ShaderMaterials.read(effect.name)
    if (definition == null || definition.target != target) {
        surfaceHint(surfaceText(if (definition == null) "missing_graph" else "wrong_graph"))
        return
    }

    val graph = remember(definition) {
        if (target == ShaderTarget.SURFACE) ModelProperties.forInspector(definition) else definition
    }
    if (target == ShaderTarget.POST && state.animations.embedded?.previewWorldBackground == false) {
        val needsPlayer = ShaderMaterials.inspect(effect.name)?.inputs?.any { it in worldInputs } == true
        if (needsPlayer) surfaceHint(surfaceText("player_view_required"))
    }

    val samplers = graph.properties.filter { it.type == ShaderType.TEXTURE }.map { it.name }
    val sources = filter?.get(UiFilter::surfaces).orEmpty()
    val invalid = effect.problems(graph).keys + (sources.keys - samplers.toSet())
    fun update(shader: Shader, links: Map<String, SceneAddress>) {
        if (filter == null || links == sources) set(shader)
        else state.ui.edits.change(node, id, filter.with(UiFilter::effect, shader).with(UiFilter::surfaces, links), null)
    }
    if (invalid.isNotEmpty()) {
        surfaceHint(surfaceText("changed") + " " + invalid.joinToString())
        Button(surfaceText("align"), "material-align-$id") { update(invalid.fold(effect, Shader::without), sources - invalid) }
    }
    val relativePath = PrefabOpEditor.relativePath(state.root, node)
    val tracks = state.animations.document?.animation?.properties.orEmpty().filter {
        it.componentId == id && it.target?.isScene != true && it.target?.path.orEmpty() == relativePath &&
            it.property.startsWith("$prefix.")
    }
    val unmatched = tracks.filter {
        val field = it.property.removePrefix("$prefix.")
        if (target == ShaderTarget.SURFACE && field.startsWith("state.")) return@filter false
        (ComponentFields.read(effect, field) == null && ComponentFields.readDiscrete(effect, field) == null) || invalid.any { key ->
            val segment = effect.parameterSegment(key)
            field.substringAfter('.').substringBefore('.') == segment
        }
    }
    if (unmatched.isNotEmpty()) surfaceHint(surfaceText("stale") + " " + unmatched.joinToString { it.property })

    val sampled = state.sampledShader(node, id)?.takeIf { it.name == effect.name } ?: effect
    val typeTags = if (samplers.isEmpty()) listOf("insp-shader-type") else listOf("insp-shader-type", "with-samplers")
    for (property in graph.properties) {
        val key = property.name
        val label = property.label.ifBlank { key }.lang
        if (key in invalid) continue
        val overridden = key in effect.arguments || key in effect.vectors || effect.source(key) != null || key in effect.colors || key in sources
        val vector = effect.vectors[key]
        val segment = effect.parameterSegment(key)
        val path = when {
            property.type == ShaderType.TEXTURE -> "$prefix.textures.$segment"
            key in effect.colors -> "$prefix.colors.$segment"
            vector != null -> "$prefix.vectors.$segment"
            else -> "$prefix.arguments.$segment"
        }
        val tracked = tracks.firstOrNull { it.property == path || it.property.startsWith("$path.") }
        val active = graph.usage.active(key, sampled.arguments, effect.bindings.keys)
        if (graph.usage.invalid(key)) surfaceHint("$key • " + graphText("invalid_condition"))
        val hint = property.conditions.joinToString(" ∧ ") { "${it.property} ${it.operator.symbol} ${it.value}" }
        val outer = if (hint.isEmpty()) Modifier else Modifier.tooltipOnHover(hint)
        Column(modifier = outer, tags = listOf("material-property")) {
            Column(id = "material-property-$id-$key", modifier = if (active) Modifier else PassiveSubtree,
                tags = if (active) listOf("material-fields") else listOf("material-fields", "inactive")) fields@{
                Row(tags = listOf("insp-input-row")) {
                    Checkbox(overridden, id = "material-override-$id-$key", onCheckedChange = {
                        if (it) set(effect.override(property)) else update(effect.without(key), sources - key)
                    })
                    Text(label, tags = listOf("insp-shader-name"), modifier = Modifier.tooltipOnHover(key))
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
                if (!overridden) return@fields
                if (property.type == ShaderType.TEXTURE) {
                    if (target == ShaderTarget.SURFACE) AnimatedField(LocalAnimatedFields.current, path) {
                        VfxAssetRow(label, effect.textures[key].orEmpty(), id = "material-$id-$key",
                            candidates = { host -> host.assets(VfxTextureExtensions) },
                            exists = { TexturePresets.isPreset(it) || resourceExists(it) },
                        ) { next -> set(effect.copy(textures = effect.textures + (key to next))) }
                    } else {
                        TextureSourceField(state, node, "material-$id-$key", label, effect.source(key), sources[key],
                            VfxTextureExtensions, path) { next ->
                            update(effect.withSource(key, next), sources - key)
                        }
                    }
                }
                effect.colors[key]?.let { color ->
                    val shown = sampled.colors[key] ?: color
                    AnimatedField(LocalAnimatedFields.current, path) {
                        ColorSwatch("material-$id-$key", label, shown, showAlpha = property.type.width == 4) { next ->
                            val driven = state.animations.drivenValue(node, id, path)
                            when {
                                next == null -> set(effect.without(key))
                                driven != null -> driven.writeColor(shown, next)
                                else -> set(effect.copy(colors = effect.colors + (key to next)))
                            }
                        }
                    }
                }
                if (vector != null && vector.size in 3..4) {
                    val color = Color(vector[0], vector[1], vector[2], vector.getOrElse(3) { 1f })
                    ColorSwatch("vector-$id-$key", key, color, clearable = false, showAlpha = vector.size == 4) { next ->
                        if (next != null) {
                            val channels = listOf(next.r, next.g, next.b, next.a).take(vector.size)
                            set(effect.copy(vectors = effect.vectors + (key to channels)))
                        }
                    }
                }
                val values = if (vector == null) listOfNotNull(sampled.arguments[key] ?: effect.arguments[key])
                    else sampled.vectors[key] ?: vector
                for ((channel, value) in values.withIndex()) {
                    val field = if (vector == null) path else "$path.$channel"
                    AnimatedField(LocalAnimatedFields.current, field) {
                        NumberField(value.toDouble(), "material-$id-$field", if (vector == null) label else "XYZW"[channel].toString(),
                            step = 0.01, onGestureStart = { state.animations.focusField(node, id, field) },
                        ) {
                            val next = it.toFloat()
                            val driven = state.animations.drivenValue(node, id, field)
                            when {
                                driven?.drives(0) == true -> driven.write(mapOf(0 to next))
                                vector == null -> set(effect.copy(arguments = effect.arguments + (key to next)))
                                else -> set(effect.copy(vectors = effect.vectors + (key to vector.toMutableList().apply { set(channel, next) })))
                            }
                        }
                    }
                }
            }
        }
    }
}
