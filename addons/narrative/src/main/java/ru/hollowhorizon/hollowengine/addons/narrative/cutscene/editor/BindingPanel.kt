package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.TitleScreen
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Assets
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Lang
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiTextOverflow
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.events.client.ScreenEvent
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Assets as CoreAssets

internal fun bindingText(key: String) = (BINDINGS + key).lang

internal const val Pipette = Assets.HollowengineNarrative.Textures.Gui.Icons.PIPETTE_ID
internal const val BindingStyle = Assets.HollowengineNarrative.Ui.Styles.CUTSCENE_ID
private const val Reload = CoreAssets.Hollowengine.Textures.Gui.Icons.RELOAD_ID

internal fun BindingSession.actions(id: UUID?) = buildList {
    val subject = current.participants.find { it.uuid == id }
    if (subject == null) {
        add(UiDropdownItem(bindingText("add")) { show(Pick.ADD) })
        add(UiDropdownItem(bindingText("pick"), mark = UiMenuParts.icon(Pipette)) { show(Pick.ADD, inWorld = true) })
        add(UiDropdownItem(bindingText("copy")) { show(Pick.COPY) })
    } else {
        add(UiDropdownItem(bindingText("replace")) { show(Pick.REPLACE, subject) })
        add(UiDropdownItem(bindingText("remove"), mark = UiMenuParts.icon(CoreAssets.Hollowengine.Textures.Gui.Icons.Actions.DELETE_ID)) {
            show(Pick.REMOVE, subject)
        })
    }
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

@Composable
internal fun BindingPanel(document: CutsceneSceneDocument) {
    val session = document.bindings
    val asset = session.current
    val here = session.dimension
    Column(id = "binding-repair", tags = listOf("cutscene-bindings"),
        modifier = Modifier.style(BindingStyle).size(100.percent, 100.percent).scrollable(horizontal = false)) {
        if (here == null) {
            Hint(Lang.Hollowengine.Gui.Ide.Cutscene.Placement.NO_WORLD.lang)
            Button(bindingText("world"), id = "bindings-world") { WorldSelection.show(document.filePath) }
            return@Column
        }
        if (session.loading && !session.editing) {
            Hint(bindingText("loading"))
            return@Column
        }
        Row(tags = listOf("binding-bar")) {
            Label(bindingText("repair"))
            IconButton(Reload, bindingText("refresh"), id = "repair-refresh") { session.refresh() }
        }
        if (!session.allowed) Hint(bindingText("denied"))
        val placement = asset.placement
        if (placement.dimension != null && placement.dimension != here ||
            placement.reference?.let { session.problem(it) } != null) {
            Section(Lang.Hollowengine.Gui.Ide.Cutscene.Placement.TITLE.lang, boxed = true) {
                if (placement.dimension != here) Hint(Lang.Hollowengine.Gui.Ide.Cutscene.Placement.WRONG_DIMENSION.lang("", placement.dimension.orEmpty()))
                placement.reference?.let { key -> session.problem(key)?.let { Hint(bindingText(it.name.lowercase())) } }
                Row(tags = listOf("binding-bar")) {
                    Button(bindingText("zero"), id = "repair-zero") { session.change(asset.copy(placement = CutscenePlacement(here))) }
                    Button(bindingText("here"), id = "repair-player") {
                        currentMapPlacement()?.let { session.change(asset.copy(placement = it)) }
                    }
                    Button(bindingText("origin"), id = "repair-origin") { session.show(Pick.ORIGIN) }
                }
            }
        }
        for (actor in asset.participants) {
            val row = session.entry(actor)
            val bad = session.problem(actor)
            val broken = row?.let { session.incompatible(actor, it) }.orEmpty()
            if (bad == null && broken.isEmpty()) continue
            Section(row?.label ?: actor.uuid.toString(), boxed = true) {
                Hint(bindingText((bad ?: BindingProblem.INCOMPATIBLE).name.lowercase()))
                for (use in broken.ifEmpty { session.dependencies[actor].orEmpty() }) Hint(use.description())
                Row(tags = listOf("binding-bar")) {
                    Button(bindingText("replace"), id = "repair-replace-${actor.uuid}") { session.show(Pick.REPLACE, actor) }
                    Button(bindingText("remove"), id = "repair-remove-${actor.uuid}") { session.show(Pick.REMOVE, actor) }
                }
            }
        }
        if (session.editing) {
            if (session.stale) Hint(bindingText("stale"))
            Row(tags = listOf("binding-bar")) {
                Button(bindingText("cancel"), id = "repair-cancel") { session.finish(false) }
                Button(bindingText("apply"), id = "repair-apply", kind = UiButtonKind.PRIMARY,
                    enabled = session.valid && !session.loading && !session.stale) { session.finish(true) }
            }
        }
    }
}

private fun BindingUse.description() = (address.path + label).joinToString(" / ")

@Composable
internal fun BindingDialogs(document: CutsceneSceneDocument) {
    val session = document.bindings
    val mode = session.dialog ?: return
    if (session.pipette) return
    val viewport = LocalUiViewport.current
    val removal = mode == Pick.REMOVE
    val copy = session.pendingCopy
    Popup(anchorBounds = viewport, alignment = UiPopupAlignment.Centered, id = "binding-dialog",
        tags = listOf("dropdown-popup"), layer = 100, modal = true, onDismiss = session::dismiss) {
        if (copy != null) {
            key(copy) { CopyOptions(document, copy.suggestedName, viewport.width) }
            return@Popup
        }
        Column(tags = listOf("binding-modal"), modifier = Modifier.style(BindingStyle)
            .size(minOf(if (removal) 300f else 428f, viewport.width * 0.9f).px, UiLength.Fit)) {
            Row(tags = listOf("binding-bar")) {
                Text(bindingText(mode.name.lowercase()), tags = listOf("binding-title"), modifier = Modifier.grow(1f))
                if (!removal) IconButton(Reload, bindingText("refresh"), id = "picker-refresh") { session.refresh() }
            }
            if (removal) {
                val actor = session.subject ?: return@Column
                Label(session.entry(actor)?.label ?: actor.uuid.toString())
                Hint(bindingText("confirm"))
                val uses = session.dependencies[actor].orEmpty()
                if (uses.isNotEmpty()) Column(modifier = Modifier.size(100.percent, UiLength.Fit)
                    .maxSize(height = (viewport.height * 0.36f).px).scrollable(horizontal = false)) {
                    uses.forEach { Hint(it.description()) }
                }
            } else Picker(session, mode)
            Row(tags = listOf("binding-bar")) {
                Box(modifier = Modifier.grow(1f))
                Button(bindingText("cancel"), id = "picker-cancel", onClick = session::dismiss)
                if (removal) Button(bindingText("delete"), id = "picker-delete", kind = UiButtonKind.DANGER, onClick = session::remove)
            }
        }
    }
}

@Composable
private fun CopyOptions(document: CutsceneSceneDocument, suggestedName: String, width: Float) {
    val session = document.bindings
    var name by remember { mutableStateOf(suggestedName) }
    var hide by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    val focus = LocalUiFocusRequester.current
    LaunchedEffect(Unit) { focus.request("copy-name") }
    Column(tags = listOf("binding-modal"), modifier = Modifier.style(BindingStyle).size(minOf(320f, width * 0.9f).px)) {
        Text(bindingText("copy"), tags = listOf("binding-title"))
        TextRow(bindingText("copy_name"), name, id = "copy-name") {
            name = it
            failed = false
        }
        ToggleRow(bindingText("hide_original"), hide, hint = bindingText("hide_hint")) { hide = it }
        if (session.current.participants.any { it.uuid == session.pendingCopy?.original }) Hint(bindingText("copy_bound"))
        val valid = document.canInsertCopy(name)
        if (!valid && name.isNotBlank()) Hint(bindingText("name_taken"))
        if (failed) Hint(bindingText("incompatible"))
        Row(tags = listOf("binding-bar")) {
            Box(modifier = Modifier.grow(1f))
            Button(bindingText("cancel"), id = "copy-cancel", onClick = session::dismiss)
            Button(bindingText("create_copy"), id = "copy-confirm", kind = UiButtonKind.PRIMARY, enabled = valid) {
                failed = !document.confirmCopy(name, hide)
            }
        }
    }
}

@Composable
private fun Picker(session: BindingSession, mode: Pick) {
    var search by remember(mode) { mutableStateOf("") }
    val asset = session.current
    val rows = session.entries.filter { row ->
        row.dimension == session.dimension && row.state != BodyState.DEAD &&
            (mode == Pick.ORIGIN || mode == Pick.COPY || row.key !in asset.participants) &&
            (session.subject == null || row.key.kind == session.subject?.kind) &&
            "${row.label} ${row.key.uuid}".contains(search.trim(), ignoreCase = true)
    }.sortedBy { it.label.lowercase() }
    TextRow(bindingText("search"), search, id = "picker-search") { search = it }
    val focus = LocalUiFocusRequester.current
    LaunchedEffect(mode) { focus.request("picker-search") }
    if (session.loading) Hint(bindingText("loading"))
    else if (!session.allowed) Hint(bindingText("denied"))
    else if (rows.isEmpty()) Hint(bindingText("empty"))
    for (issue in session.issues.take(3)) Hint(if (issue in BindingProblem.entries.map { it.name.lowercase() }) bindingText(issue) else issue)
    Column(modifier = Modifier.size(100.percent, UiLength.Fit).maxSize(height = (LocalUiViewport.current.height * 0.48f).px)
        .scrollable(horizontal = false)) {
        for (kind in LandmarkKind.entries) {
            val group = rows.filter { it.key.kind == kind }
            if (group.isEmpty()) continue
            Section(bindingText(if (kind == LandmarkKind.NPC) "npcs" else "objects"), id = "picker-$kind") {
                PillFlow {
                    for (row in group) InlineWidget(id = "choice-${row.key.uuid}", tags = listOf("binding-card"),
                        modifier = Modifier.size(95.px, 72.px).cursor(UiCursorShape.HAND)
                            .tooltipOnHover("${row.label}\n${row.key.uuid}")
                            .input(hoverable = true, clickable = true).onClick {
                                if (!session.loading) session.select(row.key)
                                it.consume()
                            }) {
                        Column(modifier = Modifier.size(100.percent, 100.percent).alignItems(horizontal = UiAlign.CENTER)) {
                            val entity = row.networkId
                            if (entity != null) Box(modifier = Modifier.size(46.px, 46.px).entity(entity))
                            else Image(CoreAssets.Hollowengine.Textures.Gui.Icons.Vfx.NODE_CUBE_ID, modifier = Modifier.size(46.px, 46.px))
                            Text(row.label, modifier = Modifier.size(100.percent).textWrap(false).textOverflow(UiTextOverflow.DOTS))
                        }
                    }
                }
            }
        }
    }
}
