package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import kotlin.math.atan2

private const val KEY = "hollowengine.gui.ide.cutscene.placement."

@Composable
internal fun PlacementInspector(document: CutsceneSceneDocument) {
    val location = document.location
    InspectorButton((BINDINGS + "title").lang, id = "cutscene-bindings") { document.bindings.open() }
    ToggleRow("hollowengine.gui.ide.cutscene.player_background".lang, document.previewWorldBackground) {
        document.setPlayerBackground(it)
    }
    val current = document.placement
    val trial = document.trial
    val reference = document.shown.reference
    val choices = location?.landmarks.orEmpty()
    val name = reference?.let { choices[it.uuid]?.name ?: it.uuid.toString() } ?: "${KEY}map".lang
    var expanded by remember(document) { mutableStateOf(false) }
    Section("${KEY}title".lang, id = "cutscene-placement") {
        UiDropdown("cutscene-origin", name, expanded, {
            if (it) document.refreshFromGame()
            expanded = it
        }, buildList {
            add(UiDropdownItem("${KEY}map".lang, mark = UiMenuParts.radio(reference == null),
                enabled = current.resolve(location).basis != null && location != null) {
                document.previewMap()
            })
            for (target in choices.values.sortedBy { it.name.lowercase() }) {
                val kind = "$KEY${target.key.kind.name.lowercase()}".lang
                add(UiDropdownItem(target.name, mark = UiMenuParts.radio(reference == target.key),
                    tail = UiMenuParts.shortcut("$kind (${target.key.uuid.toString().take(8)})")) {
                    document.preview(target)
                })
            }
        })
        document.shown.dimension?.let { Readonly("${KEY}dimension".lang, it) }
        if (trial != null) {
            Readonly("${KEY}preview".lang, name)
            if (trial.resolve(location).basis != null) {
                if (reference != null) InspectorButton("${KEY}apply".lang, id = "origin-apply") {
                    document.commit(reference, preserveWorld = false)
                }
                if (current.resolve(location).basis != null) {
                    val action = if (reference == null) "detach" else "keep"
                    InspectorButton("$KEY$action".lang, id = "origin-keep") {
                        document.commit(reference, preserveWorld = true)
                    }
                }
            }
            InspectorButton("${KEY}return".lang, id = "origin-return", onClick = document::resetPreview)
        } else {
            if (current.reference == null) {
                val offset = current.offset
                NumberRow(CutsceneLang.ORIGIN_X.lang, offset.x, id = "map-x") { document.updateMap(offset.copy(x = it), "x") }
                NumberRow(CutsceneLang.ORIGIN_Y.lang, offset.y, id = "map-y") { document.updateMap(offset.copy(y = it), "y") }
                NumberRow(CutsceneLang.ORIGIN_Z.lang, offset.z, id = "map-z") { document.updateMap(offset.copy(z = it), "z") }
                val forward = Vec3f.Z_AXIS.rotateBy(offset.rotation)
                val yaw = Math.toDegrees(atan2(-forward.x, forward.z).toDouble()).toFloat()
                NumberRow(CutsceneLang.ORIGIN_YAW.lang, yaw, id = "map-yaw", step = 1f) { next ->
                    val turn = QuatF((yaw - next).deg, Vec3f.Y_AXIS)
                    document.updateMap(offset.copy(rotation = (turn * offset.rotation).normed()), "yaw")
                }
            }
            if (location != null) InspectorButton(CutsceneLang.ORIGIN_MOVE_HERE.lang,
                id = "map-here", onClick = document::moveToPlayer)
        }
    }
}
