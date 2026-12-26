package ru.hollowhorizon.hollowengine.client.render.shaderpatch

/** Only complete patches contribute edits, extension points and bindings. */
class ShaderPatchPlan internal constructor(
    val changes: Map<StageKey, String>,
    internal val accepted: List<ShaderPatch>,
    val rejected: Map<String, String>,
    val resources: Set<ShaderResource>,
    internal val extensions: Map<ShaderExtension<*>, ExtensionBinding<*>> = emptyMap(),
) {
    val applied = accepted.map(ShaderPatch::id)
}

class ShaderPatchPlanner(patches: Collection<ShaderPatch>) {
    private val patches = patches.sortedBy(ShaderPatch::id)

    init {
        require(this.patches.distinctBy(ShaderPatch::id).size == this.patches.size) { "Duplicate shader patch ID" }
    }

    fun plan(
        backend: ShaderBackend,
        sources: ShaderSources,
        selections: Map<String, String> = emptyMap(),
        disabled: Set<String> = emptySet(),
        parent: ShaderPatchPlan? = null,
    ): ShaderPatchPlan {
        val transaction = Transaction(backend, sources, parent)
        val pending = patches.filter { patch ->
            (patch.backend == null || patch.backend == backend) && patch.provides.none(disabled::contains)
        }.toMutableList()
        while (pending.isNotEmpty()) {
            val available = pending.filter { patch ->
                transaction.provided.containsAll(patch.requires) &&
                    pending.none { it.id in patch.after || patch.id in it.before }
            }
            if (available.isEmpty()) {
                for (patch in pending) {
                    val missing = patch.requires - transaction.provided
                    transaction.failures[patch.id] = if (missing.isEmpty()) "Cyclic patch order"
                    else "Unresolved dependencies: ${missing.joinToString()}"
                }
                break
            }
            pending.removeAll(available.toSet())
            val candidates = available.mapNotNull { transaction.prepare(it) }
            val chosen = candidates.filter { candidate ->
                val patch = candidate.patch
                val alternate = candidates.firstOrNull { other ->
                    other !== candidate && other.patch.provides.any(patch.provides::contains) &&
                        (patch.provides.intersect(other.patch.provides).any { selections[it] == other.patch.id } ||
                            (patch.id in other.patch.supersedes && patch.provides.none { selections[it] == patch.id }))
                }
                if (alternate != null) transaction.failures[patch.id] = "Superseded by ${alternate.patch.id}"
                alternate == null
            }
            val edited = mutableSetOf<StageKey>()
            for (candidate in chosen) {
                val patch = candidate.patch
                val conflict = chosen.firstOrNull { it !== candidate && patch.conflictsWith(it.patch) }
                if (conflict != null) {
                    transaction.failures[patch.id] = "Ambiguous or conflicting patch: ${conflict.patch.id}"
                    continue
                }
                val resolved = if (candidate.scope.touched.any { it in edited }) {
                    transaction.prepare(patch) ?: continue
                } else candidate
                transaction.commit(resolved)
                edited += resolved.changes.keys
            }
        }
        return transaction.finish()
    }

    private class Candidate(
        val patch: ShaderPatch,
        val scope: ShaderPatchScope,
        val changes: Map<StageKey, String>,
    )

    private class Transaction(val backend: ShaderBackend, val input: ShaderSources, parent: ShaderPatchPlan?) {
        val failures = linkedMapOf<String, String>()
        private val accepted = parent?.accepted.orEmpty().toMutableList()
        val provided = accepted.flatMapTo(mutableSetOf(), ShaderPatch::provides)
        private val changes = mutableMapOf<StageKey, String>()
        private val extensions = parent?.extensions.orEmpty().toMutableMap()
        private val resources = parent?.resources.orEmpty().toMutableSet()

        fun prepare(patch: ShaderPatch): Candidate? {
            val conflict = accepted.firstOrNull(patch::conflictsWith)
            if (conflict != null) {
                failures[patch.id] = "Conflicts with ${conflict.id}"
                return null
            }
            val scope = ShaderPatchScope(patch, backend, input.overlay(changes), extensions)
            return try {
                patch.apply(scope)
                Candidate(patch, scope, scope.finish())
            } catch (_: Inapplicable) {
                null
            } catch (error: Exception) {
                failures[patch.id] = error.message ?: error.javaClass.simpleName
                null
            }
        }

        fun commit(candidate: Candidate) {
            val patch = candidate.patch
            changes.putAll(candidate.changes)
            extensions.putAll(candidate.scope.exports)
            resources.addAll(candidate.scope.resources)
            accepted.add(patch)
            provided.addAll(patch.provides)
        }

        fun finish() = ShaderPatchPlan(changes, accepted, failures, resources, extensions)
    }
}

private fun ShaderPatch.conflictsWith(other: ShaderPatch): Boolean =
    provides.any { it in other.provides || it in other.conflicts } || other.provides.any(conflicts::contains)
