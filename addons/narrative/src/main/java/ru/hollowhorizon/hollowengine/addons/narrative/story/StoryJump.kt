package ru.hollowhorizon.hollowengine.addons.narrative.story

import kotlinx.coroutines.*
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.npcs.actions.NpcActionPriority
import ru.hollowhorizon.hollowengine.common.npcs.actions.actingAs
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import java.util.UUID

/**
 * Declares how an author may jump to the named, parameterless stage in this script.
 * The annotated function must take one [StoryJumpScope], return Unit, and only declare the plan.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class PrepareStage(val stage: String)

data class StoryJumpTarget(val instance: String, val stage: String)

data class StoryJumpResult(val target: StoryJumpTarget, val failure: String? = null) {
    val succeeded: Boolean get() = failure == null
}

/**
 * An explicit skip plan. Preconditions are checked before any changes.
 * Declare effects in [fastForward] using journaled actions which have a fastForward block.
 * [prepare] is ordinary target setup; use actions for anything that should participate in rewind.
 * Calling an action successfully does not prove arbitrary world facts; check required outcomes with [requireAfter].
 */
@StoryDsl
class StoryJumpScope internal constructor() {
    private val before = LinkedHashMap<String, suspend () -> Boolean>()
    private val skipped = ArrayList<suspend () -> Unit>()
    private val preparation = ArrayList<suspend () -> Unit>()
    private val after = LinkedHashMap<String, suspend () -> Boolean>()

    fun requireBefore(fact: String, check: suspend () -> Boolean) = add(before, fact, check)
    fun fastForward(block: suspend () -> Unit) { skipped += block }
    fun prepare(block: suspend () -> Unit) { preparation += block }
    fun requireAfter(fact: String, check: suspend () -> Boolean) = add(after, fact, check)

    private fun add(target: MutableMap<String, suspend () -> Boolean>, fact: String, check: suspend () -> Boolean) {
        require(fact.isNotBlank()) { "A jump fact needs a name" }
        require(fact !in target) { "A jump fact named '$fact' already exists" }
        target[fact] = check
    }

    private suspend fun verify(facts: Map<String, suspend () -> Boolean>, whenChecked: String) {
        facts.forEach { (name, check) ->
            if (!check()) throw StoryException("Jump $whenChecked fact '$name' is not satisfied")
        }
    }

    internal suspend fun preflight() = verify(before, "precondition")

    internal suspend fun apply(skippedStage: UUID? = null, preparedStage: UUID? = null) {
        withContext(JumpFastForward() + JumpJournalStage(skippedStage)) { skipped.forEach { it() } }
        withContext(JumpJournalStage(preparedStage)) {
            preparation.forEach { it() }
            verify(after, "required")
        }
    }
}

/** Unlike best-effort journal rewind, skipped actions in a jump must explicitly and successfully fast-forward. */
internal class JumpFastForward : AbstractCoroutineContextElement(JumpFastForward) {
    companion object Key : CoroutineContext.Key<JumpFastForward>
}

/** Transition phases have no normal stage frame while the jump runs. */
internal class JumpJournalStage(val id: UUID?) : AbstractCoroutineContextElement(JumpJournalStage) {
    companion object Key : CoroutineContext.Key<JumpJournalStage>
}

/** Plans run with a story context for journaling, not with permission to consume its suspended stage stack. */
internal class JumpTransition : AbstractCoroutineContextElement(JumpTransition) {
    companion object Key : CoroutineContext.Key<JumpTransition>
}

/** Coordinates mutually exclusive jumps and rewinds for one branch. The run itself owns the stack. */
internal class StoryTransitions(private val run: StoryRun) {
    private var operation: Job? = null
    private val stages = LinkedHashSet<UUID>()
    val activeStages: Set<UUID> get() = stages
    var failureMessage: String? = null
        private set

    val blocksStart: Boolean get() = operation != null || failureMessage != null

    fun cancel() { operation?.cancel() }

    /** Snapshot guard, written at the next normal world save, not a synchronous disk transaction. */
    fun save(tag: CompoundTag) {
        failureMessage?.let { tag.putString("jumpFailure", it) }
        if (stages.isNotEmpty()) tag.put("transitionStages", ListTag().apply {
            stages.forEach { add(StringTag.valueOf(it.toString())) }
        })
    }

