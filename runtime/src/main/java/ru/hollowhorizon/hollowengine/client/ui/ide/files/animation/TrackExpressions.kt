package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.Text
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.ExpressionField
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.AnimProperty
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.DiscretePropertyType
import ru.hollowhorizon.hollowengine.client.ui.inspector.CollapsibleSection
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIcons
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdown
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.ui.inspector.driverText
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress

@Composable
internal fun AnimationTimelineSession.BoneExpressions(address: SceneAddress) {
    Expressions(boneKey(address), { listing.touchBone(address) }) {
        NodeTrackProperty.entries.mapNotNull { tracks.propertyOf(boneId(address, it)) }
    }
}

@Composable
internal fun AnimationTimelineSession.ComponentExpressions(key: AnimationComponentKey) {
    Expressions(componentKey(key), { listing.touchComponent(key) }) {
        tracks.fieldTargets.mapNotNull { (id, target) ->
            tracks.propertyOf(id)?.takeIf { target.first == key && it.type !is DiscretePropertyType }
        }
    }
}

@Composable
private fun AnimationTimelineSession.Expressions(
    id: String, reveal: () -> Unit, properties: () -> List<AnimProperty<*>>,
) {
    if (document.readOnly) return
    var expanded by remember(id) { mutableStateOf(false) }
    var selected by remember(id) { mutableStateOf<String?>(null) }
    val tracks = properties()
    val active = tracks.filter { it.curves.any { channel -> channel.expression.isNotBlank() } }
    val title = driverText("tracks") + if (active.isEmpty()) "" else " (${active.size})"
    CollapsibleSection(title, expanded, "expression-$id", onToggle = {
        if (!expanded) reveal()
        expanded = !expanded
    }) {
        val track = tracks.find { it.id == selected } ?: active.firstOrNull() ?: tracks.firstOrNull()
        if (track != null) {
            var open by remember(id) { mutableStateOf(false) }
            fun icon(item: AnimProperty<*>) = InspectorIcons.CURVE.takeIf { item in active }
            UiDropdown("expression-$id-property", track.nameState, open, { open = it },
                if (!open) emptyList() else tracks.map { item ->
                    UiDropdownItem(item.nameState, mark = UiMenuParts.icon(icon(item))) { selected = item.id }
                }, icon = icon(track), search = driverText("search"))
            if (timeline.isLocked(track)) Text(driverText("locked"), tags = listOf("insp-hint"))
            else track.curves.forEachIndexed { index, curve ->
                ExpressionField(curve.name.ifBlank { driverText("expression") }, curve.expression,
                    "expression-${track.id}-$index", help = driverText("track_hint")) { setExpression(track.id, index, it) }
            }
        }
    }
}
