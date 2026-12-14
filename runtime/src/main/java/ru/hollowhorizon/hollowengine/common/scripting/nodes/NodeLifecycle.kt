package ru.hollowhorizon.hollowengine.common.scripting.nodes

import kotlinx.coroutines.*

/**
 * Game-thread-owned replacement of a node after its old scope, including `onStop`, completes.
 * [changed] fires on the game thread whenever a node starts or finishes stopping or waiting. It may run
 * inside `cancel`, so it must only schedule work.
 */
internal class NodeLifecycle<K : Any>(
    private val changed: () -> Unit = {},
    private val scope: () -> CoroutineScope,
) {
    private val stopping = mutableMapOf<K, Job>()
    private val pending = mutableMapOf<K, Job>()

    fun pendingPaths(): Set<K> = pending.activePaths()
    fun stoppingPaths(): Set<K> = stopping.activePaths()

    fun isPending(path: K): Boolean = pending[path]?.isCompleted == false
    fun isStopping(path: K): Boolean = stopping[path]?.isCompleted == false

    fun cancelStart(path: K) {
        removeCompleted()
        pending.remove(path)?.cancel()
    }

    fun stop(path: K, job: Job, completion: Job = job) {
        cancelStart(path)
        if (!completion.isCompleted) {
            stopping[path] = completion
            completion.notifyOnCompletion()
        }
        job.cancel()
    }

    fun start(path: K, start: () -> Unit) {
        cancelStart(path)
        if (!scope().isActive) return
        val previous = stopping[path]?.takeUnless { it.isCompleted }
        if (previous == null) {
            stopping.remove(path)
            start()
            return
        }

        val next = scope().launch(start = CoroutineStart.LAZY) {
            previous.join()
            ensureActive()
            stopping.remove(path, previous)
            pending.remove(path)
            start()
        }
        pending[path] = next
        next.notifyOnCompletion()
        next.start()
        changed()
    }

    /** A node's last child may finish on a worker thread; the notification still belongs to the game thread. */
    private fun Job.notifyOnCompletion() {
        val owner = scope()
        invokeOnCompletion {
            owner.launch {
                removeCompleted()
                changed()
            }
        }
    }

    private fun MutableMap<K, Job>.activePaths(): Set<K> {
        removeCompleted()
        return keys.toSet()
    }

    private fun removeCompleted() {
        stopping.entries.removeAll { it.value.isCompleted }
        pending.entries.removeAll { it.value.isCompleted }
    }
}
