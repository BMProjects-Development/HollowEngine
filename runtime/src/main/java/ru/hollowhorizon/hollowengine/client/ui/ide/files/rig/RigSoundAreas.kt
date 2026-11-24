package ru.hollowhorizon.hollowengine.client.ui.ide.files.rig

import ru.hollowhorizon.hollowengine.client.render.DebugLines
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.sounds.outline
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f

/**
 * Outlines the areas the sounds of [rig] fill, where their attachments are in the preview; the one [selected] stands
 * out.
 */
internal fun DebugLines.Batch.soundAreas(rig: ModelRig, roots: List<SceneObject>, selected: RigPartSelection?) {
    rig.allAttachments().forEach { (bone, spec) ->
        if (spec !is Sound || spec.areas.isEmpty()) return@forEach
        val holder = holderMatrix(roots, bone) ?: return@forEach
        outlineSoundAreas(bone, spec, holder, selected)
    }
}

internal fun DebugLines.Batch.soundAreas(root: SceneObject, selected: RigPartSelection?) {
    root.forEachEnabledAttachment<Sound> { bone, spec, holder ->
        if (spec.areas.isNotEmpty()) outlineSoundAreas(bone, spec, holder, selected)
    }
}

private fun DebugLines.Batch.outlineSoundAreas(
    bone: String?,
    spec: Sound,
    holder: Mat4f,
    selected: RigPartSelection?,
) {
    val isSelected = selected != null && selected.bone == bone && selected.id == spec.id
    val color = if (isSelected) SELECTED_COLOR else AREA_COLOR
    spec.areas.forEach { area ->
        area.outline { start, end ->
            line(holder.transform(start, 1f, MutableVec3f()), holder.transform(end, 1f, MutableVec3f()), color)
        }
    }
}

private val AREA_COLOR = 0xFF70BCD8.toInt()
private val SELECTED_COLOR = 0xFFFFA333.toInt()
