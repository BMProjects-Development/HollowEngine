package ru.hollowhorizon.hollowengine.api.schema

/** A field index is valid only for the schema that assigned it, including after script reload. */
@ConsistentCopyVisibility
data class SchemaPath private constructor(private val steps: List<Step>) {
    internal constructor() : this(emptyList())

    private data class Step(val schema: ComponentSchema, val index: Int) {
        fun access(value: Any?): GeneratedAccess {
            require(value != null && ComponentSchema.of(value) === schema) { "Component path no longer matches its schema" }
            return value as GeneratedAccess
        }
    }

    internal fun child(schema: ComponentSchema, index: Int) = SchemaPath(steps + Step(schema, index))

    fun contains(other: SchemaPath) = steps.size <= other.steps.size && steps.indices.all { steps[it] == other.steps[it] }

    val isRoot get() = steps.isEmpty()
    internal val rootField get() = steps.firstOrNull()?.let { it.schema.fields[it.index] }
    val fields get() = steps.map { it.schema.fields[it.index] }
    val keys: List<String> get() = steps.map { it.schema.fields[it.index].key }

    internal fun field(root: Any): Pair<GeneratedAccess, SchemaField>? {
        val last = steps.lastOrNull() ?: return null
        var node: Any? = root
        for (i in 0 until steps.lastIndex) {
            val step = steps[i]
            node = step.access(node).heRead(step.index)
        }
        return last.access(node) to last.schema.fields[last.index]
    }

    internal fun read(root: Any): Any? = steps.fold<Step, Any?>(root) { value, step -> step.access(value).heRead(step.index) }

    internal fun matches(root: Any): Boolean {
        var node: Any? = root
        for (step in steps) {
            if (node !is GeneratedAccess || ComponentSchema.of(node) !== step.schema) return false
            node = node.heRead(step.index)
        }
        return true
    }

    internal fun replace(root: Any, value: Any?): Any = requireNotNull(replaceAt(root, value, 0))

    private fun replaceAt(node: Any?, value: Any?, depth: Int): Any? {
        if (depth == steps.size) return value
        val step = steps[depth]
        val access = step.access(node)
        val old = access.heRead(step.index)
        val next = replaceAt(old, value, depth + 1)
        if (old === next) return node
        return (access as GeneratedData).heCopy { if (it == step.index) next else access.heRead(it) }
    }

    companion object {
        internal fun resolve(root: Any, keys: List<String>): SchemaPath? {
            var value: Any? = root
            var path = SchemaPath()
            for (key in keys) {
                val access = value as? GeneratedAccess ?: return null
                val schema = ComponentSchema.of(access) ?: return null
                val field = schema[key] ?: return null
                path = path.child(schema, field.index)
                value = access.heRead(field.index)
            }
            return path
        }
    }
}
