package ru.hollowhorizon.hollowengine.addons.narrative.ide.graph

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Assets
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Lang
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryGraph
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryFieldForm
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryGraphEdits.withGroupChanged
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryNode
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryNodeGroup
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryPoint
import ru.hollowhorizon.hollowengine.addons.narrative.ide.*
import ru.hollowhorizon.hollowengine.addons.narrative.story.TypeOperators
import ru.hollowhorizon.hollowengine.addons.narrative.story.importedStories
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.graph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.HollowIdeFilePreview
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.HollowIdePreviewContext
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.HollowIdePreviewCrumb
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.HollowIdePreviewError
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.HollowIdeViewMode
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.generated.Assets as CoreAssets
import ru.hollowhorizon.hollowengine.generated.Lang as CoreLang

private const val CanvasId = "story-graph"
private const val StoryGraphStylesheet = Assets.HollowengineNarrative.Ui.Styles.STORY_GRAPH_ID
private const val BackIcon = CoreAssets.Hollowengine.Textures.Gui.Icons.Graph.BACK_ID
private const val ColumnStep = 340f
private const val RowStep = 170f
private const val RemoveIcon = CoreAssets.Hollowengine.Textures.Gui.Icons.REMOVE_ID
private const val AddIcon = CoreAssets.Hollowengine.Textures.Gui.Icons.ADD_ID

/** The `.story` file as nodes and the links between them. */
internal val StoryGraphFilePreview = HollowIdeFilePreview(
    id = "story-graph",
    defaultMode = HollowIdeViewMode.PREVIEW,
    icon = CoreAssets.Hollowengine.Textures.Gui.Icons.Files.STORY_ID,
    title = Lang.Hollowengine.Gui.Ide.Story.GRAPH,
    matcher = { it.endsWith(".story", ignoreCase = true) },
) { StoryGraphPreview(it) }

internal class StoryGraphState : StoryEditorState() {
    /** The view and selection of the story and of each function, kept apart: going inside one leaves the rest as it was. */
    private val editors = HashMap<String?, GraphEditorState>()

    val editor: GraphEditorState get() = editors.getOrPut(scope) { GraphEditorState() }

    /** How big the canvas is, for bringing a node to its middle. */
    var canvas = UiRect.Zero

    /** Where a drag has taken nodes, until it ends and writes that to the file. */
    var moved by mutableStateOf(emptyMap<String, StoryPoint>())

    /** The node to select and bring into sight once the editor shows the graph it is in. */
    var reveal by mutableStateOf<String?>(null)
}

