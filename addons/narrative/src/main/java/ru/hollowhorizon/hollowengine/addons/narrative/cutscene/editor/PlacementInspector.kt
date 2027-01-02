package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Lang
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiTextOverflow
import ru.hollowhorizon.hollowengine.client.ui.widgets.Button
import ru.hollowhorizon.hollowengine.client.ui.widgets.tooltipOnHover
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
    ToggleRow(Lang.Hollowengine.Gui.Ide.Cutscene.PLAYER_BACKGROUND.lang, document.previewWorldBackground) {
        document.setPlayerBackground(it)
    }
    val current = document.placement
    val trial = document.trial
    val reference = document.shown.reference
    val choices = location?.landmarks.orEmpty()
    val name = reference?.let { choices[it.uuid]?.name ?: it.uuid.toString() } ?: Lang.Hollowengine.Gui.Ide.Cutscene.Placement.MAP.lang
    val session = document.bindings
    Section(Lang.Hollowengine.Gui.Ide.Cutscene.Placement.TITLE.lang, id = "cutscene-placement") {
        Row(tags = listOf("insp-input-row", "insp-compact-actions")) {
            Button(bindingText("zero"), id = "map-zero", onClick = document::resetOrigin)
            Button(bindingText("here"), id = "map-here", onClick = document::moveToPlayer)
            Button(bindingText("origin"), id = "pick-origin") { session.show(Pick.ORIGIN) }
            InspectorIconButton(Pipette, bindingText("pick"), "pipette-origin") { session.show(Pick.ORIGIN, inWorld = true) }
        }
        if (reference != null && trial == null) {
            Text(name, tags = listOf("insp-label"), modifier = Modifier.size(100.percent).textWrap(false)
                .textOverflow(UiTextOverflow.DOTS).tooltipOnHover(name))
            InspectorButton(Lang.Hollowengine.Gui.Ide.Cutscene.Placement.DETACH.lang, id = "origin-map") { document.commit(null, true) }
        }
        if (trial != null) {
            Readonly(Lang.Hollowengine.Gui.Ide.Cutscene.Placement.PREVIEW.lang, name)
            if (trial.resolve(location).basis != null) {
                if (reference != null) InspectorButton(Lang.Hollowengine.Gui.Ide.Cutscene.Placement.APPLY.lang, id = "origin-apply") {
                    document.commit(reference, preserveWorld = false)
                }
                if (current.resolve(location).basis != null) {
                    val action = if (reference == null) "detach" else "keep"
                    InspectorButton("$KEY$action".lang, id = "origin-keep") {
                        document.commit(reference, preserveWorld = true)
                    }
                }
            }
            InspectorButton(Lang.Hollowengine.Gui.Ide.Cutscene.Placement.RETURN.lang, id = "origin-return", onClick = document::resetPreview)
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
        }
    }
}
