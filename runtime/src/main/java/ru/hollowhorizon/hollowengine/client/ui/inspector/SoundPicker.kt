package ru.hollowhorizon.hollowengine.client.ui.inspector

import androidx.compose.runtime.*
import org.lwjgl.glfw.GLFW
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiTextOverflow
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.generated.Lang

internal class SoundPickerRequest(
    title: String, candidates: List<String>, current: String, val playback: SoundPlayback, onPick: (String) -> Unit,
) : InspectorAssetRequest(title, candidates, current, onPick)

internal fun InspectorHost.pickSound(
    title: String, current: String = "", playback: SoundPlayback = SoundPlayback(), onPick: (String) -> Unit,
) {
    pickAsset(SoundPickerRequest(title.ifBlank { Lang.Hollowengine.Gui.Inspector.Sound.PICK.lang },
        soundCandidates(this), current.removePrefix("event:"), playback, onPick))
}

private const val LANG = "hollowengine.gui.inspector.sound."

@Composable
internal fun SoundPickerDialog(request: SoundPickerRequest, onClose: () -> Unit) = key(request) {
    val audition = rememberSoundAudition()
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf("all") }
    val entries = remember {
        val (events, files) = request.candidates.partition { SoundSource.parse(it) is SoundSource.Event }
        linkedMapOf("all" to request.candidates, "files" to files, "events" to events)
    }
    val shown = remember(tab, query) {
        val term = query.trim()
        val values = entries.getValue(tab)
        if (term.isEmpty()) values else values.filter { it.contains(term, ignoreCase = true) }
    }
    fun choose(path: String) {
        request.onPick(path)
        onClose()
    }
    val viewport = LocalUiViewport.current
    InspectorDialog("sound-picker", request.title, minOf(420f, viewport.width - 16f), onClose) {
        Row(tags = listOf("registry-picker-tabs")) {
            for ((name, values) in entries) {
                val label = (LANG + name).lang
                Button("$label  ${values.size}", id = "sound-tab-$name", active = name == tab) {
                    tab = name
                    audition.stop()
                }
            }
        }
        Row(tags = listOf("insp-search")) {
            Image(InspectorIcons.SEARCH, tags = listOf("insp-search-icon"))
            TextField(
                value = query, id = "sound-search", placeholder = (LANG + "search").lang, fontSize = 9f,
                onChange = {
                    query = it
                    if (audition.current?.contains(it, ignoreCase = true) == false) audition.stop()
                }, tags = listOf("insp-input", "flat"),
                modifier = Modifier.size(0.px, UiLength.Fit).grow(1f).onKeyInput { event ->
                    if (event.key == GLFW.GLFW_KEY_ESCAPE) {
                        onClose()
                        event.consume()
                    } else if (event.key == GLFW.GLFW_KEY_ENTER || event.key == GLFW.GLFW_KEY_KP_ENTER) {
                        shown.firstOrNull()?.let(::choose)
                        event.consume()
                    }
                },
            )
        }
        val focus = LocalUiFocusRequester.current
        LaunchedEffect(Unit) { focus.request("sound-search") }
        val listSize = Modifier.size(100.percent, (viewport.height - 180f).coerceIn(60f, 290f).px)
        if (shown.isEmpty()) Text(InspectorLang.nothingFound, tags = listOf("insp-hint"), modifier = listSize)
        else key(tab, query) {
            LazyColumn(id = "sound-results", modifier = listSize, tags = listOf("registry-picker-list")) {
                items(shown, key = { it }) { path ->
                    val playing = audition.current == path
                    Row(
                        id = "sound-row-$path",
                        tags = listOfNotNull("dropdown-item", "sound-row", "selected".takeIf { path == request.current || playing }),
                        modifier = Modifier.size(100.percent, 22.px).alignItems(vertical = UiAlign.CENTER)
                            .input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND).tooltipOnHover(path).onClick {
                                if (it.button == GLFW.GLFW_MOUSE_BUTTON_LEFT) choose(path)
                                it.consume()
                            },
                    ) {
                        IconButton(
                            if (playing) STOP_ICON else PLAY_ICON,
                            (LANG + if (playing) "stop" else "listen").lang,
                            id = "sound-listen-$path", active = playing, iconSize = 11f,
                        ) { audition.toggle(path, request.playback) }
                        Text(path, modifier = Modifier.size(0.px, UiLength.Fit).grow(1f)
                            .textOverflow(UiTextOverflow.DOTS))
                    }
                }
            }
        }
    }
}
