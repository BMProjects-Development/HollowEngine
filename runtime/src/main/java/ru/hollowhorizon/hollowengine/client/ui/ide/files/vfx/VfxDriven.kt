package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.vfx.VfxNodeRuntime
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxProperty

/**
 * What the timeline holds for the properties of [address], as the preview plays it.
 */
internal fun vfxDrivenLookup(
    document: HollowIdeVfxDocument,
    state: VfxEditorState,
    address: SceneAddress,
): (VfxProperty) -> VfxDrivenValue? = lookup@{ property ->
    val sceneObj = document.node(address) ?: return@lookup null
    val settingsBinding = VfxBranch.settingsBinding(sceneObj)
    val trackCurves = VfxBranch.curves(sceneObj, settingsBinding)
        .firstOrNull { it.property == property }?.curves
        ?: document.timelineSpec().tracks.firstOrNull { it.node == VfxBranch.alias(sceneObj) && it.property == property }?.curves
        ?: return@lookup null
    val channels = trackCurves.filter { it.visible && it.keys.isNotEmpty() }.map { it.channel }.toSet()
    if (channels.isEmpty()) return@lookup null

    val preview = state.preview
    preview.time
    preview.revision
    val values = currentValues(preview.instance?.node(address), property)
    val session = state.session
    val recording = session.timeline.isRecording
    VfxDrivenValue(values, channels, recording) { changes ->
        if (recording) session.record(address, property, changes, values)
        else session.holdChanges(address, property, changes, values)
    }
}

/** The values the running node has for [property] this frame. */
internal fun currentValues(node: VfxNodeRuntime?, property: VfxProperty): FloatArray {
    if (node == null) return FloatArray(4)
    return when (property) {
        VfxProperty.POSITION -> node.transform.position.asArray()
        VfxProperty.ROTATION -> node.transform.rotation.asArray()
        VfxProperty.SCALE -> node.transform.scale.asArray()
        VfxProperty.ENABLED -> floatArrayOf(if (node.enabled) 1f else 0f)
        else -> node.drive(property)?.values?.copyOf() ?: FloatArray(4)
    }
}

private fun Vec3f.asArray() = floatArrayOf(x, y, z)
