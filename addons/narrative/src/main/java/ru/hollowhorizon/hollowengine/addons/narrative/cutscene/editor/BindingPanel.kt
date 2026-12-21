package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen
import net.minecraft.world.phys.EntityHitResult
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.events.client.ScreenEvent
import java.util.UUID

private fun text(key: String) = (BINDINGS + key).lang

internal fun bindingAction() = HollowIdeProjectAction("cutscene_bindings", text("open"), CutsceneIcon) { context ->
    HollowIdeOverlay.openPath(context.path) { (it.document as? CutsceneSceneDocument)?.bindings?.open() }
}

internal object WorldSelection {
    private var pending: AutoCloseable? = null

    fun show(path: String) {
        val client = Minecraft.getInstance()
        if (client.level != null) return
        val parent = client.screen ?: TitleScreen()
        pending?.close()
        fun resume() {
            cancel()
            client.tell { HollowIdeOverlay.openPath(path) }
        }
        val opened = ScreenEvent.Open.register {
            if (it.screen === parent || it.screen is TitleScreen) resume()
        }
        val closed = ScreenEvent.Close.register {
            if (client.level != null && client.player != null) resume()
        }
        pending = AutoCloseable {
            opened.close()
            closed.close()
        }
        HollowIdeOverlay.collapse()
        client.setScreen(SelectWorldScreen(parent))
    }

    fun cancel() {
        pending?.close()
        pending = null
    }
}

private enum class Pick { ORIGIN, ADD, REPLACE, COPY }

@Composable
internal fun BindingPanel(file: HollowIdeOpenFile, document: CutsceneSceneDocument) {
    val session = document.bindings
    val asset = session.current
    val dimension = session.dimension
    var pick by remember(session) { mutableStateOf<Pick?>(null) }
    var subject by remember(session) { mutableStateOf<CutsceneLandmark?>(null) }
    var remove by remember(session) { mutableStateOf<CutsceneLandmark?>(null) }
    fun choose(mode: Pick, actor: CutsceneLandmark? = null) {
        pick = mode
        subject = actor
        remove = null
    }
    Column(id = "cutscene-bindings-panel", tags = listOf("cutscene-bindings"),
        modifier = Modifier.style("hollowengine-narrative:ui/styles/cutscene.hss")
            .size(100.percent, 100.percent).scrollable(horizontal = false)) {
        Section(text("title"), id = "bindings-head") {
            if (dimension == null) {
                Hint("hollowengine.gui.ide.cutscene.placement.no_world".lang)
                InspectorButton(text("world"), id = "bindings-world") { WorldSelection.show(file.path) }
            } else {
                Readonly("hollowengine.gui.ide.cutscene.placement.dimension".lang, dimension)
                if (session.loading) Hint(text("loading"))
                if (!session.allowed) Hint(text("denied"))
                if (!session.editing) InspectorButton(text("configure"), id = "bindings-configure") { session.open() }
                InspectorButton(text("refresh"), id = "bindings-refresh") { session.refresh() }
            }
            InspectorButton(text("close"), id = "bindings-close") { HollowIdeOverlay.closeFile(file) }
        }
        if (dimension == null) return@Column
        Section("hollowengine.gui.ide.cutscene.placement.title".lang, id = "bindings-origin", boxed = true) {
            val placement = asset.placement
            val reference = placement.reference
            if (reference == null) Label("hollowengine.gui.ide.cutscene.placement.map".lang)
            else BindingLabel(session, reference)
            if (placement.dimension != null && dimension != placement.dimension)
                Hint("hollowengine.gui.ide.cutscene.placement.wrong_dimension".lang("", placement.dimension))
            if (session.editing) {
                InspectorButton(text("here"), id = "bindings-here") {
                    currentMapPlacement()?.let { session.edit(asset.copy(placement = it)) }
                    pick = null
                }
                if (reference != null) placement.resolve(document.location).basis?.let { basis ->
                    InspectorButton("hollowengine.gui.ide.cutscene.placement.detach".lang, id = "bindings-detach") {
                        session.edit(asset.copy(placement = CutscenePlacement(dimension, offset = basis)))
                        pick = null
                    }
                }
                InspectorButton(text("origin"), id = "bindings-choose-origin") { choose(Pick.ORIGIN) }
            }
        }
        Section(text("actors"), id = "bindings-actors") {
            for (key in asset.participants) key(key.uuid) {
                Section(session.entry(key)?.label ?: key.uuid.toString(), id = "actor-${key.uuid}", boxed = true) {
                    BindingLabel(session, key)
                    val issues = session.entry(key)?.let { session.incompatible(key, it) }.orEmpty()
                    for (use in session.dependencies[key].orEmpty()) {
                        val path = use.address.path.joinToString("/")
                        Hint((if (use in issues) text("incompatible") else "") + path + " | " + use.label)
                    }
                    if (session.editing) {
                        InspectorButton(text("replace"), id = "replace-${key.uuid}") { choose(Pick.REPLACE, key) }
                        if (remove != key) InspectorButton(text("remove"), id = "remove-${key.uuid}") {
                            remove = key
                            pick = null
                        } else {
                            Hint(text("confirm"))
                            InspectorButton(text("delete"), id = "delete-${key.uuid}") {
                                session.edit(asset.replaceParticipant(key, null, session.dependencies.getValue(key)))
                                remove = null
                            }
                            InspectorButton(text("cancel"), id = "cancel-${key.uuid}") { remove = null }
                        }
                    }
                }
            }
            if (session.editing) InspectorButton(text("add"), id = "bindings-add") { choose(Pick.ADD) }
            if (session.editing && asset.placement.resolve(document.location).basis != null) {
                InspectorButton("hollowengine.gui.ide.objects.participant.copy".lang, id = "bindings-copy") { choose(Pick.COPY) }
            }
        }
        if (session.editing) {
            pick?.let { mode -> key(mode, subject) { Picker(session, mode, subject) { pick = null } } }
            if (session.stale) Hint(text("stale"))
            else if (session.valid && !session.loading) InspectorButton(text("apply"), id = "bindings-apply") {
                session.finish(true)
                pick = null
            }
            InspectorButton(text("cancel"), id = "bindings-cancel") {
                session.finish(false)
                pick = null
                remove = null
            }
        }
    }
}