@Composable
internal fun StoryGraphPreview(context: HollowIdePreviewContext) {
    val state = context.state { StoryGraphState() }
    state.context = context
    val parsed = state.model.read(context.text)
    val root = parsed.getOrNull() ?: return HollowIdePreviewError(parsed.exceptionOrNull())
    val scope = state.scope.takeIf { root.scope(it) != null }
    SideEffect { if (state.scope != scope) state.scope = scope }
    val graph = root.scope(scope) ?: root
    val controller = remember(state, scope) { GraphEditorController(CanvasId, state.editor) }
    val arranged = remember(graph) { arrange(graph) }
    if (context.file.isRemote) {
        val imports = remember(root) { root.importedStories() }
        LaunchedEffect(context.file, imports, context.file.projectRevision) {
            state.projectFunctions = if (imports.isEmpty()) StoryProjectFunctions.Empty
            else StoryProjectFunctions.read(context.file, imports)
        }
    }
    val functions = state.functions
    val ownChecks = remember(root, functions) { StoryChecks.all(root, functions) }
    val analysis = StoryInsight.analysis(state, root)
    SideEffect { state.settle(analysis.revision) }
    val checks = ownChecks + analysis.checks
    val problems = remember(checks) { checks.filter { it.node != null }.groupBy { it.node!! } }
    state.clips = rememberStoryClips(graph)
    val boxes = remember(graph, analysis, state.clips, state.openSections, TypeOperators.revision) { StoryGraphBoxes(graph, state) }
    val model = StoryGraphEditorModel(state, graph, boxes, arranged + state.moved) { controller.select(it) }
    controller.model = model

    val owners = remember(root) { root.owners() }
    PublishStoryProblems(context, root.flattened(), checks) { node ->
        state.scope = owners[node]?.id
        state.reveal = node
    }
    SideEffect {
        val node = state.reveal ?: return@SideEffect
        val rect = model.all[node]?.rect ?: return@SideEffect
        state.reveal = null
        controller.select(GraphSelection.of(node))
        state.editor.view.centerOn(rect.centerX, rect.centerY, state.canvas.width, state.canvas.height)
    }
    PublishStoryCrumbs(context, state, root.functions.firstOrNull { it.id == scope })

    PublishStorySelection(context, state, model)

    Box(
        tags = listOf("ide-file-panel", "story-editor-root"),
        modifier = Modifier.size(100.percent, 100.percent).style(InspectorStylesheet).style(StoryEditorStylesheet)
            .style(GraphNodesStylesheet).style(StoryGraphStylesheet).focusScope().onPlaced { state.canvas = it },
    ) {
        GraphEditorCanvas(controller, Modifier.size(100.percent, 100.percent)) {
            GraphFrameHeaders(controller)
            model.boxes.values.forEach { box ->
                key(box.node.id) {
                    // A node out of sight keeps its key: one taken out of the list makes Compose move every node after it.
                    if (box.node.id in controller.shown) {
                        StoryNodeView(controller, boxes, state, box, problems[box.node.id])
                    }
                }
            }
            model.scene.cards.forEach { card ->
                key("card-${card.id}") {
                    GraphGroupCard(
                        controller, card,
                        pinName = { it.name },
                        ownerName = { model.all[it.node]?.title ?: it.node },
                        pinTags = { listOf(model.typeOf(it).tag()) },
                    )
                }
            }
        }
        if (scope != null) ScopeBack(state)
        state.codeField?.let { StoryCodeDialog(state, it) }
        state.colorField?.let { StoryColorDialog(state, it) }
        state.slotField?.let { StorySlotDialog(state, it) }
    }
}

/** The button in the corner of a function's body that leads back out to the story. */
@Composable
private fun ScopeBack(state: StoryGraphState) {
    Box(
        id = "st-scope-back",
        tags = listOf("st-scope-back"),
        modifier = Modifier.position(8.px, 8.px).input(hoverable = true, clickable = true)
            .tooltipOnHover(Lang.Hollowengine.Gui.Ide.Story.Function.BACK.lang).onPress { event ->
                if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) state.scope = null
                event.consume()
            },
    ) {
        Image(BackIcon, tags = listOf("st-scope-back-icon"))
    }
}

/** Tells the status bar which function the editor is inside of; its first step leads back out to the story. */
@Composable
private fun PublishStoryCrumbs(context: HollowIdePreviewContext, state: StoryGraphState, function: StoryNode.Function?) {
    SideEffect {
        context.publishCrumbs(
            if (function == null) emptyList() else listOf(
                HollowIdePreviewCrumb(Lang.Hollowengine.Gui.Ide.Story.STORY.lang, StoryNodeKind.START.icon) { state.scope = null },
                HollowIdePreviewCrumb(function.name, StoryNodeKind.FUNCTION.icon),
            ),
        )
    }
    DisposableEffect(context) { onDispose { context.publishCrumbs(emptyList()) } }
}

/** Keeps the inspector on what is selected; apart from the graph, which a click has no need to make anew. */
@Composable
private fun PublishStorySelection(
    context: HollowIdePreviewContext,
    state: StoryGraphState,
    model: StoryGraphEditorModel,
) {
    val selection = state.editor.selection
    val selected = selection.single?.takeIf { selection.group == null && it in model.all }
    SideEffect {
        if (state.selected?.node != selected) state.selected = selected?.let { StorySelection(it) }
    }
    PublishInspector(source = "story-graph:${context.file.path}", key = selection.group to selected) {
        selection.group?.let { groupInspector(state, it) } ?: storyInspector(
            state,
            selected?.let { StorySelection(it) })
    }
}

