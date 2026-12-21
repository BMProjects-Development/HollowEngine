package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument.VisualCopy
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

internal enum class Pick { ADD, COPY, ORIGIN, REPLACE, REMOVE }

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
    var dialog by mutableStateOf<Pick?>(null)
        private set
    var subject by mutableStateOf<CutsceneLandmark?>(null)
        private set
    var pipette by mutableStateOf(false)
        private set
    var issues by mutableStateOf<List<String>>(emptyList())
        private set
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
        dismiss()
        BindingRequests.cancel(request)
        request = null
        rows = emptyMap()
        level = world
        denied = false
        if (world != null && (setup || keys.isNotEmpty())) refresh()
    }

    fun leave() {
        dismiss()
        paused = !valid
        observing = false
        enter(null)
        document.refresh(null)
    }

    fun refresh(extra: CutsceneLandmark? = null, after: (() -> Unit)? = null) {
        val world = level ?: return
        BindingRequests.cancel(request)
        val id = UUID.randomUUID().toString()
        request = id
        val query = (keys + listOfNotNull(extra)).distinct()
        BindingRequests.send(id, query, dialog != null || pipette) { reply ->
            if (world !== Minecraft.getInstance().level || request != id) return@send
            request = null
            denied = !reply.allowed
            rows = reply.entries.associateBy { it.key.uuid }
            document.refreshFromGame()
            after?.invoke()
        }
    }

    var pendingCopy by mutableStateOf<VisualCopy?>(null)
        private set

    fun configureCopy(copy: VisualCopy) {
        dialog = Pick.COPY
        pendingCopy = copy
        issues = emptyList()
    }

    fun show(mode: Pick, actor: CutsceneLandmark? = null, inWorld: Boolean = false) {
        pendingCopy = null
        subject = actor
        issues = emptyList()
        dialog = mode
        pipette = inWorld
        if (mode != Pick.REMOVE) refresh()
    }

    fun dismiss() {
        pendingCopy = null
        dialog = null
        subject = null
        pipette = false
        issues = emptyList()
    }

    fun hit(id: UUID?) {
        if (id == null) return dismiss()
        val key = rows[id]?.key ?: document.location?.landmarks?.get(id)?.key ?: return
        select(key)
    }

    fun select(key: CutsceneLandmark) {
        val mode = dialog ?: return
        val old = subject
        issues = emptyList()
        refresh(key) {
            if (dialog != mode || subject != old) return@refresh
            pipette = false
            val row = entry(key)
            val problem = problem(key)
            if (row == null || problem != null || mode != Pick.ORIGIN && row.source == null) {
                issues = listOf((problem ?: BindingProblem.INCOMPATIBLE).name.lowercase())
                return@refresh
            }
            if (old != null) {
                val bad = incompatible(old, row)
                if (bad.isNotEmpty()) {
                    issues = bad.map { "[${it.label}]: ${it.address.path.joinToString("/")}" }
                    return@refresh
                }
            }
            val asset = current
            if (mode == Pick.ADD && key in asset.participants) return@refresh dismiss()
            val next = when (mode) {
                Pick.ADD -> asset.copy(participants = asset.participants + key)
                Pick.COPY -> if (document.requestCopy(row)) return@refresh else null
                Pick.REPLACE -> if (old != null && old.kind == key.kind && key !in asset.participants)
                    asset.replaceParticipant(old, key, dependencies.getValue(old)) else null
                Pick.ORIGIN -> {
                    if (!requiresSetup) {
                        document.location?.landmarks?.get(key.uuid)?.let(document::preview)
                        return@refresh dismiss()
                    }
                    asset.copy(placement = CutscenePlacement(row.dimension, key,
                        if (asset.placement.reference == null) CutsceneBasis() else asset.placement.offset))
                }
                Pick.REMOVE -> null
            }
            if (next != null) change(next) else issues = listOf("incompatible")
        }
    }

    fun remove() {
        val key = subject ?: return
        if (key in current.participants) change(current.replaceParticipant(key, null, dependencies.getValue(key)))
    }

    fun change(asset: CutsceneAsset) {
        if (requiresSetup) {
            if (!setup) open()
            edit(asset)
        } else document.applyBindings(asset)
        dismiss()
    }

    fun open() {
        original = document.asset
        draft = original
        setup = true
    }

    val stale get() = setup && original != document.asset

    fun edit(asset: CutsceneAsset) {
        check(setup)
        draft = asset
    }

    fun finish(apply: Boolean) {
        if (apply) {
            if (!valid || loading || stale) return
            document.applyBindings(current)
        }
        dismiss()
        draft = null
        original = null
        setup = false
        if (level != null && keys.isNotEmpty()) refresh()
    }

    val editing get() = setup
}