@Composable
private fun BindingLabel(session: BindingSession, key: CutsceneLandmark) {
    val row = session.entry(key)
    val kind = "hollowengine.gui.ide.cutscene.placement.${key.kind.name.lowercase()}".lang
    Label("[$kind] ${row?.label.orEmpty()}: ${row?.dimension.orEmpty()}")
    Hint(key.uuid.toString())
    val problem = session.problem(key)
    if (problem != null) Hint(text(problem.name.lowercase()))
    else if (row?.state == BodyState.UNLOADED) Hint(text("unloaded"))
}

@Composable
private fun Picker(session: BindingSession, mode: Pick, old: CutsceneLandmark?, done: () -> Unit) {
    var search by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<UUID?>(null) }
    var missed by remember { mutableStateOf(false) }
    fun select(entry: BindingEntry) {
        selected = entry.key.uuid
        session.refresh(entry.key)
    }
    Section(text("choose"), id = "bindings-picker", boxed = true) {
        TextRow(text("search"), search, id = "bindings-search") { search = it }
        InspectorButton(text("pick"), id = "bindings-pick") {
            val hit = (Minecraft.getInstance().hitResult as? EntityHitResult)?.entity
            val row = session.entries.find { it.key.uuid == hit?.uuid }
            missed = row == null
            if (row != null) select(row)
        }
        if (missed) Hint(text("missed"))
        val asset = session.current
        val candidates = session.entries.filter { row ->
            (mode == Pick.ORIGIN || mode == Pick.COPY || asset.participants.none { it.uuid == row.key.uuid }) &&
                (old == null || row.key.kind == old.kind)
        }
        val row = candidates.find { it.key.uuid == selected }
        if (row != null) {
            BindingLabel(session, row.key)
            if (!session.loading && session.problem(row.key) == null) {
                val issues = if (old == null) emptyList() else session.incompatible(old, row)
                for ((address, label) in issues) Hint(text("incompatible") + label + " | " + address.path.joinToString("/"))
                if (mode != Pick.ORIGIN && row.source == null) Hint(text("incompatible"))
                else if (issues.isEmpty()) InspectorButton(text("use"), id = "bindings-use") {
                    session.edit(when (mode) {
                        Pick.ADD -> asset.copy(participants = asset.participants + row.key)
                        Pick.COPY -> session.copyOf(row) ?: return@InspectorButton
                        Pick.REPLACE -> asset.replaceParticipant(requireNotNull(old), row.key, session.dependencies.getValue(old))
                        Pick.ORIGIN -> asset.copy(placement = CutscenePlacement(row.dimension, row.key,
                            if (asset.placement.reference == null) CutsceneBasis() else asset.placement.offset))
                    })
                    done()
                }
            }
        }
        Column(modifier = Modifier.size(100.percent, 180.px).scrollable(horizontal = false)) {
            for (entry in candidates.sortedBy { it.label.lowercase() }) {
                val kind = "hollowengine.gui.ide.cutscene.placement.${entry.key.kind.name.lowercase()}".lang
                val label = "[$kind] ${entry.label}: ${entry.dimension}"
                if (!"$label ${entry.key.uuid}".contains(search.trim(), ignoreCase = true)) continue
                InspectorButton(label, id = "candidate-${entry.key.uuid}") { select(entry) }
                Hint(entry.key.uuid.toString())
            }
        }
    }
}
