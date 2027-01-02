package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphGroupColors
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphSelection
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.NumberField
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private const val GraphIcon = Assets.Hollowengine.Textures.Gui.Icons.Files.SHADER_ID
private const val RemoveIcon = Assets.Hollowengine.Textures.Gui.Icons.REMOVE_ID
private const val GroupIcon = Assets.Hollowengine.Textures.Gui.Icons.Actions.GROUP_ID

/**
 * What the inspector shows for [selection]: the one node selected, or the graph with its properties,
 * preview and problems. The inspector keeps a target for as long as its id stays the same, so what it
 * shows is read from the document and from [state] as it draws, not taken when the target is made.
 */
internal fun shaderGraphInspectorTarget(
    document: HollowIdeShaderGraphDocument,
    selection: GraphSelection,
    state: ShaderGraphEditorState,
): InspectorTarget {
    fun title(value: String) = if (document.readOnly) "$value (${Lang.Hollowengine.Gui.Shadergraph.READ_ONLY.lang})" else value
    selection.group?.let(document.graph::group)?.let { group ->
        return InspectorTarget(
            id = "shadergraph-group-${group.id}", title = title(Lang.Hollowengine.Gui.Graph.Editor.GROUP.lang), subtitle = group.id,
            icon = GroupIcon, history = document.history,
        ) {
            document.graph.group(group.id)?.let {
                if (document.readOnly) Readonly(Lang.Hollowengine.Gui.Shadergraph.GROUP_TITLE.lang, it.title) else GroupFields(document, it)
            }
        }
    }
    val selected = selection.single?.let(document.graph::node)
    val selectedKind = selected?.let { ShaderNodeTypes.of(it) }
    if (selected != null && selectedKind?.id == ShaderNodeLibrary.REROUTE) {
        return InspectorTarget(
            id = "shadergraph-node-${selected.id}", title = title(Lang.Hollowengine.Gui.Graph.Editor.REROUTE.lang), subtitle = selected.id,
            icon = GraphIcon, history = document.history,
        ) {
            Hint(Lang.Hollowengine.Gui.Shadergraph.REROUTE_HINT.lang)
        }
    }
    if (selected != null && selectedKind != null) {
        return InspectorTarget(
            id = "shadergraph-node-${selected.id}", title = title(selected.title()), subtitle = selected.id, icon = GraphIcon,
            history = document.history,
        ) {
            val node = document.graph.node(selected.id)
            val kind = node?.let { ShaderNodeTypes.of(it.withCurrentDefaults()) }
            if (node != null && kind != null) {
                val issues = state.diagnostics.filter { it.node == node.id }
                if (issues.isNotEmpty()) Section(Lang.Hollowengine.Gui.Shadergraph.PROBLEMS.lang) {
                    issues.forEach { Hint(problemText(it)) }
                }
                if (document.readOnly) ReadOnlyNode(document, node, kind, state.types)
                else NodeFields(document, node, kind, state.types)
                if (kind.id == ShaderNodeLibrary.MATERIAL_OUTPUT) PreviewOutput(document, state)
            }
        }
    }
    return InspectorTarget(id = "shadergraph", title = title(graphText("target.${document.target.name.lowercase()}")), icon = GraphIcon, history = document.history) {
        state.context?.let { context ->
            Section(Lang.Hollowengine.Gui.Shadergraph.Call.CONTEXT.lang) {
                InspectorButton(context.owner.substringAfterLast('/'), id = "gn-caller") {
                    HollowIdeOverlay.openPath(context.owner)
                }
                InspectorButton(Lang.Hollowengine.Gui.Shadergraph.Call.CLEAR.lang, id = "gn-caller-clear") { state.context = null }
            }
        }
        PreviewOutput(document, state)
        if (document.readOnly) ReadOnlyGraph(document.graph) else GraphFields(document)
        Section(Lang.Hollowengine.Gui.Shadergraph.PROBLEMS.lang) {
            if (state.diagnostics.isEmpty()) Hint(Lang.Hollowengine.Gui.Shadergraph.NO_PROBLEMS.lang)
            state.diagnostics.forEach { problem -> Hint(listOfNotNull(problem.node, problemText(problem)).joinToString(": ")) }
        }
    }
}