    fun load(tag: CompoundTag) {
        failureMessage = tag.getString("jumpFailure").takeIf { tag.contains("jumpFailure") }
        stages.clear()
        tag.getList("transitionStages", Tag.TAG_STRING.toInt()).forEach {
            runCatching { UUID.fromString(it.asString) }.getOrNull()?.let(stages::add)
        }
    }

    val targets: List<StoryJumpTarget> get() = with(run) {
        if (parent != null || state.done || isStopped || blocksStart || !runs.owner.available) emptyList()
        else tree().flatMap { (it.frames + it.pending).asSequence() }.map { it.instance }.distinct()
            .flatMap { StoryInstances.jumpTargets(it).asSequence() }.toList()
    }

    fun jump(target: StoryJumpTarget): Deferred<StoryJumpResult> = with(run) {
        if (target !in targets) throw StoryException("Stage '${target.stage}' is not an available jump target")
        checkIdle()
        val skippedStage = UUID.randomUUID()
        val targetFrame = StoryFrame(run, target.instance, target.stage)
        val transition = runs.owner.scope.async(start = CoroutineStart.LAZY) {
            failureMessage = "Jump to '${target.stage}' did not finish"
            stages += skippedStage
            stages += targetFrame.journalStage
            try {
                halt("it jumps to '${target.stage}'")
                if (isStopped || !isAttached) throw CancellationException("Story '$path' was detached during a jump")
                val script = StoryInstances.find(target.instance)
                    ?: throw StoryException("Script '${target.instance}' stopped before the jump")
                withContext(StoryRun.Element(run) + JumpTransition()) {
                    actingAs(NpcActionPriority.STORY) {
                        val plan = StoryInstances.prepareJump(target)
                        plan.preflight()
                        journal.close(path)
                        plan.apply(skippedStage, targetFrame.journalStage)
                    }
                }
                currentCoroutineContext().ensureActive()
                if (isStopped || !isAttached) throw CancellationException("Story '$path' was detached during a jump")
                if (StoryInstances.find(target.instance) !== script || !StoryInstances.hasStage(target.instance, target.stage)) {
                    throw StoryException("Script '${target.instance}' changed during jump preparation")
                }
                installJumpTarget(targetFrame)
                stages.clear()
                failureMessage = null
                history.add("jump:${target.stage}", run, emptyList())
                StoryJumpResult(target)
            } catch (failure: Exception) {
                if (failure is CancellationException && !currentCoroutineContext().isActive) throw failure
                failureMessage = "Jump to '${target.stage}' failed: ${failure.message ?: failure.javaClass.simpleName}"
                HollowEngine.LOGGER.error("Story '{}' failed to jump", path, failure)
                StoryJumpResult(target, failureMessage)
            } finally {
                if (isStopped || !isAttached) journal.close(path)
            }
        }
        operation = transition
        transition.invokeOnCompletion { cause ->
            if (operation === transition) {
                operation = null
                if (cause == null && failureMessage == null) start()
            }
        }
        transition.start()
        transition
    }

    /** Named checkpoints rewind the whole tree; an unnamed rewind changes only this branch. */
    fun rewind(name: String?) {
        val history = run.history
        if (!run.runs.owner.available) throw StoryException("Story owner is unavailable")
        if (name != null && !history.has(name)) throw StoryException("Story '${run.root.path}' has no checkpoint '$name'")
        if (name == null && !history.hasOwn(run)) throw StoryException("Story '${run.path}' has no checkpoint left to rewind to")
        checkIdle()
        val restart = if (name == null) run else run.root
        val transition = restart.transitions
        val operation = run.runs.owner.scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (name == null) history.rewindOwn(run) else history.rewind(name)
                transition.failureMessage = null
            } catch (failure: CancellationException) {
                throw failure
            } catch (failure: Exception) {
                HollowEngine.LOGGER.error("Story '{}' failed to rewind", restart.path, failure)
            }
        }
        transition.operation = operation
        operation.invokeOnCompletion { cause ->
            if (transition.operation === operation) {
                transition.operation = null
                if (cause == null) restart.start()
            }
        }
        operation.start()
    }

    private fun checkIdle() {
        if (run.root.tree().any { it.transitions.operation != null }) throw StoryException("Story '${run.root.path}' is already moving")
    }
}
