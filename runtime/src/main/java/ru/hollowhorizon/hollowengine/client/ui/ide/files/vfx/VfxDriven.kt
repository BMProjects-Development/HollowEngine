package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneEditorState
import ru.hollowhorizon.hollowengine.client.vfx.vfxBehavior
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty

/**
 * What the timeline holds for the properties of [address], as the preview plays it.
 */
internal fun vfxDrivenLookup(
    document: HollowIdeVfxDocument,
    state: SceneEditorState,
    address: SceneAddress,
): (VfxProperty) -> VfxDrivenValue? = lookup@{ property ->
    val sceneObj = document.node(address) ?: return@lookup null
    val settingsBinding = VfxBranch.settingsBinding(sceneObj)
    val trackCurves = VfxBranch.curves(sceneObj, settingsBinding)
        .firstOrNull { it.property == property }?.curves
        ?: return@lookup null
    val channels = trackCurves.filter { it.visible && it.keys.isNotEmpty() }.map { it.channel }.toSet()
    if (channels.isEmpty()) return@lookup null

    val preview = state.preview
    preview.time
    preview.revision
    val values = currentValues(preview.node(address) ?: sceneObj, property)
    val session = state.session
    val recording = session.timeline.isRecording
    VfxDrivenValue(values, channels, recording) { changes ->
        if (recording) session.record(address, property, changes, values)
        else session.holdChanges(address, property, changes, values)
    }
}

/** The values the running node has for [property] this frame. */
internal fun currentValues(node: SceneObject?, property: VfxProperty): FloatArray {
    if (node == null || node.isRemoved) return FloatArray(4)
    return when (property) {
        VfxProperty.POSITION -> Vec3f(node.localTransform.translation).asArray()
        VfxProperty.ROTATION -> node.localTransform.rotation.eulerDegreesXyz().asArray()
        VfxProperty.SCALE -> Vec3f(node.localTransform.scale).asArray()
        VfxProperty.ENABLED -> floatArrayOf(if (node.enabled) 1f else 0f)
        else -> node.vfxBehavior()?.driveOrNull(property)?.values?.copyOf() ?: FloatArray(4)
    }
}

private fun Vec3f.asArray() = floatArrayOf(x, y, z)
