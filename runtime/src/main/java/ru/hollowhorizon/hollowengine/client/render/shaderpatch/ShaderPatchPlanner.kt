package ru.hollowhorizon.hollowengine.client.render.shaderpatch

/** Only complete patches contribute edits, extension points and bindings. */
class ShaderPatchPlan internal constructor(
    val changes: Map<StageKey, String>,
    internal val accepted: List<ShaderPatch>,
    val rejected: Map<String, String>,
    internal val resourceGroups: List<Set<ShaderResource>> = emptyList(),
    internal val extensions: Map<ShaderExtension<*>, ExtensionBinding<*>> = emptyMap(),
    internal val resourcesByProgram: Map<String, Set<ShaderResource>> = emptyMap(),
) {
    val applied = accepted.map(ShaderPatch::id)
    val resources get() = resourceGroups.flatten().toSet()

    internal fun withChanges(changes: Map<StageKey, String>) =
        ShaderPatchPlan(changes, accepted, rejected, resourceGroups, extensions, resourcesByProgram)

    internal fun withRejections(additional: Map<String, String>) =
        if (additional.isEmpty()) this
        else ShaderPatchPlan(changes, accepted, rejected + additional, resourceGroups, extensions, resourcesByProgram)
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
        }.toMutableSet()
        while (pending.isNotEmpty()) {
            val batch = transaction.nextBatch(pending, selections)
            pending.removeAll(batch)
            val candidates = batch.mapNotNull { transaction.prepare(it) }
            val chosen = candidates.filter { candidate ->
                val patch = candidate.patch
                val alternate = candidates.firstOrNull { other ->
                    other !== candidate && other.patch.preferredOver(patch, selections)
                }
                if (alternate != null) transaction.failures[patch.id] = "Superseded by ${alternate.patch.id}"
                alternate == null
            }
            var changed = false
            for (candidate in chosen) {
                val patch = candidate.patch
                val conflict = chosen.firstOrNull { it !== candidate && patch.conflictsWith(it.patch) }
                if (conflict != null) {
                    transaction.failures[patch.id] = "Ambiguous or conflicting patch: ${conflict.patch.id}"
                    continue
                }
                // A failed alternative may leave two compatible members of one conflict group.
                val resolved = if (!changed) candidate else transaction.prepare(patch) ?: continue
                transaction.commit(resolved)
                changed = changed || resolved.changes.isNotEmpty()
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
        private val resourceGroups = parent?.resourceGroups.orEmpty().toMutableList()
        private val resourcesByProgram = parent?.resourcesByProgram.orEmpty().toMutableMap()

        /** Resolve prerequisites of all competing providers before comparing them on the same input. */
        fun nextBatch(pending: MutableSet<ShaderPatch>, selections: Map<String, String>): Set<ShaderPatch> {
            val unreachable = pending.filter { patch ->
                val missing = patch.requires.filter { feature ->
                    feature !in provided && pending.none { feature in it.provides && !patch.conflictsWith(it) }
                }
                if (missing.isNotEmpty()) failures[patch.id] = "Unresolved dependencies: ${missing.joinToString()}"
                missing.isNotEmpty()
            }
            if (unreachable.isNotEmpty()) {
                pending.removeAll(unreachable.toSet())
                return emptySet()
            }
            val blockers = pending.associateWith { patch ->
                pending.filter { other ->
                    (patch === other || !patch.conflictsWith(other)) &&
                        (other.id in patch.after || patch.id in other.before ||
                            other.provides.any { it in patch.requires && it !in provided })
                }
            }
            val ready = pending.filterTo(linkedSetOf()) { blockers.getValue(it).isEmpty() }
            if (ready.isEmpty()) {
                val cyclic = pending.filter { patch ->
                    val visited = hashSetOf<ShaderPatch>()
                    fun reachesItself(node: ShaderPatch): Boolean = visited.add(node) &&
                        blockers.getValue(node).any { it === patch || reachesItself(it) }
                    reachesItself(patch)
                }
                for (patch in cyclic) failures[patch.id] = "Cyclic shader dependency or order"
                pending.removeAll(cyclic.toSet())
                return emptySet()
            }
            val remaining = pending.toMutableSet()
            val fallback = linkedSetOf<ShaderPatch>()
            while (remaining.isNotEmpty()) {
                val group = linkedSetOf<ShaderPatch>()
                val queue = ArrayDeque<ShaderPatch>()
                queue.add(remaining.first())
                while (queue.isNotEmpty()) {
                    val patch = queue.removeFirst()
                    if (!remaining.remove(patch)) continue
                    group += patch
                    remaining.filterTo(queue, patch::conflictsWith)
                }
                if (ready.containsAll(group)) return group
                val available = group.intersect(ready)
                val waitingForChoice = group.any { waiting ->
                    waiting !in ready && available.any { waiting.preferredOver(it, selections) }
                }
                if (!waitingForChoice) fallback.addAll(available)
            }
            return fallback.ifEmpty { ready }
        }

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
            val bindings = candidate.scope.resources
            if (bindings.isNotEmpty()) {
                resourceGroups.add(bindings.toSet())
                for (program in candidate.scope.touched.mapTo(linkedSetOf(), StageKey::program)) {
                    resourcesByProgram[program] = resourcesByProgram[program].orEmpty() + bindings
                }
            }
            accepted.add(patch)
            provided.addAll(patch.provides)
        }

        fun finish() = ShaderPatchPlan(changes, accepted, failures, resourceGroups, extensions, resourcesByProgram)
    }
}

private fun ShaderPatch.conflictsWith(other: ShaderPatch): Boolean =
    provides.any { it in other.provides || it in other.conflicts } || other.provides.any(conflicts::contains)

private fun ShaderPatch.preferredOver(other: ShaderPatch, selections: Map<String, String>): Boolean =
    provides.any { it in other.provides && selections[it] == id } ||
        (other.id in supersedes && provides.any(other.provides::contains) && other.provides.none { selections[it] == other.id })
