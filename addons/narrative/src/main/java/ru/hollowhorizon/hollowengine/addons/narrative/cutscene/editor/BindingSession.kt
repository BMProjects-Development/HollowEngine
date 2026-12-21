package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.*
import java.util.UUID

internal const val BINDINGS = "hollowengine.gui.ide.cutscene.bindings."

/** Requests belong to one open tab and one client level. Late replies cannot repair a different world. */
internal object BindingRequests {
    private val callbacks = mutableMapOf<String, (BindingReply) -> Unit>()

    fun receive(reply: BindingReply) {
        callbacks.remove(reply.request)?.invoke(reply)
    }

    fun cancel(id: String?) {
        if (id != null) callbacks.remove(id)
    }

    fun send(id: String, keys: List<CutsceneLandmark>, all: Boolean, accept: (BindingReply) -> Unit) {
        callbacks[id] = accept
        BindingQuery(id, keys, all).send()
    }
}

internal enum class BindingProblem { MISSING, DEAD, DIMENSION, INCOMPATIBLE, DENIED, LOADING }

internal fun BindingEntry?.problem(key: CutsceneLandmark, dimension: String): BindingProblem? = when {
    this == null -> BindingProblem.MISSING
    this.key != key || state == BodyState.INVALID -> BindingProblem.INCOMPATIBLE
    state == BodyState.DEAD -> BindingProblem.DEAD
    this.dimension != dimension -> BindingProblem.DIMENSION
    basis == null -> BindingProblem.INCOMPATIBLE
    else -> null
}

internal class BindingSession(private val document: CutsceneSceneDocument) {
    private var observing by mutableStateOf(false)
    private var paused by mutableStateOf(false)
    private var level: ClientLevel? = null
    private var request by mutableStateOf<String?>(null)
    private var setup by mutableStateOf(false)
    private var denied by mutableStateOf(false)
    private var rows by mutableStateOf<Map<UUID, BindingEntry>>(emptyMap())
    private var original by mutableStateOf<CutsceneAsset?>(null)
    private var draft by mutableStateOf<CutsceneAsset?>(null)
    val current get() = draft ?: document.asset
    val entries get() = rows.values
    val loading get() = request != null
    val allowed get() = !denied
    val dimension get() = document.location?.dimension
    private val keys get() = draft?.let { listOfNotNull(it.placement.reference) + it.participants }
        ?: (listOfNotNull(document.placement.reference) + document.settings.participants)
    val dependencies by derivedStateOf {
        val asset = current
        asset.participants.associateWith { asset.dependencies(it.uuid) }
    }
    fun entry(key: CutsceneLandmark) = rows[key.uuid]

    fun problem(key: CutsceneLandmark): BindingProblem? {
        if (denied) return BindingProblem.DENIED
        val row = entry(key)
        if (loading && row?.basis == null) return BindingProblem.LOADING
        return row.problem(key, dimension.orEmpty())
    }

    fun incompatible(key: CutsceneLandmark, replacement: BindingEntry): List<BindingUse> =
        dependencies[key].orEmpty().filter {
            it.sharedPlacement != null && key != replacement.key || !it.compatible(replacement, entry(key))
        }

    val valid by derivedStateOf {
        val here = dimension
        val placement = draft?.placement ?: document.placement
        val participants = draft?.participants ?: document.settings.participants
        here != null && (placement.dimension == null || placement.dimension == here) &&
            keys.all { problem(it) == null } &&
            participants.all { key -> entry(key)?.let { incompatible(key, it).isEmpty() } == true }
    }
    val requiresSetup get() = setup || !valid
    val blocked get() = setup || paused || observing && !valid

    fun observe() {
        observing = true
        paused = false
    }

    fun invalidateBindings() {
        if (!setup && level != null && keys.any { entry(it)?.basis == null }) refresh()
    }

    fun uses(id: UUID) = keys.any { it.uuid == id }

    fun location(world: ClientLevel): CutsceneLocation {
        val local = CutsceneLandmarks.capture(world)
        val merged = local.landmarks.toMutableMap()
        for (row in entries) {
            val pose = row.basis ?: continue
            if (row.problem(row.key, local.dimension) == null)
                merged.putIfAbsent(row.key.uuid, LoadedLandmark(row.key, row.label, pose))
        }
        return local.copy(landmarks = merged)
    }

    fun enter(world: ClientLevel?) {
        BindingRequests.cancel(request)
        request = null
        rows = emptyMap()
        level = world
        denied = false
        if (world != null && (setup || keys.isNotEmpty())) refresh()
    }

    fun leave() {
        paused = !valid
        observing = false
        enter(null)
        document.refresh(null)
    }

    fun refresh(extra: CutsceneLandmark? = null) {
        val world = level ?: return
        BindingRequests.cancel(request)
        val id = UUID.randomUUID().toString()
        request = id
        val query = (keys + listOfNotNull(extra)).distinct()
        BindingRequests.send(id, query, setup) { reply ->
            if (world !== Minecraft.getInstance().level || request != id) return@send
            request = null
            denied = !reply.allowed
            rows = reply.entries.associateBy { it.key.uuid }
            document.refreshFromGame()
        }
    }

    fun open() {
        original = document.asset
        draft = original
        setup = true
        refresh()
    }

    val stale get() = setup && original != document.asset

    fun edit(asset: CutsceneAsset) {
        check(setup)
        draft = asset
    }

    fun copyOf(row: BindingEntry) = document.withCopy(current, row)

    fun finish(apply: Boolean) {
        if (apply) {
            if (!valid || loading || stale) return
            document.applyBindings(current)
        }
        draft = null
        original = null
        setup = false
        if (level != null && keys.isNotEmpty()) refresh()
    }

    val editing get() = setup
}