/** A node on the canvas with a row per thing it holds, each edited in place. */
@Composable
private fun StoryNodeView(
    controller: GraphEditorController,
    boxes: StoryGraphBoxes,
    state: StoryGraphState,
    box: StoryNodeBox,
    problems: List<StoryCheck>?,
) {
    val node = box.node
    val reorders = remember(node.id) { StorySignaturePart.entries.associateWith { StoryReorder() } }
    if (node is StoryNode.Reroute) {
        val output = box.pins.first { it.output }
        return GraphRerouteView(controller, node.id, box.rect, output, listOf(boxes.typeOf(output).tag()))
    }
    val problem = problems?.map { it.message }?.distinct()?.joinToString("\n")
    val warning = problems?.all { it.warning } == true
    GraphNodeFrame(
        controller, node.id, box.rect,
        listOfNotNull(
            "gn-node",
            box.tag,
            "collapsed".takeIf { box.collapsed },
            (if (warning) "warning" else "error").takeIf { problem != null }),
    ) {
        val open = state.functionInside(node)?.let { target ->
            GraphNodeOpen(Lang.Hollowengine.Gui.Ide.Story.Function.ENTER.lang) { state.scope = target }
        }
        GraphNodeHeader(node.id, box.title, box.icon, box.width, box.collapsed, problem, box.color, warning, open) {
            state.change { copy(collapsed = if (node.id in collapsed) collapsed - node.id else collapsed + node.id) }
        }
        if (!box.collapsed) {
            box.bands.forEach { band -> SectionBand(box, band) }
            box.rows.filterNot { it.hidden }.forEach { row ->
                key(row.reorder?.let { "${it.part.key}-${it.index}" } ?: "row-${row.top}") {
                    StoryRowView(controller, state, box, row, row.reorder?.let { reorders[it.part] })
                }
            }
        }
        box.shownPins.forEach { pin ->
            GraphPinView(
                controller, pin, box.x, box.y, boxes.isLinked(pin), listOf(boxes.typeOf(pin).tag()), boxes.tooltip(pin),
                Color.fromArgb(boxes.typeOf(pin).color),
            )
        }
    }
}

@Composable
private fun StoryRowView(
    controller: GraphEditorController,
    state: StoryGraphState,
    box: StoryNodeBox,
    row: StoryNodeRow,
    reorder: StoryReorder?,
) {
    row.section?.let { return SectionRowView(box, row, it) }
    val readOnly = state.context?.readOnly == true
    val rowModifier = row.reorder?.let { Modifier.rowPlace(box, row).reorderOffset(reorder!!, it.index, row.height) }
        ?: Modifier.rowPlace(box, row)
    Row(
        id = row.reorder?.let { "st-reorder-row-${box.node.id}-${it.part.key}-${it.index}" },
        tags = listOf("gn-node-row"),
        modifier = rowModifier.alignItems(vertical = UiAlign.CENTER),
    ) {
        row.reorder?.let { item ->
            StoryReorderHandle(
                "st-reorder-${box.node.id}-${item.part.key}-${item.index}", item.index, item.count,
                row.height, controller.view.zoom, reorder!!, !readOnly, "gn-node-${box.node.id}", item.move,
            )
        }
        val field = row.field
        val insight = field?.let { fieldInsight(state, box.node.id, it) }
        val problems =
            field?.let { (listOfNotNull(it.problem) + insight!!.diagnostics.map { found -> found.message }).distinct() }
                .orEmpty()
        val problem = problems.takeIf { it.isNotEmpty() }?.joinToString("\n")
        val wrong =
            field?.problem != null || insight?.diagnostics?.any { it.severity == UiTextDiagnosticSeverity.ERROR } == true
        row.nameField?.let { name ->
            TextField(
                value = name.value,
                onChange = name.write,
                readOnly = readOnly,
                id = "st-field-${box.node.id}-${name.key}",
                tags = listOf("gn-field"),
                modifier = Modifier.size(0.px, 20.px).grow(1f).graphField(controller, box.node.id),
            )
        }
        val labelTags = listOfNotNull(
            "gn-pin-label",
            "output".takeIf { row.input == null && field == null },
            "optional".takeIf { row.optional },
        )
        val scrubs = field?.form is StoryFieldForm.Numeric && !readOnly
        if (row.label != null && field == null && row.input == null) Box(modifier = Modifier.size(0.px, 1.px).grow(1f))
        if (!scrubs) row.label?.let { Text(it, tags = labelTags) }
        row.hint?.let { FieldHelp(it) }
        if (field != null) FieldWithAsset(row, field) {
            StoryInputField(
                "st-field-${box.node.id}-${field.key}",
                field,
                insight!!,
                readOnly,
                problem,
                wrong,
                StoryFieldLook.GRAPH,
                label = row.label.takeIf { scrubs },
                labelTags = labelTags,
                linesHeight = row.height - 6f,
                modifier = Modifier.graphField(controller, box.node.id),
            )
        }
        val own = "${box.node.id}-${field?.key}"
        if (field != null && field.picks.isNotEmpty()) PicksButton(controller, own, field)
        if (field != null && field.color) ColorButton(state, own, field)
        field?.registry?.let { RegistryButton(own, it, field) }
        if (field != null && field.slot) SlotButton(state, own, field)
        if (field != null && field.code) CodeEditorButton(
            state,
            box.node.id,
            row.label ?: field.placeholder,
            field
        )
        row.onRemove?.let { remove ->
            Image(
                RemoveIcon,
                id = "st-remove-${box.node.id}-${row.top}",
                tags = listOf("st-row-button"),
                modifier = Modifier.input(hoverable = true, clickable = true).onPress { event ->
                    if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT && !readOnly) remove()
                    event.consume()
                },
            )
        }
        row.onAdd?.let { add ->
            Row(
                id = "st-add-${box.node.id}",
                tags = listOf("st-row-add"),
                modifier = Modifier.input(hoverable = true, clickable = true).alignItems(vertical = UiAlign.CENTER)
                    .onPress { event ->
                        if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT && !readOnly) add()
                        event.consume()
                    },
            ) {
                Image(AddIcon, tags = listOf("st-row-button"))
                Text(row.addLabel ?: Lang.Hollowengine.Gui.Ide.Story.Choice.ADD.lang, tags = listOf("gn-pin-hint"))
            }
        }
    }
}

