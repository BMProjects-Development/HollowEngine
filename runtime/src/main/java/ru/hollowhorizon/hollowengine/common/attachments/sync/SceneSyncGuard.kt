package ru.hollowhorizon.hollowengine.common.attachments.sync

/** Keeps field batches in order while optimistic edits await confirmation. A newer tree supersedes older batches. */
internal class SceneSyncGuard {
    private var lastSentSequence = 0
    private var ackedSequence = 0
    private var rejectedThroughSequence = 0
    private var minServerRevision = 0
    private val deferred = ArrayDeque<Pair<Int, SceneSyncUpdate>>()
    private var inFlightTicks = 0

    val inFlight: Boolean get() = ackedSequence < lastSentSequence

    fun nextSequence(): Int {
        inFlightTicks = 0
        return ++lastSentSequence
    }

    fun receiveSync(state: SceneSyncUpdate, revision: Int): SceneSyncUpdate? {
        if (revision < minServerRevision || revision < (deferred.lastOrNull()?.first ?: 0)) return null
        if (inFlight) {
            if (state.nodes != null) deferred.clear()
            deferred.addLast(revision to state)
            return null
        }
        minServerRevision = revision
        return state
    }

    fun acknowledge(sequence: Int, serverRevision: Int): SceneSyncUpdate? {
        if (sequence > ackedSequence) ackedSequence = sequence
        if (serverRevision > minServerRevision) minServerRevision = serverRevision
        if (inFlight) {
            inFlightTicks = 0
            return null
        }
        inFlightTicks = 0
        return drain()
    }

    /**
     * Records a server rejection and returns whether the client should reconcile to the server state.
     * Trailing rejections for pipelined edits already rolled back by an earlier rejection return false.
     */
    fun reject(sequence: Int, serverRevision: Int): Boolean {
        if (sequence > 0 && sequence <= rejectedThroughSequence) return false
        rejectedThroughSequence = maxOf(rejectedThroughSequence, lastSentSequence)
        ackedSequence = maxOf(ackedSequence, lastSentSequence)
        if (serverRevision > minServerRevision) minServerRevision = serverRevision
        deferred.clear()
        inFlightTicks = 0
        return true
    }

    /** Safety valve when an edit packet never receives a reply (for example, revoked permissions). */
    fun tick(timeoutTicks: Int = DEFAULT_TIMEOUT_TICKS): SceneSyncUpdate? {
        if (!inFlight) {
            inFlightTicks = 0
            return null
        }
        if (++inFlightTicks < timeoutTicks) return null
        ackedSequence = lastSentSequence
        inFlightTicks = 0
        return drain()
    }

    private fun drain(): SceneSyncUpdate? {
        while (deferred.isNotEmpty() && deferred.first().first < minServerRevision) deferred.removeFirst()
        if (deferred.isEmpty()) return null
        minServerRevision = deferred.last().first
        val first = deferred.removeFirst().second
        if (deferred.isEmpty()) return first
        val components = first.components.toMutableList()
        val fields = first.fields.toMutableList()
        for ((_, update) in deferred) {
            for (change in update.components) {
                if (change.enabled == null) fields.removeAll { it.target == change.target && it.id == change.id }
                components += change
            }
            fields += update.fields
        }
        deferred.clear()
        return first.copy(components = components, fields = fields)
    }

    companion object {
        const val DEFAULT_TIMEOUT_TICKS = 40
    }
}
