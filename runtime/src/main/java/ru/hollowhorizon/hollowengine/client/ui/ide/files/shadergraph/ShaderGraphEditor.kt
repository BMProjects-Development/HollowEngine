package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import androidx.compose.runtime.*
import com.mojang.blaze3d.systems.RenderSystem
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.graph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOpenFile
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.inspector.PublishInspector
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.utils.lang
import kotlin.time.Duration.Companion.milliseconds

private const val AutoSaveDelayMillis = 900L

/**
 * Editor of material file: nodes with pins on a canvas, links drawn from pin to pin, and
 * what each node computes drawn right on it.
 */
@Composable
internal fun ShaderGraphEditor(file: HollowIdeOpenFile) {
    val document = file.document as HollowIdeShaderGraphDocument
    val state = remember(document) { document.editorState { ShaderGraphEditorState() } }
    val controller = remember(document) { GraphEditorController(ShaderGraphCanvasId, state.editor) }
    val scope = rememberCoroutineScope()
    var previewError by remember(document, ShaderNodeTypes.revision) { mutableStateOf<ShaderDiagnostic?>(null) }
    val previews = remember(document, ShaderNodeTypes.revision) {
        ShaderGraphPreviews { error -> scope.launch { previewError = error } }
    }
    DisposableEffect(previews) { onDispose { RenderSystem.recordRenderCall(previews::release) } }

    LaunchedEffect(document, document.revision) {
        file.updateDirty(document.isModified)
        if (!document.isModified) return@LaunchedEffect
        delay(AutoSaveDelayMillis.milliseconds)
        if (document.isModified) file.save()
    }

    val localPreview = state.localVolumePreview.takeIf { document.readOnly }
    val graph = if (localPreview == null) document.graph else remember(document, document.revision, localPreview) {
        document.graph.withPreviewSettings(document.graph.preview.copy(volume = localPreview))
    }
    val hints = state.context?.hints.orEmpty()
    val catalog = if (graph.functionPaths.isEmpty()) null else ShaderMaterials.version
    val code = remember(document, document.previewRevision, ShaderNodeTypes.revision, catalog, hints, localPreview) {
        ShaderGraphCompiler.inspect(graph, hints)
    }
    val diagnostics = code.diagnostics + listOfNotNull(previewError)
    val problems = diagnostics.filter { it.node != null }.groupBy { it.node!! }

    // A group taken apart, from the inspector or by undo, leaves its nodes selected on their own.
    val selection = state.editor.selection.let { current ->
        if (current.group != null && graph.group(current.group) == null) current.copy(group = null) else current
    }
    SideEffect {
        state.diagnostics = diagnostics
        state.types = code.types
        if (state.editor.selection != selection) state.editor.selection = selection
    }
    PublishInspector(source = "shadergraph-${file.path}", key = selection) {
        shaderGraphInspectorTarget(document, selection, state)
    }

    val all = LinkedHashMap<String, ShaderNodeBox>()
    graph.nodes.forEach { node ->
        val current = node.withCurrentDefaults()
        val shown = if (document.readOnly && node.id in state.localFolds) current.copy(collapsed = !current.collapsed) else current
        ShaderNodeTypes.of(shown)?.let { all[node.id] = ShaderNodeLayout.of(graph, shown, it, code.types, !document.readOnly) }
    }
    val scene = ShaderGraphScene.of(graph, all)
    SideEffect {
        val visible = buildSet {
            for ((id, box) in scene.boxes) if (box.preview > 0f) add(id)
        }
        previews.show(graph, code, hints, visible)
    }
    val model = ShaderGraphEditorModel(document, code, scene) { controller.select(it) }
    controller.model = model
    val canvas = controller.canvas
    LaunchedEffect(controller, canvas.width, canvas.height) {
        controller.frameGraph(onResize = true)
    }

    val actions = object : ShaderNodeActions {
        override fun toggleCollapsed(node: String) {
            if (document.readOnly) {
                state.localFolds = if (node in state.localFolds) state.localFolds - node else state.localFolds + node
                return
            }
            val collapsed = document.graph.node(node)?.collapsed ?: return
            document.edit { it.withCollapsed(node, !collapsed) }
        }

        override fun setValue(node: String, pin: String, values: List<Float>) =
            document.edit { it.withValue(node, pin, values) }

        override fun overrideInput(node: String, pin: ShaderPinSpec, enabled: Boolean) =
            document.edit { it.withOverride(node, pin, enabled) }

        override fun setOption(node: String, option: String, value: String) =
            document.edit { it.withOption(node, option, value) }

        override fun openMenu(screenX: Float, screenY: Float, items: List<UiDropdownItem>) {
            controller.menu = GraphMenu(screenX, screenY, items)
        }

        override fun beginGesture() = document.beginGesture()
        override fun endGesture() = document.endGesture()
    }

    fun dropped(item: UiDragItem): String? {
        val source = item.payload as? HollowIdeFileDrag ?: return null
        if (document.readOnly || file.isRemote || source.isDirectory || !source.path.startsWith("assets/")) return null
        val name = ShaderMaterials.locationOf(source.path)
        if (name == ShaderMaterials.locationOf(file.path)) return null
        return when (ShaderTarget.fromPath(name)) {
            ShaderTarget.FUNCTION -> name
            ShaderTarget.SURFACE -> name.takeUnless { graph.target == ShaderTarget.POST }
            else -> null
        }
    }

    Box(
        modifier = Modifier.size(100.percent, 100.percent).style(GraphNodesStylesheet).focusScope()
            .dropTarget(
                id = "gn-drop-${file.id}",
                accepts = { dropped(it) != null },
                onDrop = { item, x, y ->
                    val name = dropped(item) ?: return@dropTarget false
                    model.addCall(name, controller.view.toGraphX(x - controller.canvas.x), controller.view.toGraphY(y - controller.canvas.y))
                },
            )
            .drawBehind(key = previews) { drawGl { previews.render() } },
    ) {
        GraphEditorCanvas(controller, Modifier.size(100.percent, 100.percent)) {
            ShaderGraphSceneView(graph, model, controller, code.types, problems, previews, actions)
        }
    }
}

internal fun graphText(name: String): String = "hollowengine.gui.shadergraph.$name".lang