/** A heading that folds the rows under it: a click anywhere on it shows or hides them. */
@Composable
private fun SectionRowView(box: StoryNodeBox, row: StoryNodeRow, section: StoryRowSection) {
    Row(
        id = "st-section-${box.node.id}-${row.top}",
        tags = listOf("gn-node-row", "st-section"),
        modifier = Modifier.rowPlace(box, row).alignItems(vertical = UiAlign.CENTER)
            .input(hoverable = true, clickable = true).onPress { event ->
                if (event.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) section.toggle()
                event.consume()
            },
    ) {
        DisclosureArrow(section.open)
        Text(row.label.orEmpty(), tags = listOf("gn-pin-label", "st-section-title"))
    }
}

/** The card of a section of pins, behind its heading and rows. */
@Composable
private fun SectionBand(box: StoryNodeBox, band: StoryRowBand) {
    val inset = SECTION_BAND + band.depth * SECTION_INDENT
    Box(
        tags = listOfNotNull("st-band", "nested".takeIf { band.depth > 0 }),
        modifier = Modifier.position(inset.px, band.top.px)
            .size((box.width - inset - SECTION_BAND).px, (band.bottom - band.top).px).inputTransparent(),
    )
}

/**
 * Where [row] of [box] sits: across the node, and inside a section on a band set in from its edges, its content
 * indented by how deep the section is.
 */
private fun Modifier.rowPlace(box: StoryNodeBox, row: StoryNodeRow): Modifier {
    if (row.depth == 0 && row.section == null) {
        return position(0.px, row.top.px).size(box.width.px, row.height.px).padding(GraphNodeMetrics.INSET.px, 0.px)
    }
    val shift = SECTION_BAND + (row.depth - if (row.section != null) 0 else 1).coerceAtLeast(0) * SECTION_INDENT
    val inset = GraphNodeMetrics.INSET - SECTION_BAND + if (row.section == null) SECTION_INDENT else 0f
    return position(shift.px, row.top.px).size((box.width - shift - SECTION_BAND).px, row.height.px)
        .padding(inset.px, 0.px, (GraphNodeMetrics.INSET - SECTION_BAND).px, 0.px)
}

/** How far the band of a section is set in from the edges of its node. */
private const val SECTION_BAND = 4f

