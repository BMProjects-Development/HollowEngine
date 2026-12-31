package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.BASE_SURFACE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.COMBINE_BUNDLE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.FUNCTION_CALL
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.FUNCTION_INPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.JOIN_BUNDLE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.MATERIAL_OUTPUT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.PROPERTY
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.REROUTE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.SEPARATE_BUNDLE

/** Samplers declared by child materials stay private to the graph that calls them. */
internal class NestedSamplers(root: ShaderGraph) {
    private val reserved = root.properties.mapTo(hashSetOf()) { it.name }
    private val textures = linkedMapOf<String, ShaderGraphProperty>()
    private var next = 0

    fun sample(path: String) = GraphValue(ShaderType.TEXTURE) { stage ->
        val sampler = textures.getOrPut(path) {
            var key: String
            do {
                key = "NestedTexture${next++}"
            } while (key in reserved)
            ShaderGraphProperty(key, ShaderType.TEXTURE, texture = path)
        }
        stage.properties += sampler.name
        propertyUniform(sampler.name)
    }

    fun properties() = textures.values
}

/** Resolves one call site. Only the call stack is shared between invocations of the same function. */
internal class GraphResolution(
    source: ShaderGraph,
    private val lookup: (String) -> ShaderGraph?,
    private val hints: Map<String, List<ShaderSocket>>,
    private val arguments: Map<String, GraphValue> = emptyMap(),
    private val path: List<String> = emptyList(),
    private val prefix: String = "",
    private val caller: String? = null,
    private val target: ShaderTarget = source.target,
    val diagnostics: MutableList<ShaderDiagnostic> = arrayListOf(),
    private val nestedSamplers: NestedSamplers = NestedSamplers(source),
    callerTint: Boolean = false,
    private val pruneCalls: Boolean = false,
) {
    private val graph = source.withMaterialOutput()
    private val displayTint = if (graph.target == ShaderTarget.FUNCTION) callerTint
        else graph.shadingNode?.options?.get("color_space") == "srgb"
    private val nodes = graph.nodes.associateBy { it.id }
    private val kinds = graph.nodes.associate { it.id to ShaderNodeTypes.of(it) }
    private val index = graph.nodes.withIndex().associate { it.value.id to it.index }
    private val links = graph.links.associateBy { it.to to it.input }
    private val dependencies = graph.links.groupBy { it.to }
    private val outputs = linkedMapOf<Pair<String, String>, GraphValue>()
    private val inputs = linkedMapOf<Pair<String, String>, GraphValue>()
    private val consumers = graph.links.mapTo(hashSetOf()) { it.from to it.output }
    val master = graph.nodes.firstOrNull { kinds[it.id]?.master?.target == graph.target }
    val order: List<ShaderGraphNode>

    init {
        val ids = mutableSetOf<String>()
        for (node in graph.nodes) {
            val kind = kinds[node.id]
            if (!ids.add(node.id)) report(ShaderProblem.INVALID_SIGNATURE, node, node.id)
            if (kind == null) report(ShaderProblem.UNKNOWN_NODE, node, node.type)
            if (node !== master && kind?.master != null) report(ShaderProblem.SECOND_OUTPUT_NODE, node)
            kind?.problem(node)?.let { report(it.problem, node, it.detail, it.reason) }
            if (node.type == MATERIAL_OUTPUT && node.fields.any { it.name == "Surface" || it.name == SurfaceOutputs.VERTEX_OFFSET }) {
                report(ShaderProblem.DUPLICATE_FIELD, node, "Material output")
            }
            for (sockets in listOf(node.fields, node.results)) {
                val keys = mutableSetOf<String>()
                for (socket in sockets) {
                    if (socket.name.isBlank() || !keys.add(socket.name)) report(ShaderProblem.DUPLICATE_FIELD, node, socket.name)
                    if (socket.type.isShading) report(ShaderProblem.INVALID_SIGNATURE, node, socket.name)
                }
            }
        }
        if (master == null) report(ShaderProblem.NO_OUTPUT_NODE)
        if (graph.target == ShaderTarget.FUNCTION && (graph.nodes.count { it.type == FUNCTION_INPUT } > 1 || graph.properties.isNotEmpty())) {
            report(ShaderProblem.INVALID_SIGNATURE, master, "Function inputs")
        }
        if (graph.properties.any { it.type !in ShaderType.propertyTypes } ||
            graph.properties.distinctBy { it.name }.size != graph.properties.size) report(ShaderProblem.INVALID_SIGNATURE, master, "Properties")
        for (link in graph.links) {
            val from = nodes[link.from]
            val to = nodes[link.to]
            if (from == null) report(ShaderProblem.MISSING_NODE, to, link.from)
            if (to == null) report(ShaderProblem.MISSING_NODE, from, link.to)
            val source = kinds[link.from]
            val destination = kinds[link.to]
            if (source != null && source.output(link.output) == null) report(ShaderProblem.UNKNOWN_PIN, from, link.output)
            if (destination != null && to != null && destination.input(to, link.input) == null) {
                report(ShaderProblem.UNKNOWN_PIN, to, link.input)
            }
            if (links[link.to to link.input] !== link) report(ShaderProblem.DUPLICATE_FIELD, to, link.input)
        }
        order = sorted()
        order.forEach(::resolve)
    }

    private fun report(problem: ShaderProblem, node: ShaderGraphNode? = null, detail: String = "", reason: String? = null) {
        val message = if (path.isEmpty()) detail else (path + listOfNotNull(node?.id, detail.takeIf { it.isNotEmpty() })).joinToString(" -> ")
        diagnostics += ShaderDiagnostic(problem, caller ?: node?.id, message, reason)
    }

    private fun sorted(): List<ShaderGraphNode> {
        val result = linkedSetOf<String>()
        val visiting = linkedSetOf<String>()
        val cyclic = hashSetOf<String>()
        fun visit(id: String) {
            if (id in result || kinds[id] == null) return
            if (!visiting.add(id)) {
                cyclic += visiting.dropWhile { it != id }
                return
            }
            dependencies[id]?.forEach { visit(it.from) }
            visiting.remove(id)
            result += id
        }
        nodes.keys.forEach(::visit)
        cyclic.forEach { report(ShaderProblem.CYCLE, nodes[it]) }
        return result.filterNot { it in cyclic }.mapNotNull(nodes::get)
    }

    fun types() = ShaderGraphTypes(outputs, inputs)

    fun properties(vertex: GraphStage, fragment: GraphStage): List<ShaderGraphProperty> =
        (graph.properties + nestedSamplers.properties()).filter { it.name in vertex.properties || it.name in fragment.properties }

    fun kind(node: ShaderGraphNode) = checkNotNull(kinds[node.id])
    fun value(node: ShaderGraphNode, output: String) = outputs[node.id to output]
    fun input(node: ShaderGraphNode, name: String) = inputs[node.id to name]
    private fun linked(node: ShaderGraphNode, name: String) = links.containsKey(node.id to name)
    fun authored(node: ShaderGraphNode, name: String) = linked(node, name) || name in node.values

    fun results(): Map<String, GraphValue> {
        val node = master ?: return emptyMap()
        if (node.type == MATERIAL_OUTPUT) {
            val surface = input(node, "Surface")?.takeIf { it.shading != null }
            return buildMap {
                for ((name, value) in surface?.fields.orEmpty()) put(surfaceOutputKey(name), value)
                // Displacement also defines the boundary of a mesh with only volume shading.
                val offset = SurfaceOutputs.VERTEX_OFFSET
                if (surface != null || authored(node, offset)) input(node, offset)?.let { put(offset, it) }
            }
        }
        return kind(node).inputs(node).mapNotNull { pin -> input(node, pin.name)?.let { pin.name to it } }.toMap()
    }

    private fun converted(source: GraphValue, type: ShaderType, node: ShaderGraphNode, name: String): GraphValue? {
        if (source.type == type) return source
        if (!type.isVector || !source.type.isVector) {
            report(ShaderProblem.TYPE_MISMATCH, node, "$name (${source.type} → $type)")
            return null
        }
        return GraphValue(type) { checkNotNull(coerce(source.code(it), source.type, type)) }
    }

    private fun fallback(node: ShaderGraphNode, name: String, type: ShaderType, default: List<Float>): GraphValue =
        when (type) {
            ShaderType.TEXTURE -> GraphValue.engine(ShaderInput.MAIN_TEXTURE, caller ?: node.id)
            ShaderType.BUNDLE, ShaderType.BSDF, ShaderType.VOLUME -> GraphValue(type)
            else -> GraphValue.literal(type, default) { stage ->
                if (caller == null) stage.preview?.read(node.id, name, type) else null
            }
        }

    private fun functionDefault(field: ShaderSocket, fields: List<ShaderSocket>, open: Boolean = true): GraphValue {
        if (field.type.isShading) return GraphValue(field.type)
        if (field.type == ShaderType.BUNDLE) {
            val values = fields.associate { it.name to functionDefault(it, it.fields, open) }
            return GraphValue.bundle(values, open = open, labels = fields.labels())
        }
        if (field.type == ShaderType.TEXTURE) return GraphValue.engine(ShaderInput.MAIN_TEXTURE, "input")
        return GraphValue.literal(field.type, field.default)
    }

    private fun List<ShaderSocket>.labels() = filter { it.label.isNotBlank() }.associate { it.name to it.label }

    private fun resolve(node: ShaderGraphNode) {
        val kind = kind(node)
        val pins = kind.codeInputs(node)
        val sources = pins.associate { pin ->
            val link = links[node.id to pin.name]
            val source = link?.takeIf { kind.input(node, pin.name) != null }?.let { outputs[it.from to it.output] }
            pin.name to source
        }
        fun inferred(pin: ShaderPinSpec) = sources[pin.name]?.type ?: pin.fallback?.type ?: pin.type.fixed
            ?: ShaderType.ofWidth((node.values[pin.name] ?: pin.default).size.coerceIn(1, 4))
        val dynamic = ShaderType.ofWidth(pins.filter { it.type == ShaderPinType.DYNAMIC }
            .maxOfOrNull { inferred(it).width.coerceAtLeast(1) } ?: 1)
        val args = pins.associate { pin ->
            val type = pin.type.fixed ?: when (pin.type) {
                ShaderPinType.ANY -> inferred(pin).takeIf { it.isVector } ?: pin.fallback?.type ?: ShaderType.FLOAT
                ShaderPinType.PASS -> inferred(pin)
                else -> dynamic
            }
            val source = sources[pin.name]
            val value = source?.let { converted(it, type, node, pin.name) }
                ?: pin.fallback?.let { GraphValue.engine(it, caller ?: node.id, displayTint) }
                ?: fallback(node, pin.name, type, node.values[pin.name] ?: pin.default)
            inputs[node.id to pin.name] = value
            pin.name to value
        }
        val result = if (kind.shading != null) shade(node, args) else when (node.type) {
            ShaderNodeLibrary.PRINCIPLED_VOLUME -> shade(node, args - VolumeOutputs.THICKNESS, volume = true)
            COMBINE_BUNDLE -> mapOf("Bundle" to GraphValue.bundle(args, labels = node.fields.labels()))
            JOIN_BUNDLE -> join(node, args.values)
            SEPARATE_BUNDLE -> separate(node, args.getValue("Bundle"))
            FUNCTION_INPUT -> node.fields.associate { field ->
                val context = hints[field.name]
                field.name to (arguments[field.name] ?: functionDefault(field, context ?: field.fields, open = context == null))
            }
            FUNCTION_CALL -> call(node, args)
            BASE_SURFACE -> mapOf("Surface" to GraphValue.bundle(baseSurfaceInputs.mapValues { GraphValue.engine(it.value, caller ?: node.id) }))
            REROUTE -> mapOf(ShaderNodeLibrary.REROUTE_OUTPUT to args.getValue(ShaderNodeLibrary.REROUTE_INPUT))
            PROPERTY if caller != null -> {
                val name = node.options["property"]
                val parameter = arguments[name]
                if (parameter == null) report(ShaderProblem.UNKNOWN_PIN, node, name.orEmpty())
                if (parameter == null) emptyMap() else mapOf("Out" to parameter)
            }
            else -> expressions(node, kind, dynamic, args)
        }
        for ((key, value) in result) outputs[node.id to key] = value
        if (node.type == MATERIAL_OUTPUT && input(node, "Surface")?.shading == null && input(node, "Volume")?.shading == null) {
            report(ShaderProblem.MISSING_SHADING, node)
        }
    }

    private fun separate(node: ShaderGraphNode, source: GraphValue) = node.fields.associate { field ->
        val value = source.fields[field.name]
        if (value == null && !source.open && !field.optional && (node.id to field.name) in consumers) {
            report(ShaderProblem.MISSING_FIELD, node, field.name)
        }
        if (value != null && field.type != value.type) {
            report(ShaderProblem.TYPE_MISMATCH, node, "${field.name} (${value.type} → ${field.type})")
        }
        field.name to (value?.takeIf { it.type == field.type } ?: functionDefault(field, field.fields))
    }

    private fun join(node: ShaderGraphNode, values: Collection<GraphValue>): Map<String, GraphValue> {
        val fields = linkedMapOf<String, GraphValue>()
        val inherited = linkedSetOf<String>()
        val labels = linkedMapOf<String, String>()
        for (value in values) for ((key, field) in value.fields) {
            val old = fields.putIfAbsent(key, field)
            if (old == null) {
                if (key in value.implicitFields) inherited.add(key)
                value.labels[key]?.let { labels[key] = it }
            } else if (old.type != field.type) {
                report(ShaderProblem.TYPE_MISMATCH, node, key)
            }
        }
        return mapOf("Bundle" to GraphValue.bundle(fields, values.any { it.open }, inherited, labels))
    }

    private fun shade(node: ShaderGraphNode, args: Map<String, GraphValue>, volume: Boolean = false): Map<String, GraphValue> {
        val bundle = if (volume) "Volume" else "Surface"
        val source = args.getValue(bundle)
        val fields = linkedMapOf<String, GraphValue>()
        val implicit = linkedSetOf<String>()
        for ((key, default) in args) {
            if (key == bundle) continue
            val existing = source.fields[key]
            val overridden = authored(node, key)
            if (!overridden && (existing == null || key in source.implicitFields)) implicit.add(key)
            val field = when {
                overridden -> default
                existing != null -> converted(existing, default.type, node, key) ?: default
                else -> default
            }
            fields[key] = if (node.options["color_space"] == "srgb" && kind(node).input(node, key)?.color == true) {
                GraphValue(field.type) { stage ->
                    val expression = field.code(stage)
                    if (stage.linearColor) {
                        stage.libraries.add(ShaderLibrary.SRGB)
                        "sg_decode_srgb($expression)"
                    } else expression
                }
            } else field
        }
        val type = if (volume) ShaderType.VOLUME else ShaderType.BSDF
        val output = if (volume) "Volume" else "BSDF"
        return mapOf(output to GraphValue(type, fields, shading = node.type, implicitFields = implicit))
    }

    private fun call(node: ShaderGraphNode, args: Map<String, GraphValue>): Map<String, GraphValue> {
        val id = node.options["path"].orEmpty()
        if (id in path) {
            report(ShaderProblem.FUNCTION_CYCLE, node, id)
            return emptyMap()
        }
        val child = lookup(id)
        if (child == null || child.target == ShaderTarget.POST || child.target != ShaderTarget.fromPath(id)) {
            report(ShaderProblem.MISSING_FUNCTION, node, id)
            return emptyMap()
        }
        val signature = ShaderNodeLibrary.call(id, child)
        fun checkSockets(stored: List<ShaderSocket>, actual: List<ShaderSocket>) {
            // Added material parameters inherit their defaults until the caller syncs its sockets.
            val types = actual.associate { it.name to it.type }
            if (stored.any { types[it.name] != it.type } || child.target == ShaderTarget.FUNCTION && stored.size != actual.size) {
                report(ShaderProblem.INVALID_SIGNATURE, node, id)
            }
        }
        checkSockets(node.fields, signature.fields)
        checkSockets(node.results, signature.results)
        val values = signature.fields.associate { field ->
            val argument = args[field.name]?.takeIf { it.type == field.type }
            if (field.type == ShaderType.BUNDLE && !field.optional && !linked(node, field.name)) {
                report(ShaderProblem.MISSING_FIELD, node, field.name)
            }
            val provided = authored(node, field.name)
            val texture = if (field.type == ShaderType.TEXTURE) child.property(field.name)?.texture else null
            field.name to when {
                argument != null && provided -> argument
                !texture.isNullOrBlank() -> nestedSamplers.sample(texture)
                else -> functionDefault(field, emptyList())
            }
        }
        val selected = if (pruneCalls && child.hasVolume && child.hasSurface) {
            val volume = (node.id to "Volume") in consumers
            val surface = node.results.any { it.name != "Volume" && (node.id to it.name) in consumers }
            if (surface != volume) child.materialPass(volume) else child
        } else child
        val frame = GraphResolution(selected, lookup, emptyMap(), values, path + id, "${prefix}${index.getValue(node.id)}_",
            caller ?: node.id, target, diagnostics, nestedSamplers, displayTint, pruneCalls)
        val sink = frame.master ?: return emptyMap()
        if (child.target == ShaderTarget.FUNCTION) return frame.results()
        fun bundle(name: String, shader: ShaderGraphNode?): GraphValue? {
            val shading = frame.input(sink, name)?.takeIf { it.shading != null } ?: return null
            val source = shader?.let { frame.input(it, name) }
            val inherited = source?.implicitFields.orEmpty() - shading.fields.keys
            return GraphValue.bundle(
                source?.fields.orEmpty() + shading.fields, open = source?.open == true,
                implicitFields = inherited + shading.implicitFields, labels = source?.labels.orEmpty(),
            )
        }
        return buildMap {
            bundle("Surface", frame.graph.shadingNode)?.let { put("Surface", it) }
            bundle("Volume", frame.graph.volumeNode)?.let { put("Volume", it) }
            for (field in sink.fields) frame.input(sink, field.name)?.let { put(field.name, it) }
        }
    }

    private fun expressions(
        node: ShaderGraphNode, kind: ShaderNodeType, dynamic: ShaderType, args: Map<String, GraphValue>,
    ): Map<String, GraphValue> {
        val result = linkedMapOf<String, GraphValue>()
        val context = ShaderTypeContext(graph, node, args.mapValues { it.value.type })
        val owner = caller ?: node.id
        val scope = if (graph.target == target) graph else graph.copy(target = target)
        for (output in kind.outputs) {
            val pinType = if (output.typeOf != null) output.typeOf.invoke(context) else output.type
            val type = if (pinType == null) {
                report(ShaderProblem.UNRESOLVED_TYPE, node, output.name)
                ShaderType.FLOAT
            } else pinType.fixed ?: dynamic
            val id = "sg_${prefix}${index.getValue(node.id)}_${outputIdentifier(output.name)}"
            val scalar = when {
                type != ShaderType.FLOAT -> null
                kind.id == PROPERTY -> graph.property(node.options["property"].orEmpty())?.let(ShaderScalar::Property)
                else -> output.forwarded?.let { args[it.name]?.scalar }
            }
            result[output.name] = GraphValue(type, scalar = scalar) { stage ->
                if (stage.vertex && kind.fragmentOnly) stage.diagnostics += ShaderDiagnostic(ShaderProblem.FRAGMENT_ONLY_IN_VERTEX, owner)
                stage.libraries += kind.libraries
                if (kind.id == PROPERTY) stage.properties += node.options["property"].orEmpty()
                for (input in kind.reads) stage.require(input, owner)
                for (input in output.reads) stage.require(input, owner)
                val emission = ShaderEmitContext(scope, node, dynamic, type, stage.vertex, stage.glslVersion, stage.volume,
                    { args.getValue(it).code(stage) }, { result.getValue(it).code(stage) }, kind, stage.libraries::add,
                ) { stage.read(it, owner, displayTint) }
                stage.declare(owner, id, type, output.expression(emission))
            }
        }
        return result
    }

    fun spatial(): Set<String> {
        val spatial = setOf(ShaderInput.POSITION, ShaderInput.OBJECT_POSITION, ShaderInput.NORMAL, ShaderInput.VIEW_DIRECTION)
        val result = linkedSetOf<String>()
        for (node in order) {
            val kind = kind(node)
            if (kind.master != null || kind.id == ShaderNodeLibrary.VOLUME_INFO || kind.reads.any { it in spatial } || kind.inputs(node).any {
                    it.fallback in spatial && !linked(node, it.name) || links[node.id to it.name]?.from in result
                }) result.add(node.id)
        }
        return result
    }
}
