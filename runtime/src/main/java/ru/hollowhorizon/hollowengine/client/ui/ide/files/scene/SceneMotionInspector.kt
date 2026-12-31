package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.*
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress

@Composable
internal fun SceneMotionInspector(state: SceneEditorState, session: AnimationTimelineSession) {
    Folding(state, "scene-motion", animationText("scene_motion"), VfxIcons.TRANSFORM) {
        SceneMotionFields(session)
    }
}

@Composable
internal fun SceneMotionFields(session: AnimationTimelineSession) {
    val scene = SceneAddress.scene()
    AnimationKeyStatusBanner(
        isRecording = session.isRecording, hasHeld = session.hasHeldBone(scene), time = session.time,
        onKeyNow = { session.keyPicked(emptyList(), null, sceneMotion = true) },
    )
    for (property in listOf(NodeTrackProperty.POSITION, NodeTrackProperty.ROTATION)) {
        val id = "scene-motion-${property.name}"
        KeyedField(id, animated = session.isBoneAnimated(scene, property), onToggle = { session.toggleBone(scene, property) }) {
            Vec3Row(animationText("bone_${property.name.lowercase()}"), session.boneValue(scene, property), id,
                step = if (property == NodeTrackProperty.ROTATION) 1.0 else null) {
                session.editBone(scene, property, it)
            }
        }
    }
}
