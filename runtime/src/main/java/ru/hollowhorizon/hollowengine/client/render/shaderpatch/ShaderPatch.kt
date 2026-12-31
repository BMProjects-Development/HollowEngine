package ru.hollowhorizon.hollowengine.client.render.shaderpatch

import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.ShaderDirectives
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.ShaderPreprocessor

enum class ShaderBackend { VANILLA, SODIUM, IRIS }

enum class ShaderStage { VERTEX, TESS_CONTROL, TESS_EVALUATION, GEOMETRY, FRAGMENT, COMPUTE }

data class StageKey(val program: String, val stage: ShaderStage)

/** A patch or a complete material adapter competing for a feature. */
sealed interface ShaderProvider {
    val id: String
    val provides: Set<String>
    val supersedes: Set<String>
}

class ShaderPatch internal constructor(
    override val id: String,
    val backend: ShaderBackend?,
    override val provides: Set<String>,
    val requires: Set<String>,
    override val supersedes: Set<String>,
    val conflicts: Set<String>,
    val after: Set<String>,
    val before: Set<String>,
    internal val apply: ShaderPatchScope.() -> Unit,
    internal val isOptional: Boolean = false,
) : ShaderProvider {
    /** Skip when prerequisites are absent and allow a fresh link without this patch. */
    internal fun optional() = ShaderPatch(
        id, backend, provides, requires, supersedes, conflicts, after, before, apply, isOptional = true,
    )
}

fun shaderPatch(
    id: String,
    backend: ShaderBackend? = null,
    provides: Set<String> = emptySet(),
    requires: Set<String> = emptySet(),
    supersedes: Set<String> = emptySet(),
    conflicts: Set<String> = emptySet(),
    after: Set<String> = emptySet(),
    before: Set<String> = emptySet(),
    apply: ShaderPatchScope.() -> Unit,
): ShaderPatch {
    require(id.isNotBlank())
    require(requires.intersect(provides + id).isEmpty()) { "A patch cannot require its own output" }
    return ShaderPatch(
        id, backend, provides + id, requires.toSet(), supersedes.toSet(), conflicts.toSet(), after.toSet(), before.toSet(), apply,
    )
}

/** The value is resolved on the consumer's tree. AST nodes cannot outlive one patch. */
class ShaderExtension<T : Any>(val id: String)

internal class ExtensionBinding<T : Any>(val provider: ShaderPatch, val resolve: ShaderPatchScope.() -> T)

internal object Inapplicable : RuntimeException(null, null, false, false)

@DslMarker
annotation class ShaderPatchDsl

