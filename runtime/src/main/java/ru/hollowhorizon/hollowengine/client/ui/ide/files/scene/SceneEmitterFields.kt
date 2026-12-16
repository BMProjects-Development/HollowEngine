package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

@Composable
internal fun EmitterSwitch(state: SceneEditorState, node: SceneObject, id: UUID, session: AnimationTimelineSession?) {
    val document = state.prefabDocument
    val key = AnimationComponentKey(PrefabOpEditor.relativePath(document.root, node), id)
    val entry = session?.componentEntry(key)
    val base = node.componentEnabled(id)
    val enabled = session?.shownComponentEnabled(key, base) ?: base
    val animated = session?.isComponentEnabledAnimated(key) == true
    val field: @Composable () -> Unit = {
        ToggleRow(animationText("emitter_enabled"), enabled) { next ->
            if (session != null && entry != null && (session.isRecording || animated)) {
                session.editComponentEnabled(key, entry, next)
            } else if (session?.isRecording != true && !document.readOnly) {
                val spec = node.component(id) ?: return@ToggleRow
                document.edit(SceneEdit.Component(node.address, id, node.editComponentData(id, false),
                    SceneComponentData.encode(spec, next)), null)
            }
        }
    }
    if (session != null && entry != null) {
        KeyedField("scene-emitter-$id", animated, { session.toggleComponentEnabled(key) }) { field() }
    } else field()
}
