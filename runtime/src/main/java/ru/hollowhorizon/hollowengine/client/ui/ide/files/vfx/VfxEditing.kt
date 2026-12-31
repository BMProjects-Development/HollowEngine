package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.mutableStateMapOf
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.history.UndoOwner
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig

/**
 * Edits a [ComponentConfig] component attached to a [ru.hollowhorizon.hollowengine.common.scene.SceneObject],
 * whether inside a standalone `.vfx` file, a prefab, or a live entity scene.
 */
internal interface VfxNodeEditing : UndoOwner {
    val fieldKey: String
    val owner: SceneObject? get() = null

    /** Replaces the component spec as one history step. */
    fun editSpec(spec: ComponentConfig, mergeKey: String? = null, label: UndoLabel? = null)

    /** Available target nodes as `(address, label)` for [ru.hollowhorizon.hollowengine.common.vfx.VfxBeamSpec]. */
    fun beamTargets(): List<Pair<SceneAddress, String>> = emptyList()

    /** Starts a gesture, such as dragging a handle, that should undo in one step. */
    fun beginGesture()

    fun endGesture()
}

internal fun VfxNodeEditing.replace(spec: ComponentConfig) =
    editSpec(spec, mergeKey = "node:$fieldKey", label = UndoLabel("${UndoLabel.LANG}.vfx.node", fieldKey))

/** What the inspector of an effect keeps from one node to the next: which sections are open, and the material it previews. */
internal open class VfxInspectorState {
    private val sections = mutableStateMapOf<String, Boolean>()

    /** The material of the selected surface on its own, in the material section of the inspector. */
    val materialPreview = materialPreviewState()

    fun isSectionOpen(key: String): Boolean = sections[key] ?: (key == "material")

    fun toggleSection(key: String) {
        sections[key] = !isSectionOpen(key)
    }
}