@Composable
private fun NodeFields(
    document: HollowIdeShaderGraphDocument, node: ShaderGraphNode, kind: ShaderNodeType, types: ShaderGraphTypes?,
) {
    SocketInspector(document, node, types)
    if (kind.options.isNotEmpty()) {
        Section(Lang.Hollowengine.Gui.Shadergraph.OPTIONS.lang) {
            kind.options.forEach { option ->
                val current = node.options[option.name] ?: option.default
                fun set(value: String) = document.edit { it.withOption(node.id, option.name, value) }
                val id = "gn-inspector-option-${node.id}-${option.name}"
                when (option.kind) {
                    ShaderOptionKind.CHOICE -> {
                        Label(optionTitle(option))
                        Pills(option.values, current, { optionValueTitle(option, it) }, ::set)
                    }

                    ShaderOptionKind.TOGGLE -> ToggleRow(optionTitle(option), current == "true") { set(it.toString()) }
                    ShaderOptionKind.TEXT -> TextRow(optionTitle(option), current, id = id, onChange = ::set)
                    ShaderOptionKind.EXPRESSION -> TextRow(
                        optionTitle(option),
                        current,
                        id = id,
                        completions = ShaderExpressionEditing.completions,
                        highlighter = ShaderExpressionEditing.highlighter,
                        diagnostics = ShaderExpressionEditing.diagnostics(current),
                        onChange = ::set,
                    )

                    ShaderOptionKind.PROPERTY -> {
                        Label(optionTitle(option))
                        val names = document.graph.properties.map { it.name }
                        if (names.isEmpty()) Hint(Lang.Hollowengine.Gui.Shadergraph.NO_PROPERTIES.lang) else Pills(names, current,
                            { key -> document.graph.property(key)?.displayName() ?: key }, ::set)
                    }
                }
            }
        }
    }
    if (node.type == ShaderNodeLibrary.PROPERTY) {
        val index = document.graph.properties.indexOfFirst { it.name == node.options["property"] }
        if (index >= 0) Section(Lang.Hollowengine.Gui.Shadergraph.PROPERTIES.lang) {
            PropertyFields(document, index, document.graph.properties[index])
        }
    }
    if (node.type == ShaderNodeLibrary.PRINCIPLED_VOLUME && node.volumeMode == VolumeMode.SHELL) {
        Hint(Lang.Hollowengine.Gui.Shadergraph.Volume.SHELL_HINT.lang)
    }
    val overrides = kind.category == ShaderNodeCategory.SHADING || node.type == ShaderNodeLibrary.FUNCTION_CALL
    val (linked, free) = kind.inputs(node).partition { document.graph.linkInto(node.id, it.name) != null }
    val editable = free.filter { it.fallback == null && it.type.fixed?.width != 0 }
    if (editable.isNotEmpty() || overrides && linked.isNotEmpty()) {
        Section(Lang.Hollowengine.Gui.Shadergraph.INPUTS.lang) {
            if (overrides) {
                for (pin in linked) {
                    val edge = document.graph.linkInto(node.id, pin.name) ?: continue
                    val source = document.graph.node(edge.from) ?: continue
                    Readonly(node.pinLabel(pin.name, false), source.title() + " · " + source.pinLabel(edge.output, true))
                }
                val (changed, available) = editable.partition { it.name in node.values }
                for (pin in changed) Row(tags = listOf("material-property")) {
                    Column(tags = listOf("material-fields")) { ValueRow(document, node, pin) }
                    MaterialReset("gn-reset-field-${node.id}-${pin.name}") {
                        document.edit { it.withOverride(node.id, pin, false) }
                    }
                }
                if (available.isNotEmpty()) MaterialParameterMenu("gn-add-override-${node.id}") {
                    val inherited = document.graph.inheritedPins(node, kind, types)
                    for (pin in available) {
                        val name = node.pinLabel(pin.name, false)
                        val source = if (pin.name in inherited) Lang.Hollowengine.Gui.Shadergraph.Socket.INHERITED.lang
                            else displayValue(pin.default, pin.type.fixed?.width ?: pin.default.size)
                        add(UiDropdownItem(name, tail = UiMenuParts.shortcut(source), searchText = "$name ${pin.name}") {
                            document.edit { it.withOverride(node.id, pin, true) }
                        })
                    }
                }
            } else for (pin in editable) ValueRow(document, node, pin)
        }
    }
    if (node.canPreview(kind)) ToggleRow(Lang.Hollowengine.Gui.Shadergraph.SHOW_PREVIEW.lang, kind.showsPreview(node)) { shown ->
        document.edit { it.withPreview(node.id, shown) }
    }
}

