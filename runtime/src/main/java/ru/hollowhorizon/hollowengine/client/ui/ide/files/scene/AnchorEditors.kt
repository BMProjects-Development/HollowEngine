package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.entity.ComponentEditors
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.client.ui.style.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.generated.Lang

internal fun ComponentEditors.registerAnchorEditors() {
    register(UiAnchor::class) {
        val ui = state.ui
        val target = current.refAddress("target")
        if (target != null && node.resolveAddress(target) == null) surfaceHint(Lang.Hollowengine.Gui.SceneUi.MISSING_TARGET.lang)
        Fields(exclude = setOf("targetPoint", "selfPoint"))
        KeepPosition(state)
        Button(Lang.Hollowengine.Gui.SceneUi.PICK.lang, "pick-$id", active = ui.targeting) {
            val source = UiHierarchy.surfaceOf(node) ?: state.root
            ui.switch(SurfaceMode.UI, source.address)
            ui.targeting = !ui.targeting
        }
        PointGrid(state, "$id-self", SurfaceHandle.SELF, current[UiAnchor::selfPoint]) {
            change(current.with(UiAnchor::selfPoint, it))
        }
        PointGrid(state, "$id-target", SurfaceHandle.TARGET, current[UiAnchor::targetPoint]) {
            change(current.with(UiAnchor::targetPoint, it))
        }
    }
    register(UiPivot::class) {
        KeepPosition(state)
        val item = state.ui.current?.layouts?.get(node.address)
        val pivot = SceneStyleModifiers.read(current, UiProps.Pivot) ?: UiTransformPivot.Center
        fun unit(v: UiLength, length: Float?) = if (v is UiLength.Percent) v.value
            else length?.takeIf { it > 0 }?.let { v.resolve(it) / it } ?: 0f
        PointGrid(state, "$id-pivot", SurfaceHandle.PIVOT,
            AnchorPoint(unit(pivot.x, item?.rect?.width), unit(pivot.y, item?.rect?.height))) {
            val next = pivot.copy(x = UiLength.Percent(it.x), y = UiLength.Percent(it.y))
            change(SceneStyleModifiers.write(current, UiProps.Pivot, next))
        }
    }
}

@Composable
private fun KeepPosition(state: SceneEditorState) {
    val ui = state.ui
    if (ui.mode == SurfaceMode.UI) ToggleRow(Lang.Hollowengine.Gui.SceneUi.KEEP.lang, ui.keep) { ui.keep = it }
}

@Composable
private fun PointGrid(state: SceneEditorState, id: String, kind: SurfaceHandle, value: AnchorPoint, change: (AnchorPoint) -> Unit) {
    val ui = state.ui
    val label = surfaceText(kind.name.lowercase())
    Row(tags = listOf("insp-input-row")) {
        Column(modifier = Modifier.gap(1.px)) {
            for (y in 0..2) Row(modifier = Modifier.gap(1.px)) {
                for (x in 0..2) {
                    val point = AnchorPoint(x / 2f, y / 2f)
                    Box(
                        id = "$id-$x-$y",
                        tags = if (point == value) listOf("insp-point", "active") else listOf("insp-point"),
                        modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
                            .tooltipOnHover("$label (${x * 50}% × ${y * 50}%)").onClick {
                                ui.edits.preferred = kind
                                change(point)
                                it.consume()
                            },
                    )
                }
            }
        }
        Column(modifier = Modifier.size(0.px).grow(1f).gap(2.px)) {
            if (kind != SurfaceHandle.PIVOT) {
                Text(label, id = "$id-handle", tags = listOf("insp-label"),
                    modifier = Modifier.input(hoverable = true, clickable = true).cursor(UiCursorShape.HAND)
                        .onClick { ui.edits.preferred = kind; it.consume() })
            }
            Row(modifier = Modifier.size(100.percent).gap(2.px)) {
                for (axis in listOf("X", "Y")) {
                    NumberField(
                        (if (axis == "X") value.x else value.y).toDouble(), "$id-$axis", axis,
                        min = 0.0, max = 1.0, step = 0.01, modifier = Modifier.size(0.px).grow(1f),
                        onGestureStart = { ui.edits.preferred = kind },
                    ) {
                        change(if (axis == "X") value.copy(x = it.toFloat()) else value.copy(y = it.toFloat()))
                    }
                }
            }
        }
    }
}