@ShaderPatchDsl
class ShaderPatchScope internal constructor(
    private val patch: ShaderPatch,
    internal val backend: ShaderBackend,
    private val input: ShaderSources,
    private val extensions: Map<ShaderExtension<*>, ExtensionBinding<*>>,
) {
    private val trees = linkedMapOf<StageKey, GlslStage>()
    private var exportedStages: Set<StageKey> = emptySet()
    internal val touched get() = trees.keys + added.keys + exportedStages
    internal val resources = linkedSetOf<ShaderResource>()
    internal val exports = linkedMapOf<ShaderExtension<*>, ExtensionBinding<*>>()
    private val added = linkedMapOf<StageKey, String>()
    val programs: Set<String> get() = if (added.isEmpty()) input.programs else input.programs + added.keys.map { it.program }

    /** Filters unrelated inputs. After matching, use require or single for every mandatory operation. */
    fun matches(condition: Boolean) {
        if (!condition) throw Inapplicable
    }

    fun resource(resource: ShaderResource) {
        resources += resource
    }

    inline fun <reified T : Any> uniform(name: String, count: Int = 1): ShaderParameter<T> =
        shaderParameter<T>(name, T::class, false, count).also(::resource)

    inline fun <reified T : Any> attribute(name: String): ShaderParameter<T> =
        shaderParameter<T>(name, T::class, true, 1).also(::resource)

    fun sampler2D(name: String): TextureSampler = TextureSampler(name).also(::resource)

    fun samplerBuffer(
        name: String, minimumTexels: Int = 1, sampleType: BufferSampleType = BufferSampleType.FLOAT,
    ): BufferSampler = BufferSampler(name, minimumTexels, sampleType).also(::resource)

    /** Resolve locations once at link time and return the update to run when the shader is bound. */
    fun onLink(bind: (ShaderBindings) -> Runnable?) = resource(ShaderBinder(bind))

    fun hasStage(program: String, stage: ShaderStage): Boolean =
        StageKey(program, stage).let { it in input.keys || it in added }

    /** The host must advertise a free slot. Keep output directives intact for Iris's first scan. */
    fun pass(name: String, vertex: String, fragment: String, directives: ShaderDirectives.() -> Unit = {}) {
        require(name in input.passSlots && name !in programs) { "Unavailable pass: $name" }
        fun add(stage: ShaderStage, source: String) {
            val expanded = ShaderPreprocessor.expand(source, preserveLineDirectives = false, directives)
            GlslStage.parse(expanded).function("main", emptyList())
            added[StageKey(name, stage)] = expanded
        }
        add(ShaderStage.VERTEX, vertex)
        add(ShaderStage.FRAGMENT, fragment)
    }

    fun stage(program: String, stage: ShaderStage): GlslStage {
        val key = StageKey(program, stage)
        return trees.getOrPut(key) {
            require(hasStage(program, stage)) { "Missing $stage stage in $program" }
            val keepLines = backend != ShaderBackend.IRIS
            GlslStage.parse(added[key] ?: input[key], preserveLineDirectives = keepLines)
        }
    }

    fun program(name: String, stage: ShaderStage, edit: GlslStage.() -> Unit) {
        try {
            stage(name, stage).edit()
        } catch (failure: Exception) {
            if (failure === Inapplicable) throw failure
            throw IllegalArgumentException("$name $stage: ${failure.message}", failure)
        }
    }

    fun <T : Any> expose(point: ShaderExtension<T>, program: String, stage: ShaderStage, find: GlslStage.() -> T) {
        expose(point) { stage(program, stage).find() }
    }

    fun <T : Any> expose(point: ShaderExtension<T>, resolve: ShaderPatchScope.() -> T) {
        require(point.id in patch.provides) { "Undeclared extension: ${point.id}" }
        require(point !in exports && point !in extensions) { "Duplicate extension: ${point.id}" }
        exports[point] = ExtensionBinding(patch, resolve)
    }

    private var resolving = patch

    fun <T : Any> extension(point: ShaderExtension<T>): T {
        require(point.id in resolving.requires) { "Undeclared dependency: ${point.id}" }
        @Suppress("UNCHECKED_CAST")
        val binding = extensions[point] as? ExtensionBinding<T>
        requireNotNull(binding) { "Missing extension: ${point.id}" }
        val caller = resolving
        resolving = binding.provider
        return try {
            binding.resolve.invoke(this)
        } finally {
            resolving = caller
        }
    }

    internal fun finish(): Map<StageKey, String> {
        require(trees.isNotEmpty() || added.isNotEmpty() || exports.isNotEmpty()) { "No shader stages selected" }
        val changes = added + trees.mapValues { it.value.print() }.filter { (key, source) -> key in added || source != input[key] }
        if (exports.isNotEmpty()) {
            val output = if (changes.isEmpty()) this else ShaderPatchScope(patch, backend, input.overlay(changes), extensions)
            for (binding in exports.values) binding.resolve.invoke(output)
            if (output !== this) exportedStages = output.touched
        }
        return changes
    }
}

/** Lazy inputs avoid driver reads and AST creation for unrelated programs. */
class ShaderSources private constructor(
    val keys: Set<StageKey>,
    internal val passSlots: Set<String>,
    private val load: (StageKey) -> String,
) {
    constructor(stages: Map<StageKey, String>, passSlots: Set<String> = emptySet()) :
        this(stages.keys.toSet(), passSlots, stages::getValue)

    val programs: Set<String> = keys.mapTo(linkedSetOf(), StageKey::program)
    private val cache = HashMap<StageKey, String>()
    operator fun get(key: StageKey): String = cache.getOrPut(key) { load(key) }

    internal fun overlay(changes: Map<StageKey, String>) =
        ShaderSources(keys + changes.keys, passSlots) { key -> changes[key] ?: get(key) }

    companion object {
        fun lazy(keys: Set<StageKey>, load: (StageKey) -> String) = ShaderSources(keys.toSet(), emptySet(), load)
    }
}