/** What a group is called, its color, and whether it is collapsed into one node. */
@Composable
private fun GroupFields(document: HollowIdeShaderGraphDocument, group: ShaderGraphGroup) {
    fun change(update: (ShaderGraphGroup) -> ShaderGraphGroup) = document.edit { it.withGroupChanged(group.id, update) }
    Section(Lang.Hollowengine.Gui.Graph.Editor.GROUP.lang) {
        TextRow(Lang.Hollowengine.Gui.Shadergraph.GROUP_TITLE.lang, group.title, id = "gn-group-title-${group.id}") { title -> change { it.copy(title = title) } }
        Label(Lang.Hollowengine.Gui.Shadergraph.GROUP_COLOR.lang)
        val current = group.color.takeIf { it in GraphGroupColors.all } ?: GraphGroupColors.all.keys.first()
        Pills(GraphGroupColors.all.keys.toList(), current, { graphText("color.$it") }) { color -> change { it.copy(color = color) } }
        ToggleRow(Lang.Hollowengine.Gui.Graph.Editor.COLLAPSE_GROUP.lang, group.collapsed) { collapsed -> change { it.copy(collapsed = collapsed) } }
        InspectorButton(Lang.Hollowengine.Gui.Graph.Editor.UNGROUP.lang) { document.edit { it.withoutGroup(group.id) } }
    }
}

/** One number per component of what an unlinked input holds. */
@Composable
private fun ValueRow(
    document: HollowIdeShaderGraphDocument, node: ShaderGraphNode, pin: ShaderPinSpec,
) {
    val values = node.values[pin.name]?.takeIf { it.isNotEmpty() } ?: pin.default.ifEmpty { listOf(0f) }
    val width = pin.type.fixed?.width ?: values.size.coerceIn(1, 4)
    val label = node.pinLabel(pin.name, false)
    if (pin.color && width >= 3) {
        GraphColorField("sg-value-${node.id}-${pin.name}", label, values, width) { next ->
            document.edit { it.withValue(node.id, pin.name, next) }
        }
        return
    }
    Label(label)
    Row(tags = listOf("insp-input-row")) {
        repeat(width) { component ->
            NumberField(
                value = values.getOrElse(component) { values.last() }.toDouble(),
                id = "insp-numbersg-value-${node.id}-${pin.name}-$component",
                modifier = Modifier.size(0.px).grow(1f),
            ) { typed ->
                val next = (0 until width).map { values.getOrElse(it) { values.last() } }.toMutableList()
                next[component] = typed.toFloat()
                document.edit { it.withValue(node.id, pin.name, next) }
            }
        }
    }
}

