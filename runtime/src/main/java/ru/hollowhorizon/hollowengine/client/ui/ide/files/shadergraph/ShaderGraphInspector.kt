package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphGroupColors
import ru.hollowhorizon.hollowengine.client.ui.graph.GraphSelection
import ru.hollowhorizon.hollowengine.client.ui.graph.graphEditorText
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.NumberField
import ru.hollowhorizon.hollowengine.client.utils.lang

private const val GraphIcon = "hollowengine:textures/gui/icons/files/shader.svg"
private const val RemoveIcon = "hollowengine:textures/gui/icons/remove.svg"
private const val GroupIcon = "hollowengine:textures/gui/icons/actions/group.svg"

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
    fun title(value: String) = if (document.readOnly) "$value (${graphText("read_only")})" else value
    selection.group?.let(document.graph::group)?.let { group ->
        return InspectorTarget(
            id = "shadergraph-group-${group.id}", title = title(graphEditorText("group")), subtitle = group.id,
            icon = GroupIcon, history = document.history,
        ) {
            document.graph.group(group.id)?.let { GroupFields(document, it) }
        }
    }
    val selected = selection.single?.let(document.graph::node)
    val selectedKind = selected?.let { ShaderNodeTypes.of(it.type) }
    if (selected != null && selectedKind?.id == ShaderNodeLibrary.REROUTE) {
        return InspectorTarget(
            id = "shadergraph-node-${selected.id}", title = title(graphEditorText("reroute")), subtitle = selected.id,
            icon = GraphIcon, history = document.history,
        ) {
            Hint(graphText("reroute_hint"))
        }
    }
    if (selected != null && selectedKind != null) {
        return InspectorTarget(
            id = "shadergraph-node-${selected.id}", title = title(selectedKind.title()), subtitle = selected.id, icon = GraphIcon,
            history = document.history,
        ) {
            val node = document.graph.node(selected.id)
            val kind = node?.let { ShaderNodeTypes.of(it.type) }
            if (node != null && kind != null) NodeFields(document, node, kind)
        }
    }
    return InspectorTarget(id = "shadergraph", title = title(graphText("graph")), icon = GraphIcon, history = document.history) {
        GraphFields(document, state.diagnostics)
    }
}

@Composable
private fun NodeFields(document: HollowIdeShaderGraphDocument, node: ShaderGraphNode, kind: ShaderNodeType) {
    if (kind.options.isNotEmpty()) {
        Section(graphText("options")) {
            kind.options.forEach { option ->
                if (node.type == ShaderNodeLibrary.SLANG_FILE && option.name == "file") {
                    Hint(node.slangLocation)
                    return@forEach
                }
                if (node.type == ShaderNodeLibrary.SLANG_FILE && option.name == "function") {
                    val file = node.slangFile
                    Label(optionTitle(option))
                    file?.functions?.forEach { fn ->
                        InspectorButton(fn.header) { document.edit { it.withOption(node.id, "function", file.selector(fn)) } }
                    }
                    return@forEach
                }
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
                    ShaderOptionKind.SLANG -> {
                        Label(optionTitle(option))
                        Row(tags = listOf("insp-input-row")) { SlangField(node, current, id, ::set) }
                    }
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
                        if (names.isEmpty()) Hint(graphText("no_properties")) else Pills(names, current, { it }, ::set)
                    }
                }
            }
        }
    }
    val unlinked = kind.inputs(node).filter { pin ->
        document.graph.linkInto(
            node.id, pin.name
        ) == null && pin.type.fixed != ShaderType.TEXTURE
    }
    if (unlinked.isNotEmpty()) {
        Section(graphText("inputs")) {
            unlinked.forEach { pin ->
                val expression = node.pinExpression(pin.name)
                fun change(source: String?) = document.edit { it.withPinExpression(node.id, pin.name, source) }
                if (expression != null) {
                    val insight = slangInsight(document.graph.expressionPins())
                    TextRow(pin.name, expression, id = "gn-inspector-expr-${node.id}-${pin.name}",
                        completions = insight.completions, highlighter = insight.highlighter, onChange = ::change)
                } else if (pin.fallback == null) ValueRow(document, node, pin)
                else Label("${pin.name} · ${pin.fallback.slangPreset ?: pin.fallback.name}")
                InspectorButton(graphText(if (expression == null) "pin_expression" else "pin_value")) {
                    change(if (expression == null) node.initialExpression(pin) else null)
                }
            }
        }
    }
    ToggleRow(graphText("show_preview"), kind.showsPreview(node)) { shown ->
        document.edit {
            it.withPreview(
                node.id, shown
            )
        }
    }
}

/** What a group is called, its color, and whether it is collapsed into one node. */
@Composable
private fun GroupFields(document: HollowIdeShaderGraphDocument, group: ShaderGraphGroup) {
    fun change(update: (ShaderGraphGroup) -> ShaderGraphGroup) = document.edit { it.withGroupChanged(group.id, update) }
    Section(graphEditorText("group")) {
        TextRow(graphText("group_title"), group.title, id = "gn-group-title-${group.id}") { title -> change { it.copy(title = title) } }
        Label(graphText("group_color"))
        val current = group.color.takeIf { it in GraphGroupColors.all } ?: GraphGroupColors.all.keys.first()
        Pills(GraphGroupColors.all.keys.toList(), current, { graphText("color.$it") }) { color -> change { it.copy(color = color) } }
        ToggleRow(graphEditorText("collapse_group"), group.collapsed) { collapsed -> change { it.copy(collapsed = collapsed) } }
        InspectorButton(graphEditorText("ungroup")) { document.edit { it.withoutGroup(group.id) } }
    }
}

