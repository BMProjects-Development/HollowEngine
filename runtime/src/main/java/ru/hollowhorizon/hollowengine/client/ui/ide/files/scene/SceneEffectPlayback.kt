package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxPreviewState
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.forEachPreviewEffect
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ChannelCurve
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfxEffects
import ru.hollowhorizon.hollowengine.client.vfx.VfxBudget
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.vfx.DEFAULT_MAX_STEP

/** One simulation clock for the editor and every presentation of its nested views. */
internal class SceneEffectPlayback(private val preview: VfxPreviewState) {
    private var simulatedStep = 0
    private var invalid = true
    private val controlled = mutableSetOf<SceneVfxEffects>()

    fun invalidate() {
        invalid = true
    }

    fun release() {
        controlled.forEach { it.releaseTimeline() }
        controlled.clear()
        invalidate()
    }

    fun seek(scene: Scene, target: Float, pose: (Float) -> Unit) {
        val targetStep = ((target + ChannelCurve.KEY_TIME_EPSILON) / DEFAULT_MAX_STEP).toInt()
        val reset = invalid || targetStep < simulatedStep
        if (reset) {
            simulatedStep = 0
            invalid = false
            if (targetStep > 0) pose(0f)
            controlled.forEach { if (!it.isClosed) it.restart() }
            scene.forEachPreviewEffect { if (controlled.add(it)) it.restart() }
        }
        controlled.removeAll { it.isClosed }
        var needsSteps = false
        scene.forEachPreviewEffect { if (it.hasEmitters) needsSteps = true }
        val remaining = targetStep - simulatedStep
        val steps = if (needsSteps) remaining.coerceAtMost(SceneVfxEffects.MAX_SEEK_STEPS) else 0
        val start = simulatedStep
        for (i in 1..steps) {
            val next = start + (remaining.toLong() * i / steps).toInt()
            val time = simulatedStep * DEFAULT_MAX_STEP
            if (!reset || i != 1) pose(time)
            val dt = (next - simulatedStep) * DEFAULT_MAX_STEP
            scene.forEachPreviewEffect { effects ->
                controlled.add(effects)
                effects.useData(preview.data)
                effects.budget = VfxBudget.share(1)
                effects.advanceTimeline(time, dt)
            }
            simulatedStep = next
        }
        pose(target)
        scene.forEachPreviewEffect { effects ->
            controlled.add(effects)
            effects.useData(preview.data)
            if (!needsSteps && remaining > 0) effects.advanceTimeline(target, remaining * DEFAULT_MAX_STEP)
            effects.finishTimelineFrame(target)
        }
        simulatedStep = targetStep
        preview.timelineAdvanced(target)
    }
}