@Composable
private fun PreviewOutput(document: HollowIdeShaderGraphDocument, state: ShaderGraphEditorState) {
    val graph = document.graph
    if (!graph.hasVolume || !graph.hasSurface) return
    val current = state.localVolumePreview ?: graph.preview.volume
    Section(Lang.Hollowengine.Gui.Shadergraph.PREVIEW_OUTPUT.lang) {
        Pills(listOf(false, true), current, { graphText(if (it) "pin.volume" else "pin.surface") }) { volume ->
            if (document.readOnly) state.localVolumePreview = volume
            else document.edit { it.withPreviewSettings(it.preview.copy(volume = volume)) }
        }
    }
}

@Composable
private fun GraphFields(document: HollowIdeShaderGraphDocument) {
    val preview = document.graph.preview
    if (document.graph.hasSurface) ShaderRenderSettings("gn-render", document.graph.state) { next ->
        document.edit { it.copy(state = next) }
    }
    Section(Lang.Hollowengine.Gui.Shadergraph.PREVIEW.lang) {
        when (document.graph.target) {
            ShaderTarget.SURFACE, ShaderTarget.FUNCTION -> {
                Label(Lang.Hollowengine.Gui.Shadergraph.PREVIEW_MESH.lang)
                Pills(ShaderPreviewMesh.entries, preview.mesh, { graphText("mesh.${it.name.lowercase()}") }) { mesh ->
                    document.edit { it.withPreviewSettings(preview.copy(mesh = mesh)) }
                }
                ToggleRow(Lang.Hollowengine.Gui.Shadergraph.PREVIEW_ROTATE.lang, preview.rotate) { rotate ->
                    document.edit { it.withPreviewSettings(preview.copy(rotate = rotate)) }
                }
                TextureRow(Lang.Hollowengine.Gui.Shadergraph.PREVIEW_TEXTURE.lang, preview.texture, id = "gn-preview-texture", presets = true) { texture ->
                    document.edit { it.withPreviewSettings(preview.copy(texture = texture)) }
                }
            }

            ShaderTarget.POST -> {
                TextRow(Lang.Hollowengine.Gui.Shadergraph.FILTER_LABEL.lang, document.graph.filterLabel, id = "gn-filter-label") { name ->
                    document.edit { it.copy(filterLabel = name) }
                }
                TextureRow(Lang.Hollowengine.Gui.Shadergraph.PREVIEW_SCENE.lang, preview.scene, id = "gn-preview-scene") { scene ->
                    document.edit { it.withPreviewSettings(preview.copy(scene = scene)) }
                }
                TextureRow(Lang.Hollowengine.Gui.Shadergraph.PREVIEW_SCENE_DEPTH.lang, preview.sceneDepth, id = "gn-preview-scene-depth") { depth ->
                    document.edit { it.withPreviewSettings(preview.copy(sceneDepth = depth)) }
                }
            }
        }
    }
    if (document.target != ShaderTarget.FUNCTION) Section(Lang.Hollowengine.Gui.Shadergraph.PROPERTIES.lang) {
        document.graph.properties.forEachIndexed { index, property -> PropertyFields(document, index, property) }
        InspectorButton(Lang.Hollowengine.Gui.Shadergraph.ADD_PROPERTY.lang, id = "gn-property-add") {
            document.edit { it.withProperty(ShaderGraphProperty(it.freePropertyName(), ShaderType.FLOAT, listOf(0f))) }
        }
    }
}

@Composable
private fun TextureRow(label: String, value: String, id: String, presets: Boolean = false, update: (String) -> Unit) {
    Label(label)
    AssetPathField(value, label, id, { it.assets(EditorAssetRegistry.textureExtensions) },
        exists = textureValidator(value, presets), onChange = update)
}

/**
 * The fields of one property. They are named after its place in the list rather than after the
 * property, so renaming it keeps the field being typed in.
 */
