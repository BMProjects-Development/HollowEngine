package ru.hollowhorizon.hollowengine.common.attachments.sync

import net.minecraft.nbt.CompoundTag

/**
 * Coordinates optimistic local scene edits with asynchronous server snapshots on the client.
 * While edits are in flight, incoming snapshots are deferred; once all edits are acknowledged,
 * only snapshots at least as recent as the last acknowledged server revision are applied.
 */
internal class SceneSyncGuard {
    private var lastSentSequence = 0
    private var ackedSequence = 0
    private var rejectedThroughSequence = 0
    private var minServerRevision = 0
    private var deferredState: CompoundTag? = null
    private var deferredRevision = 0
    private var inFlightTicks = 0

    val inFlight: Boolean get() = ackedSequence < lastSentSequence

    fun nextSequence(): Int {
        inFlightTicks = 0
        return ++lastSentSequence
    }

    fun receiveSync(state: CompoundTag, revision: Int): CompoundTag? {
        if (inFlight) {
            if (deferredState == null || revision >= deferredRevision) {
                deferredState = state.copy()
                deferredRevision = revision
            }
            return null
        }
        if (revision < minServerRevision) return null
        deferredState = null
        minServerRevision = revision
        return state
    }

    fun acknowledge(sequence: Int, serverRevision: Int): CompoundTag? {
        if (sequence > ackedSequence) ackedSequence = sequence
        if (serverRevision > minServerRevision) minServerRevision = serverRevision
        if (inFlight) {
            inFlightTicks = 0
            return null
        }
        inFlightTicks = 0
        val pending = deferredState
        deferredState = null
        return if (pending != null && deferredRevision >= minServerRevision) {
            minServerRevision = deferredRevision
            pending
        } else {
            null
        }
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
        deferredState = null
        inFlightTicks = 0
        return true
    }

    /** Safety valve when an edit packet never receives a reply (for example, revoked permissions). */
    fun tick(timeoutTicks: Int = DEFAULT_TIMEOUT_TICKS): CompoundTag? {
        if (!inFlight) {
            inFlightTicks = 0
            return null
        }
        if (++inFlightTicks < timeoutTicks) return null
        ackedSequence = lastSentSequence
        inFlightTicks = 0
        val pending = deferredState
        deferredState = null
        return if (pending != null && deferredRevision >= minServerRevision) {
            minServerRevision = deferredRevision
            pending
        } else {
            null
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_TICKS = 40
    }
}
