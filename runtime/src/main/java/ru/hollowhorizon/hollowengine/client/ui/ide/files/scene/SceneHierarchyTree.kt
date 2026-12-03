package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.widgets.IconButton
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment

internal const val SceneEyeOpenIcon = "hollowengine:textures/gui/icons/timeline/eye.svg"
internal const val SceneEyeClosedIcon = "hollowengine:textures/gui/icons/timeline/eye_off.svg"

/** Inline trailing visibility toggle rendered in scene hierarchy tree rows. */
@Composable
internal fun SceneNodeEyeButton(
    id: String,
    visible: Boolean,
    onToggle: () -> Unit,
) {
    IconButton(
        icon = if (visible) SceneEyeOpenIcon else SceneEyeClosedIcon,
        tooltip = "hollowengine.gui.rig_editor.toggle_visibility".lang,
        id = id,
        iconSize = 11f,
        tags = listOf("inline"),
        onClick = onToggle,
    )
}

/** Deterministic tree row id for a [ScenePathSegment] path relative to an open asset root. */
internal fun scenePathNodeId(path: List<ScenePathSegment>, prefix: String = "node:"): String =
    if (path.isEmpty()) "${prefix}root" else "$prefix${path.joinToString("/") { "${it.name}#${it.occurrence}" }}"

/** Expands every ancestor along [path] so the node at [path] is visible in its tree. */
internal fun expandScenePathAncestors(
    path: List<ScenePathSegment>,
    expanded: MutableSet<String>,
    prefix: String = "node:",
) {
    for (depth in 1 until path.size) {
        expanded += scenePathNodeId(path.subList(0, depth), prefix)
    }
}

/** Expands every parent of [node] in [expanded] using [idOf], skipping parents without a tree id (e.g. virtual roots). */
internal fun expandSceneNodeAncestors(
    node: SceneObject,
    expanded: MutableSet<String>,
    idOf: (SceneObject) -> String?,
) {
    var parent = node.parent
    while (parent != null) {
        idOf(parent)?.let { expanded += it }
        parent = parent.parent
    }
}
