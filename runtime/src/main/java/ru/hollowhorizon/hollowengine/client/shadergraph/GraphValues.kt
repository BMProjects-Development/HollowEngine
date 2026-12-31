package ru.hollowhorizon.hollowengine.client.shadergraph

/** Direct scalar sources survive reroutes, bundles and function calls. Computed expressions stay unknown. */
sealed interface ShaderScalar {
    class Literal(val value: Float) : ShaderScalar
    class Input(val input: ShaderInput) : ShaderScalar
    class Property(val property: ShaderGraphProperty) : ShaderScalar
}

/** Only leaf expressions reach GLSL. Bundles share their fields, including across nested calls. */
internal class GraphValue(
    val type: ShaderType,
    val fields: Map<String, GraphValue> = emptyMap(),
    val open: Boolean = false,
    val shading: String? = null,
    val implicitFields: Set<String> = emptySet(),
    val labels: Map<String, String> = emptyMap(),
    val scalar: ShaderScalar? = null,
    val source: ShaderInput? = null,
    private val emit: ((GraphStage) -> String)? = null,
) {
    val explicitFields: Set<String> get() = fields.keys - implicitFields

    fun code(stage: GraphStage): String = stage.evaluate(this) {
        requireNotNull(emit) { "A $type must be unpacked before use in GLSL" }(stage)
    }

    fun sockets(): List<ShaderSocket> = fields.map { (name, value) ->
        ShaderSocket(name, value.type, label = labels[name].orEmpty(), fields = value.sockets())
    }

    companion object {
        fun bundle(
            fields: Map<String, GraphValue>, open: Boolean = false, implicitFields: Set<String> = emptySet(),
            labels: Map<String, String> = emptyMap(),
        ) = GraphValue(ShaderType.BUNDLE, fields, open, implicitFields = implicitFields, labels = labels)

        fun engine(input: ShaderInput, node: String, displayTint: Boolean = false): GraphValue {
            val scalar = if (input.type == ShaderType.FLOAT) ShaderScalar.Input(input) else null
            return GraphValue(input.type, scalar = scalar, source = input) { stage -> stage.read(input, node, displayTint) }
        }

        fun literal(type: ShaderType, values: List<Float>, preview: (GraphStage) -> String? = { null }): GraphValue {
            val scalar = if (type == ShaderType.FLOAT) ShaderScalar.Literal(values.firstOrNull()?.takeIf { it.isFinite() } ?: 0f) else null
            return GraphValue(type, scalar = scalar) { stage -> preview(stage) ?: shaderLiteral(type, values) }
        }
    }
}

internal class GraphStage(
    val vertex: Boolean,
    val diagnostics: MutableList<ShaderDiagnostic>,
    val preview: PreviewValues? = null,
    val linearColor: Boolean = false,
    val glslVersion: Int = ShaderGlslVersions.DEFAULT,
    val volume: Boolean = false,
) {
    private val code = hashMapOf<GraphValue, String>()
    private val active = hashSetOf<GraphValue>()
    val statements = arrayListOf<String>()
    val owners = arrayListOf<String>()
    val libraries = linkedSetOf<ShaderLibrary>()
    val inputs = linkedSetOf<ShaderInput>()
    val properties = linkedSetOf<String>()

    fun evaluate(value: GraphValue, emit: () -> String): String {
        code[value]?.let { return it }
        check(active.add(value)) { "Cyclic shader expression" }
        return try {
            emit().also { code[value] = it }
        } finally {
            active.remove(value)
        }
    }

    fun require(input: ShaderInput, owner: String) {
        inputs += input
        if (vertex && input.fragmentOnly) diagnostics += ShaderDiagnostic(ShaderProblem.FRAGMENT_ONLY_IN_VERTEX, owner)
    }

    fun read(input: ShaderInput, owner: String, displayTint: Boolean): String {
        require(input, owner)
        if (input == ShaderInput.COLOR && linearColor && displayTint) {
            libraries += ShaderLibrary.SRGB
            return "sg_encode_tint(${input.glsl})"
        }
        return input.glsl
    }

    fun declare(owner: String, name: String, type: ShaderType, expression: String): String {
        if (type == ShaderType.TEXTURE) return expression
        statements += "${type.glsl} $name = $expression;"
        owners += owner
        return name
    }
}

internal class PreviewValues {
    val slots = ArrayList<ShaderValueSlot>()
    private val taken = HashMap<Pair<String, String>, Int>()

    fun read(node: String, pin: String, type: ShaderType): String? {
        val index = taken.getOrPut(node to pin) {
            if (slots.size >= LIMIT) return null
            slots += ShaderValueSlot(node, pin, type.width)
            slots.size - 1
        }
        return when (type.width) {
            1 -> "PreviewValues[$index].x"
            2 -> "PreviewValues[$index].xy"
            3 -> "PreviewValues[$index].xyz"
            else -> "PreviewValues[$index]"
        }
    }

    private companion object {
        const val LIMIT = 192
    }
}