/** One number per component of what an unlinked input holds. */
@Composable
private fun ValueRow(document: HollowIdeShaderGraphDocument, node: ShaderGraphNode, pin: ShaderPinSpec) {
    val values = node.values[pin.name]?.takeIf { it.isNotEmpty() } ?: pin.default.ifEmpty { listOf(0f) }
    val width = pin.type.fixed?.width ?: values.size.coerceIn(1, 4)
    Label(pin.name)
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
private fun GraphFields(document: HollowIdeShaderGraphDocument, problems: List<ShaderDiagnostic>) {
    val preview = document.graph.preview
    if (!document.function) Section(graphText("target")) {
        Pills(ShaderTarget.entries, document.graph.target, { graphText("target.${it.name.lowercase()}") }) { target ->
            document.edit { it.withTarget(target) }
        }
        Hint(graphText("target.${document.graph.target.name.lowercase()}.hint"))
    }
    Section(graphText("preview")) {
        when (document.graph.target) {
            ShaderTarget.SURFACE -> {
                Label(graphText("preview_mesh"))
                Pills(ShaderPreviewMesh.entries, preview.mesh, { graphText("mesh.${it.name.lowercase()}") }) { mesh ->
                    document.edit { it.withPreviewSettings(preview.copy(mesh = mesh)) }
                }
                ToggleRow(graphText("preview_rotate"), preview.rotate) { rotate ->
                    document.edit { it.withPreviewSettings(preview.copy(rotate = rotate)) }
                }
                TextureRow(graphText("preview_texture"), preview.texture, id = "gn-preview-texture") { texture ->
                    document.edit { it.withPreviewSettings(preview.copy(texture = texture)) }
                }
            }

            ShaderTarget.POST -> {
                TextRow(graphText("filter_label"), document.graph.filterLabel, id = "gn-filter-label") { name ->
                    document.edit { it.copy(filterLabel = name) }
                }
                TextureRow(graphText("preview_scene"), preview.scene, id = "gn-preview-scene") { scene ->
                    document.edit { it.withPreviewSettings(preview.copy(scene = scene)) }
                }
                TextureRow(graphText("preview_scene_depth"), preview.sceneDepth, id = "gn-preview-scene-depth") { depth ->
                    document.edit { it.withPreviewSettings(preview.copy(sceneDepth = depth)) }
                }
            }
        }
    }
    Section(graphText(if (document.function) "inputs" else "properties")) {
        document.graph.properties.forEachIndexed { index, property -> PropertyFields(document, index, property) }
        InspectorButton(graphText(if (document.function) "add_parameter" else "add_property")) {
            document.edit { it.withProperty(ShaderGraphProperty(it.freePropertyName(), ShaderType.FLOAT, listOf(0f))) }
        }
    }
    Section(graphText("problems")) {
        if (problems.isEmpty()) Hint(graphText("no_problems"))
        problems.forEach { problem -> Hint(listOfNotNull(problem.node, problemText(problem)).joinToString(": ")) }
    }
}

@Composable
private fun TextureRow(label: String, value: String, id: String, update: (String) -> Unit) {
    Label(label)
    AssetPathField(value, label, id, { it.assets(EditorAssetRegistry.dotExtensionsOf("texture")) }, onChange = update)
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
        InspectorIconButton(RemoveIcon, graphText("remove_property"), tags = listOf("insp-inline-icon", "danger")) {
            document.edit { it.withoutProperty(property.name) }
        }
    }
    Pills(ShaderType.entries, property.type, { it.slang }) { type -> change(property.copy(type = type)) }
    if (property.type == ShaderType.TEXTURE) {
        TextureRow(graphText("texture"), property.texture, id = "gn-property-texture-$index") { texture ->
            change(property.copy(texture = texture))
        }
    } else {
        Row(tags = listOf("insp-input-row")) {
            repeat(property.type.width) { component ->
                val values = property.default.ifEmpty { listOf(0f) }
                NumberField(
                    value = values.getOrElse(component) { values.last() }.toDouble(),
                    id = "insp-numbersg-property-$index-$component",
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
}

/** What a problem of the compiler says, in words. */
internal fun problemText(diagnostic: ShaderDiagnostic): String {
    val text = "hollowengine.gui.shadergraph.problem.${diagnostic.problem.name.lowercase()}".lang
    return when {
        diagnostic.reason != null -> "$text: ${expressionProblemText(diagnostic.reason, diagnostic.detail)}"
        diagnostic.problem == ShaderProblem.GLSL_ERROR || diagnostic.problem == ShaderProblem.SLANG_ERROR ->
            "$text\n${diagnostic.detail}"
        diagnostic.detail.isBlank() -> text
        else -> "$text (${diagnostic.detail})"
    }
}
