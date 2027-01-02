package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOverlay
import ru.hollowhorizon.hollowengine.client.ui.ide.IdeInspectorHost
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeShaderGraphDocument
import ru.hollowhorizon.hollowengine.client.ui.inspector.AssetCreateContext
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.generated.Lang

internal data class ShaderCallContext(val owner: String, val hints: Map<String, List<ShaderSocket>>)

internal fun openShaderCall(
    document: HollowIdeShaderGraphDocument, node: ShaderGraphNode, types: ShaderGraphTypes,
): Boolean {
    val reference = node.options["path"]?.takeIf(String::isNotBlank) ?: return false
    val path = EditorAssetRegistry.resolveIdePath(reference) ?: return IdeInspectorHost.openAsset(reference)
    if (path == document.path) return false
    val incoming = document.graph.callHints(node, types)
    return HollowIdeOverlay.openPath(path) { file ->
        val called = file.document as? HollowIdeShaderGraphDocument ?: return@openPath
        val state = called.editorState { ShaderGraphEditorState() }
        state.context = ShaderCallContext(document.path, incoming)
    }
}

internal fun ShaderGraphNode.withCallee(path: String, graph: ShaderGraph): ShaderGraphNode {
    val call = ShaderNodeLibrary.call(path, graph)
    return copy(fields = call.fields, results = call.results, options = call.options)
}

/** Callers keep their saved pins until a manual sync. Unedited values follow the callee immediately. */
internal fun ShaderGraphNode.withCurrentDefaults(
    lookup: (String) -> ShaderGraph? = ShaderMaterials::read,
): ShaderGraphNode {
    if (type != ShaderNodeLibrary.FUNCTION_CALL) return this
    val path = options["path"] ?: return this
    val graph = lookup(path)?.takeIf { it.target != ShaderTarget.POST } ?: return this
    val current = ShaderNodeLibrary.call(path, graph).fields.associateBy { it.name }
    val refreshed = fields.map { pin -> current[pin.name]?.takeIf { it.type == pin.type } ?: pin }
    return if (refreshed == fields) this else copy(fields = refreshed)
}

/** External connections keep their keys and fan-out when a subgraph is replaced with one call. */
internal class ExtractedFunction(
    val function: ShaderGraph,
    private val source: ShaderGraph,
    private val outer: ShaderGraph,
    private val callId: String,
    private val x: Float,
    private val y: Float,
) {
    fun replace(path: String): ShaderGraph = outer.withNode(
        ShaderNodeLibrary.call(path, function).copy(id = callId, x = x, y = y)
    )

    fun publish(document: HollowIdeShaderGraphDocument): ShaderGraphNode? {
        if (document.graph !== source || document.readOnly) return null
        val type = EditorAssetRegistry.findCreatable(listOf(ShaderTarget.FUNCTION.extension)) ?: return null
        val target = EditorAssetRegistry.nextAvailablePath(type, document.path)
        val location = EditorAssetRegistry.pathToReference(target) ?: return null
        val context = AssetCreateContext(document.path, EditorAssetRegistry.pathToReference(document.path), target, location)
        val bytes = ShaderGraphFormat.write(function).encodeToByteArray()
        if (!HollowIdeOverlay.openOrCreate(target) { bytes }) {
            HollowNotifications.error(Lang.Hollowengine.Gui.Shadergraph.Call.CREATE_FAILED.lang)
            return null
        }
        type.onCreated(context, bytes)
        document.edit { replace(location) }
        HollowIdeOverlay.localProjectFiles().firstOrNull { it.document === document }?.let {
            it.markDirty()
            it.save()
        }
        return document.graph.node(callId)
    }
}

private val ShaderGraphLink.origin get() = from to output

/** Only a closed selection can become a call. A path leaving it and re-entering would create a cycle. */
internal fun ShaderGraph.extractFunction(selection: Set<String>, types: ShaderGraphTypes): ExtractedFunction? {
    val moved = nodes.filter { node ->
        node.id in selection && node.type != ShaderNodeLibrary.PROPERTY &&
            node.type != ShaderNodeLibrary.FUNCTION_INPUT && ShaderNodeTypes.of(node)?.master == null
    }
    if (moved.isEmpty()) return null
    val ids = moved.mapTo(hashSetOf()) { it.id }
    val entering = links.filter { it.from !in ids && it.to in ids }.distinctBy { it.origin }
    val leaving = links.filter { it.from in ids && it.to !in ids }.distinctBy { it.origin }
    if (leaving.isEmpty() || entering.any { start -> leaving.any { end -> dependsOn(start.from, end.from) } }) return null
    fun boundary(pins: List<ShaderGraphLink>): Map<Pair<String, String>, ShaderSocket>? {
        val fields = linkedMapOf<Pair<String, String>, ShaderSocket>()
        for (link in pins) {
            val type = types.output(link.from, link.output) ?: return null
            if (type.isShading) return null
            val origin = node(link.from) ?: return null
            val name = when {
                origin.type == ShaderNodeLibrary.PROPERTY -> origin.options["property"] ?: link.output
                link.output == "Out" -> link.input
                else -> link.output
            }
            val key = fields.values.toList().freeKey(name)
            fields[link.origin] = ShaderSocket(key, type, fields = types.bundle(link.from, link.output))
        }
        return fields
    }
    val inputs = boundary(entering) ?: return null
    val outputs = boundary(leaving) ?: return null
    val left = moved.minOf { it.x }
    val right = moved.maxOf { it.x }
    val top = moved.minOf { it.y }
    val callId = freeNodeId(ShaderNodeLibrary.FUNCTION_CALL)
    val part = ShaderGraph(target = ShaderTarget.FUNCTION, nodes = moved)
    val input = ShaderGraphNode(
        part.freeNodeId(ShaderNodeLibrary.FUNCTION_INPUT), ShaderNodeLibrary.FUNCTION_INPUT,
        left - 1.4f * ShaderNodeLayout.WIDTH, top, fields = inputs.values.toList()
    )
    val output = ShaderGraphNode(
        part.freeNodeId(ShaderNodeLibrary.FUNCTION_OUTPUT), ShaderNodeLibrary.FUNCTION_OUTPUT,
        right + 1.4f * ShaderNodeLayout.WIDTH, top, fields = outputs.values.toList()
    )
    val innerLinks = links.filter { it.to in ids }.map { link ->
        if (link.from in ids) link else link.copy(from = input.id, output = inputs.getValue(link.origin).name)
    } + leaving.map { it.copy(to = output.id, input = outputs.getValue(it.origin).name) }
    val outerLinks = links.filter { it.to !in ids }.map { link ->
        if (link.from !in ids) link else link.copy(from = callId, output = outputs.getValue(link.origin).name)
    } + entering.map { it.copy(to = callId, input = inputs.getValue(it.origin).name) }
    val (innerGroups, outerGroups) = groups.partition { ids.containsAll(it.nodes) }
    val function = part.copy(nodes = listOf(input) + moved + output, links = innerLinks, groups = innerGroups)
    val caller = copy(
        nodes = nodes.filterNot { it.id in ids }, links = outerLinks,
        groups = outerGroups.map { group ->
            val kept = group.nodes - ids
            group.copy(nodes = if (group.nodes.containsAll(ids)) kept + callId else kept)
        }
    )
    return ExtractedFunction(function, this, caller, callId, left, top)
}