/** How far the rows of a section are indented per level. */
private const val SECTION_INDENT = 8f

/** What the text field of [field] of the node [owner] offers, by what it holds. */
internal fun fieldInsight(state: StoryEditorState, owner: String, field: StoryRowField): UiCodeInsight {
    val analyzed = StoryInsight.field(state, StoryFieldKey(owner, field.key), field.value, field.form == StoryFieldForm.Template)
    return when {
        field.code -> field.completions?.let { own -> analyzed.copy(completions = own + analyzed.completions) } ?: analyzed
        field.typeName -> StoryInsight.type(state)
        field.completions != null -> UiCodeInsight(completions = field.completions)
        else -> UiCodeInsight(diagnostics = analyzed.diagnostics.map { it.copy(start = 0, end = 0) })
    }
}

/** What the field of a form's own completes, and then the Kotlin [other] completes. */
private operator fun UiCompletionContributor.plus(other: UiCompletionContributor?): UiCompletionContributor {
    if (other == null) return this
    val own = this
    return object : UiCompletionContributor {
        override fun complete(context: UiCompletionContext) = own.complete(context) + other.complete(context)

        override val triggerCharacters get() = other.triggerCharacters
    }
}

/** [content], the field of [field], with the button that picks a file for it when it names one. */
@Composable
private fun FieldWithAsset(row: StoryNodeRow, field: StoryRowField, content: @Composable () -> Unit) {
    content()
    if (field.assets.isNotEmpty()) {
        AssetPickerButton(row.label.orEmpty(), field.value, { it.assets(field.assets) }, field.write)
    }
}

/** The inspector of a group: what it is called and how it looks. */
private fun groupInspector(state: StoryEditorState, id: String): InspectorTarget? {
    val group = state.read()?.groups?.firstOrNull { it.id == id } ?: return null
    return InspectorTarget(
        id = "story-group-$id",
        title = CoreLang.Hollowengine.Gui.Graph.Editor.GROUP.lang,
        subtitle = group.id,
        history = state.context?.history
    ) {
        state.read()?.groups?.firstOrNull { it.id == id }?.let { GroupFields(state, it) }
    }
}

@Composable
private fun GroupFields(state: StoryEditorState, group: StoryNodeGroup) {
    fun change(update: (StoryNodeGroup) -> StoryNodeGroup) =
        state.change(mergeKey = "group/${group.id}") { withGroupChanged(group.id, update) }
    Section(CoreLang.Hollowengine.Gui.Graph.Editor.GROUP.lang) {
        TextRow(Lang.Hollowengine.Gui.Ide.Story.Group.TITLE.lang, group.title, id = "st-group-title-${group.id}") { title ->
            change {
                it.copy(
                    title = title
                )
            }
        }
        Label(Lang.Hollowengine.Gui.Ide.Story.Group.COLOR.lang)
        val current = group.color.takeIf { it in GraphGroupColors.all } ?: GraphGroupColors.all.keys.first()
        Pills(
            GraphGroupColors.all.keys.toList(),
            current,
            { storyLang("color.$it") }) { color -> change { it.copy(color = color) } }
        ToggleRow(
            CoreLang.Hollowengine.Gui.Graph.Editor.COLLAPSE_GROUP.lang,
            group.collapsed
        ) { collapsed -> change { it.copy(collapsed = collapsed) } }
    }
}

/** Every node with its place: as the file says, or by how far flow is from where it starts for those without one. */
private fun arrange(graph: StoryGraph): Map<String, StoryPoint> {
    val depth = HashMap<String, Int>()
    val queue = ArrayDeque(graph.nodes.filter { it is StoryNode.Start || it is StoryNode.Parameters }.map { it.id to 0 })
    while (queue.isNotEmpty()) {
        val (id, at) = queue.removeFirst()
        if (id in depth) continue
        depth[id] = at
        graph.index.flowOut(id).forEach { queue += it to at + 1 }
    }
    val rows = HashMap<Int, Int>()
    return graph.nodes.associate { node ->
        val column = depth[node.id] ?: 0
        val row = rows.merge(column, 1, Int::plus)!! - 1
        node.id to (graph.layout[node.id] ?: StoryPoint(column * ColumnStep, row * RowStep))
    }
}
