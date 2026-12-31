package ru.hollowhorizon.hollowengine.client.render.shaderpatch

internal class PatchResources(
    val owner: ShaderPatch, val programs: Set<String>, val inputs: Set<ShaderResource>,
)

/** Only complete patches contribute edits, extension points and bindings. */
class ShaderPatchPlan internal constructor(
    val changes: Map<StageKey, String>,
    internal val accepted: List<ShaderPatch>,
    val rejected: Map<String, String>,
    internal val contributions: List<PatchResources> = emptyList(),
    internal val extensions: Map<ShaderExtension<*>, ExtensionBinding<*>> = emptyMap(),
) {
    val applied = accepted.map(ShaderPatch::id)
    internal val resourceGroups = contributions.map { it.inputs }
    val resources get() = resourceGroups.flatten().toSet()
    internal val resourcesByProgram = buildMap<String, Set<ShaderResource>> {
        for (group in contributions) {
            for (program in group.programs) put(program, get(program).orEmpty() + group.inputs)
        }
    }

    /** The variant replaces these operations in the host AST. Retire only the contracts they owned. */
    internal fun replacing(replaced: Set<ShaderPatch>): ShaderPatchPlan {
        if (replaced.isEmpty() || accepted.none { it in replaced }) return this
        val retained = accepted - replaced
        val provided = retained.flatMapTo(hashSetOf()) { it.provides }
        for (patch in retained) require(provided.containsAll(patch.requires)) {
            "Cannot replace dependencies of ${patch.id}: ${patch.requires - provided}"
        }
        return ShaderPatchPlan(changes, retained, rejected, contributions.filterNot { it.owner in replaced },
            extensions.filterValues { it.provider !in replaced })
    }

    internal fun withChanges(changes: Map<StageKey, String>) =
        ShaderPatchPlan(changes, accepted, rejected, contributions, extensions)

    internal fun withRejections(additional: Map<String, String>) =
        if (additional.isEmpty()) this
        else ShaderPatchPlan(changes, accepted, rejected + additional, contributions, extensions)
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
    ): ShaderPatchPlan = prepare(backend, sources, selections, disabled, parent, emptySet(), mutableSetOf())

    /** Replan from pristine sources only after a failed link. Never drop an unrelated feature to make a plan link. */
    internal fun alternatives(
        backend: ShaderBackend, sources: ShaderSources, selections: Map<String, String>, disabled: Set<String>,
    ): Sequence<ShaderPatchPlan> = sequence {
        val replaceable = linkedSetOf<String>()
        val first = prepare(backend, sources, selections, disabled, null, emptySet(), replaceable)
        yield(first)
        if (replaceable.isEmpty() && first.accepted.none { it.isOptional }) return@sequence

        val required = first.accepted.filterNot { it.isOptional }.flatMapTo(hashSetOf()) { patch ->
            if (patch.id in replaceable && patch.provides.size > 1) patch.provides - patch.id else patch.provides
        }
        val queue = ArrayDeque<Set<String>>()
        val seen = hashSetOf<Set<String>>()
        val attempted = hashSetOf(first.applied)
        fun enqueue(plan: ShaderPatchPlan, excluded: Set<String>) {
            fun exclude(id: String) {
                val next = excluded + id
                if (seen.add(next)) queue.add(next)
            }
            for (patch in plan.accepted) if (patch.isOptional) exclude(patch.id)
            for (id in replaceable) if (id in plan.applied) exclude(id)
        }
        enqueue(first, emptySet())
        while (queue.isNotEmpty()) {
            val excluded = queue.removeFirst()
            replaceable.clear()
            val plan = prepare(backend, sources, selections, disabled, null, excluded, replaceable)
            if (!attempted.add(plan.applied)) continue
            val features = plan.accepted.flatMapTo(hashSetOf(), ShaderPatch::provides)
            if (features.containsAll(required)) yield(plan)
            enqueue(plan, excluded)
        }
    }

    private fun prepare(
        backend: ShaderBackend, sources: ShaderSources, selections: Map<String, String>, disabled: Set<String>,
        parent: ShaderPatchPlan?, excluded: Set<String>, replaceable: MutableSet<String>,
    ): ShaderPatchPlan {
        val transaction = Transaction(backend, sources, parent)
        val pending = patches.filter { patch ->
            patch.id !in excluded && (patch.backend == null || patch.backend == backend) && patch.provides.none(disabled::contains)
        }.toMutableSet()
        while (pending.isNotEmpty()) {
            val batch = transaction.nextBatch(pending, selections)
            pending.removeAll(batch)
            val candidates = batch.mapNotNull { transaction.prepare(it) }
            val chosen = candidates.preferred(selections, Candidate::patch) { _, alternate ->
                replaceable += alternate.id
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
        private val contributions = parent?.contributions.orEmpty().toMutableList()

        /** Resolve prerequisites of all competing providers before comparing them on the same input. */
        fun nextBatch(pending: MutableSet<ShaderPatch>, selections: Map<String, String>): Set<ShaderPatch> {
            val unreachable = pending.filter { patch ->
                val missing = patch.requires.filter { feature ->
                    feature !in provided && pending.none { feature in it.provides && !patch.conflictsWith(it) }
                }
                if (missing.isNotEmpty() && !patch.isOptional) {
                    failures[patch.id] = "Unresolved dependencies: ${missing.joinToString()}"
                }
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
                val programs = candidate.scope.touched.mapTo(linkedSetOf(), StageKey::program)
                contributions.add(PatchResources(patch, programs, bindings.toSet()))
            }
            accepted.add(patch)
            provided.addAll(patch.provides)
        }

        fun finish() = ShaderPatchPlan(changes, accepted, failures, contributions, extensions)
    }
}

private fun ShaderPatch.conflictsWith(other: ShaderPatch): Boolean =
    provides.any { it in other.provides || it in other.conflicts } || other.provides.any(conflicts::contains)

internal fun <T> Collection<T>.preferred(
    selections: Map<String, String>, provider: (T) -> ShaderProvider,
    superseded: (ShaderProvider, ShaderProvider) -> Unit = { _, _ -> },
): List<T> = filter { candidate ->
    val patch = provider(candidate)
    val alternate = firstOrNull { other -> other !== candidate && provider(other).preferredOver(patch, selections) }
    if (alternate != null) superseded(patch, provider(alternate))
    alternate == null
}

private fun ShaderProvider.preferredOver(other: ShaderProvider, selections: Map<String, String>): Boolean =
    provides.any { it in other.provides && selections[it] == id } ||
        (other.id in supersedes && provides.any(other.provides::contains) && other.provides.none { selections[it] == other.id })
