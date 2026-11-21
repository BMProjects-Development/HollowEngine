package ru.hollowhorizon.hollowengine.client.render

import org.joml.Matrix4fc

/**
 * A subsystem-owned container stored inside a [RenderFrame] to batch or defer draw data for one view.
 */
interface RenderBucket {
    val isEmpty: Boolean
    val passes: Set<RenderPass> get() = emptySet()

    fun clear()

    fun flush(pass: RenderPass, frame: RenderFrame, view: RenderView) = Unit

    /** Transfers pending draws from this bucket into [target] when deferring non-executed passes. */
    fun transferTo(target: RenderFrame) = Unit
}

/** Typed lookup key for a [RenderBucket] inside a [RenderFrame]. */
class RenderBucketKey<B : RenderBucket>(
    val name: String,
    val factory: () -> B,
) {
    override fun toString(): String = "RenderBucketKey($name)"
}

/**
 * Generic per-view collection of typed [RenderBucket]s and ordered per-[RenderPass] draw commands.
 *
 * Subsystems (models, decals, meshes, VFX, or addons) register their own buckets and passes without
 * hardcoding feature types into the frame container itself.
 */
class RenderFrame(
    val isPreview: Boolean = false,
    val viewToPreview: Matrix4fc? = null,
) {
    private class Command(val order: Int, val sequence: Int, val key: Any?, val run: (RenderView) -> Unit)

    private val buckets = LinkedHashMap<RenderBucketKey<*>, RenderBucket>()
    private val commands = LinkedHashMap<RenderPass, ArrayList<Command>>()
    private val claimed = HashSet<Any>()
    private var nextSequence = 0
    private var executedThroughOrder = Int.MIN_VALUE

    val isEmpty: Boolean
        get() = buckets.values.all(RenderBucket::isEmpty) && commands.values.all(List<Command>::isEmpty)

    /** Deduplicates submissions by [key] within the current frame; returns true only on the first call. */
    fun claim(key: Any): Boolean = claimed.add(key)

    /** Whether [key] has already been claimed in this frame. */
    fun isClaimed(key: Any): Boolean = key in claimed

    /** Returns the bucket for [key], creating it on first use. */
    @Suppress("UNCHECKED_CAST")
    fun <B : RenderBucket> bucket(key: RenderBucketKey<B>): B =
        buckets.getOrPut(key, key.factory) as B

    /** Returns the bucket for [key] if already created in this frame. */
    @Suppress("UNCHECKED_CAST")
    fun <B : RenderBucket> bucketOrNull(key: RenderBucketKey<B>): B? = buckets[key] as? B

    /**
     * Queues an arbitrary draw command into [pass], ordered by [order] (then submission sequence).
     *
     * Submissions must target a pass strictly after any pass that has already started executing in this frame.
     */
    fun submit(pass: RenderPass, order: Int = 0, key: Any? = null, command: (RenderView) -> Unit) {
        check(pass.order > executedThroughOrder) {
            "Cannot submit to render pass '${pass.id}' (order=${pass.order}) after passes up to order=$executedThroughOrder have executed"
        }
        if (key != null && !claim(key)) return
        commands.getOrPut(pass) { ArrayList() }.add(Command(order, nextSequence++, key, command))
    }

    /** Whether any non-empty bucket or command targets [pass]. */
    fun hasPass(pass: RenderPass): Boolean =
        commands[pass]?.isNotEmpty() == true || buckets.values.any { !it.isEmpty && pass in it.passes }

    /** Sorted list of passes with pending work for [isPreview] and matching [filter]. */
    fun activePasses(
        isPreview: Boolean = this.isPreview,
        filter: (RenderPass) -> Boolean = { true },
    ): List<RenderPass> {
        val result = LinkedHashSet<RenderPass>()
        for (bucket in buckets.values) {
            if (bucket.isEmpty) continue
            for (pass in bucket.passes) {
                if ((!isPreview || pass.allowInPreview) && filter(pass)) result += pass
            }
        }
        for ((pass, list) in commands) {
            if (list.isEmpty()) continue
            if ((!isPreview || pass.allowInPreview) && filter(pass)) result += pass
        }
        return result.sorted()
    }

    /** Whether any pending pass matching [filter] requires a scene texture copy before execution. */
    fun requiresSceneCopy(
        isPreview: Boolean = this.isPreview,
        filter: (RenderPass) -> Boolean = { true },
    ): Boolean = activePasses(isPreview, filter).any(RenderPass::requiresSceneCopy)

    /**
     * Executes all active passes matching [filter] in ascending [RenderPass] order,
     * flushing participating buckets before running commands submitted directly to each pass.
     */
    fun execute(view: RenderView, filter: (RenderPass) -> Boolean = { true }) {
        val executed = HashSet<RenderPass>()
        while (true) {
            val next = activePasses(view.isPreview) { it !in executed && filter(it) }.firstOrNull() ?: break
            executed += next
            if (next.order > executedThroughOrder) executedThroughOrder = next.order
            for (bucket in buckets.values) {
                if (!bucket.isEmpty && next in bucket.passes) {
                    bucket.flush(next, this, view)
                }
            }
            val passCommands = commands[next]
            if (!passCommands.isNullOrEmpty()) {
                if (passCommands.size > 1) {
                    passCommands.sortWith(compareBy<Command> { it.order }.thenBy { it.sequence })
                }
                for (command in passCommands) command.run(view)
            }
        }
    }

    /** Moves all pending commands from [other] into this frame (used when deferring world passes past shaders). */
    fun absorbCommandsFrom(other: RenderFrame) {
        for ((pass, list) in other.commands) {
            if (list.isEmpty()) continue
            check(pass.order > executedThroughOrder) {
                "Cannot absorb pass '${pass.id}' (order=${pass.order}) after passes up to order=$executedThroughOrder have executed"
            }
            val target = commands.getOrPut(pass) { ArrayList() }
            for (command in list) {
                if (command.key != null && !claim(command.key)) continue
                target.add(Command(command.order, nextSequence++, command.key, command.run))
            }
        }
    }

    /** Transfers all buckets and commands that have not yet executed in this frame into [target]. */
    fun transferPendingTo(target: RenderFrame) {
        for (bucket in buckets.values) {
            if (bucket.isEmpty) continue
            if (bucket.passes.isEmpty() || bucket.passes.all { it.order > executedThroughOrder }) {
                bucket.transferTo(target)
            }
        }
        for ((pass, list) in commands) {
            if (list.isEmpty() || pass.order <= executedThroughOrder) continue
            val dst = target.commands.getOrPut(pass) { ArrayList() }
            for (command in list) {
                if (command.key != null && !target.claim(command.key)) continue
                dst.add(Command(command.order, target.nextSequence++, command.key, command.run))
            }
        }
    }

    fun clear() {
        buckets.values.forEach(RenderBucket::clear)
        commands.values.forEach(ArrayList<Command>::clear)
        claimed.clear()
        nextSequence = 0
        executedThroughOrder = Int.MIN_VALUE
    }
}

/** Holds the world pass's [RenderFrame], cleared after sky and drained after weather. */
object RenderFrames {
    val world = RenderFrame(isPreview = false)

    fun worldTarget(): RenderFrame? =
        world.takeIf { RenderManager.isWorldPass && !RenderManager.isShadowPass }

    fun clearWorld() = world.clear()
}