@Composable
private fun PropertyFields(document: HollowIdeShaderGraphDocument, index: Int, property: ShaderGraphProperty) {
    fun change(next: ShaderGraphProperty) = document.edit { it.withPropertyChanged(property.name, next) }
    Row(tags = listOf("insp-input-row")) {
        Row(modifier = Modifier.size(0.px).grow(1f)) {
            NameRow("", property.name, id = "gn-property-$index") { name -> change(property.copy(name = name)) }
        }
        InspectorIconButton(RemoveIcon, Lang.Hollowengine.Gui.Shadergraph.REMOVE_PROPERTY.lang, "gn-property-remove-$index", tags = listOf("insp-inline-icon", "danger")) {
            document.edit { it.withoutProperty(property.name) }
        }
    }
    TextRow(Lang.Hollowengine.Gui.Shadergraph.Socket.LABEL.lang, property.label, id = "gn-label-$index") { change(property.copy(label = it)) }
    PillFlow {
        for (type in ShaderType.propertyTypes) {
            Pill(type.title(), type == property.type, id = "gn-property-$index-${type.name}") {
                if (type != property.type) {
                    val defaults = if (type == ShaderType.COLOR) {
                        List(4) { channel -> property.default.getOrNull(channel) ?: if (channel == 3) 1f else 0f }
                    } else property.default
                    val numeric = type.isVector && type != ShaderType.COLOR
                    change(property.copy(
                        type = type, default = defaults,
                        min = property.min.takeIf { numeric }, max = property.max.takeIf { numeric },
                        step = property.step.takeIf { numeric },
                    ))
                }
            }
        }
    }
    if (property.type == ShaderType.TEXTURE) {
        TextureRow(Lang.Hollowengine.Gui.Shadergraph.TEXTURE.lang, property.texture, id = "gn-property-texture-$index",
            presets = document.target == ShaderTarget.SURFACE) { texture ->
            change(property.copy(texture = texture))
        }
    } else if (property.type == ShaderType.COLOR) {
        GraphColorField("gn-property-$index", Lang.Hollowengine.Gui.Shadergraph.Socket.DEFAULT.lang, property.default, 4) {
            change(property.copy(default = it))
        }
    } else {
        Row(tags = listOf("insp-input-row")) {
            repeat(property.type.width) { component ->
                val values = property.default.ifEmpty { listOf(0f) }
                NumberField(
                    value = values.getOrElse(component) { values.last() }.toDouble(),
                    id = "insp-numbersg-property-$index-$component",
                    min = property.min?.toDouble() ?: Double.NEGATIVE_INFINITY,
                    max = property.max?.toDouble() ?: Double.POSITIVE_INFINITY,
                    step = property.step?.toDouble(),
                    slider = property.type == ShaderType.FLOAT,
                    modifier = Modifier.size(0.px).grow(1f),
                ) { typed ->
                    val next =
                        (0 until property.type.width).map { values.getOrElse(it) { values.last() } }.toMutableList()
                    next[component] = typed.toFloat()
                    change(property.copy(default = next))
                }
            }
        }
    }
    PropertyPresentation(index, property, ::change)
    ShaderConditionFields(document.graph, index, property, ::change)
}

@Composable
internal fun GraphColorField(
    id: String, label: String?, values: List<Float>, width: Int, update: (List<Float>) -> Unit,
) {
    fun channel(index: Int) = values.getOrElse(index) { values.lastOrNull() ?: 0f }
    val color = Color(channel(0), channel(1), channel(2), if (width == 4) channel(3) else 1f)
    InspectorColorSwatch(id, label, color, showAlpha = width == 4, showChannels = true) { next ->
        if (next != null) update(listOf(next.r, next.g, next.b, next.a).take(width))
    }
}

/** What a problem of the compiler says, in words. */
internal fun problemText(diagnostic: ShaderDiagnostic): String {
    val text = "hollowengine.gui.shadergraph.problem.${diagnostic.problem.name.lowercase()}".lang
    return when {
        diagnostic.reason != null -> "$text: ${expressionProblemText(diagnostic.reason, diagnostic.detail)}"
        diagnostic.problem == ShaderProblem.GLSL_ERROR -> "$text\n${diagnostic.detail}"
        diagnostic.detail.isBlank() -> text
        else -> "$text (${diagnostic.detail})"
    }
}
