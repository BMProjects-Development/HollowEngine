package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.ui.entity.ComponentEditors
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationComponentKey
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.LocalVfxDriven
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.LocalVfxFieldFocus
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

/** The displayed value includes the timeline pose. Submit a detached copy through [change]. */
class SceneComponentScope<T : Component> internal constructor(
    internal val state: SceneEditorState,
    val node: SceneObject,
    val id: UUID,
    val current: T,
) {
    /** Use a stable key for continuous edits to one field and null for discrete operations. */
    fun change(next: T, mergeKey: String? = "value") = state.ui.edits.change(node, id, next, mergeKey)
    fun beginGesture() = state.beginGesture()
    fun endGesture() = state.endGesture()

    private val document by lazy(LazyThreadSafetyMode.NONE) { ComponentJson.encode(current) }

    /** Generate only the requested portion of the default inspector. */
    @Composable
    fun Fields(exclude: Set<String> = emptySet(), only: Set<String>? = null) {
        val codec = ComponentJson.serializerOf(current) ?: return
        val data = document ?: return
        val hidden = if (only == null) exclude else exclude + (data.keys - only)
        AutoFields(ComponentJson.idOf(current), codec.descriptor, data, "/$id", excluded = hidden) {
            ComponentJson.decode(codec, it)?.let { value ->
                @Suppress("UNCHECKED_CAST")
                change(value as T)
            }
        }
    }
}

@Composable
internal fun SceneComponentFields(
    state: SceneEditorState, node: SceneObject, id: UUID, current: Component,
) {
    state.prefabDocument.revision
    val scope = SceneComponentScope(state, node, id, current)
    val editor = ComponentEditors.sceneEditor(current)
    val session = state.animations.session?.takeIf { state.animations.document?.readOnly == false }
    val animated = session?.let {
        val key = AnimationComponentKey(PrefabOpEditor.relativePath(state.root, node), id)
        val paths = ComponentFields.animatable(current).mapTo(hashSetOf()) { it.name }
        object : AnimatedFields {
            override fun isAnimated(name: String) = if (name in paths) it.isAnimated(key, name) else null
            override fun toggle(name: String) = it.toggle(key, name)
        }
    }
    CompositionLocalProvider(LocalInspectorSceneOwner provides node, LocalAnimatedFields provides animated,
        LocalVfxFieldFocus provides { state.animations.focusField(node, id, it) },
        LocalVfxDriven provides { state.animations.drivenValue(node, id, it) },
    ) {
        if (editor == null) scope.Fields() else with(editor) { scope.Content() }
    }
}
