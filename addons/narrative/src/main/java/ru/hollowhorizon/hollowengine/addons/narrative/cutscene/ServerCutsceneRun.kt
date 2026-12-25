package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.common.animation.AnimationBlend
import ru.hollowhorizon.hollowengine.common.utils.math.Easing
import ru.hollowhorizon.hollowengine.common.utils.math.Easing.Easing as Curve
import net.minecraft.server.level.ServerLevel
import ru.hollowhorizon.hollowengine.common.animation.SceneAnimationBinding
import ru.hollowhorizon.hollowengine.common.animation.SceneMotionOrigin
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneCollision
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import java.util.UUID

/** Interpolate between server reports. Delayed reports never rewind or replay markers. */
internal class CutsceneClock {
    private var confirmed = -1L
    private var elapsed = 0.0

    fun align(ticks: Long) {
        confirmed = ticks
        elapsed = ticks.toDouble()
    }

    fun report(ticks: Long) {
        confirmed = maxOf(confirmed, ticks)
    }

    fun advance(deltaTicks: Float): Float {
        if (confirmed < 0L) return 0f
        val previous = elapsed
        elapsed = (previous + deltaTicks).coerceIn(confirmed.toDouble(), confirmed.toDouble() + CutsceneStreams.UPDATE_TICKS)
        return ((elapsed - previous) / ServerCutsceneRun.TICKS_PER_SECOND).toFloat()
    }
}

/** One simulation clock. Camera forecasts may sample the stage but never advance its owners. */
internal class ServerCutsceneRun(
    private val asset: CutsceneAsset,
    private val basis: CutsceneBasis,
    private val loop: Boolean,
    private val resolve: () -> Map<UUID, SceneObject>,
    private val embodied: (Scene) -> Boolean,
    private val publish: (Scene, Boolean) -> Unit,
) : AutoCloseable {
    private val control = CutsceneControl()
    val id get() = control.id
    var stage: ServerCutsceneStage? = null
        private set
    var onMarker: (TimelineEvent) -> Unit = {}
    var onPlacementCut: (Scene) -> Unit = {}
    private val markers = asset.animation.events.sortedBy { it.time }
    var transition: AnimationBlend? = null
        private set
    private var startTick = 0L
    private var startTime = 0f
    var generation = 0L
        private set
    private val origin = SceneMotionOrigin(basis.space, SceneCollision.IGNORE)
    private var actors = resolve()
    private val initial = actors.mapValues { it.value.scene.context.worldSpace() }
    var plan = CutsceneChunkPlan(asset, basis, loop, actors)
        private set
    private var binding: SceneAnimationBinding? = null
    var seconds = 0f
        private set
    val started get() = binding != null
    var ticks = 0L
        private set
    var result: CutsceneResult? = null
        private set

    val controlledIds = actors.filterValues { it.scene in plan.prepared.animatedParticipants }.keys

    fun startStage(level: ServerLevel, handle: CutsceneHandle, placement: () -> CutsceneBasis) {
        check(stage == null && !started)
        stage = ServerCutsceneStage(asset, plan.prepared.stageAnimation, level, handle, placement) { actors[it] }
    }

    fun validate(previous: ServerCutsceneRun?) {
        plan.prepared.validateReplacement(previous?.binding)
        control.validate(plan.prepared.animatedParticipants, previous?.control)
    }

    private fun activate() {
        val prepared = plan.prepared
        prepared.validateReplacement(null)
        control.bind(prepared.animatedParticipants)
        val next = prepared.activate(stageSampledSeparately = true, npcOwner = control.owner)
        try {
            next.beginStage(origin, actors.entries.associate { (id, root) -> root.scene to initial.getValue(id) })
            binding = next
        } catch (failure: Exception) {
            next.close()
            throw failure
        }
    }

    private fun place(time: Float, cut: Boolean) = try {
        if (binding?.isActive != true) {
            if (actors.values.any { it.isRemoved || it.scene.isClosed }) {
                binding?.close()
                plan.close()
                actors = resolve()
                plan = CutsceneChunkPlan(asset, basis, loop, actors)
            } else check(binding == null) { "A participant lost its animation channels" }
            activate()
        }
        val active = checkNotNull(binding)
        active.placeAt(time, embodied = embodied)
        stage?.sample(time)
        for (scene in active.stagedScenes) {
            publish(scene, false)
            if (cut && embodied(scene)) onPlacementCut(scene)
        }
    } catch (failure: Exception) {
        runCatching { finish(CutsceneResult.FAILED) }.exceptionOrNull()?.let(failure::addSuppressed)
        throw failure
    }

    fun tick() {
        if (result != null) return
        val before = seconds
        val first = !started
        if (!first) ticks++
        val elapsed = startTime + (ticks - startTick).toDouble() / TICKS_PER_SECOND
        val duration = asset.duration
        val cycle = loop && duration > 0f
        seconds = if (cycle) (elapsed % duration).toFloat() else elapsed.toFloat().coerceAtMost(duration)
        val wraps = if (cycle && !first) {
            val previous = startTime + (ticks - startTick - 1).toDouble() / TICKS_PER_SECOND
            (elapsed / duration).toLong() - (previous / duration).toLong()
        } else 0L
        if (wraps > 0) generation++
        if (!first) transition?.let {
            it.advance(if (!cycle && seconds >= duration) it.duration else 1f / TICKS_PER_SECOND)
            if (it.finished) transition = null
        }
        place(seconds, cut = first || wraps > 0)
        val version = generation
        fun emit(from: Float, to: Float, entering: Boolean): Boolean {
            for (event in markers) {
                if (event.time > to) break
                if (event.time > from || entering && event.time == from) onMarker(event)
                if (result != null || version != generation) return false
            }
            return true
        }
        if (wraps > 0 && markers.isNotEmpty()) {
            if (!emit(before, duration, false)) return
            for (i in 1 until wraps) if (!emit(0f, duration, true)) return
        }
        if (!emit(if (wraps > 0) 0f else before, seconds, first || wraps > 0)) return
        if (duration == 0f || !loop && seconds >= duration) finish(CutsceneResult.COMPLETED)
    }

    /** Seeking never emits skipped events or recursively triggers the destination. */
    fun seek(time: Float, blend: Float = 0f, easing: Curve = Easing.linear) {
        check(result == null)
        require(time in 0f..asset.duration)
        val clock = AnimationBlend.forSeek(blend, easing, asset.duration - time, loop)?.takeIf { started }
        beginTransition(clock)
        startTime = time
        startTick = ticks
        seconds = time
        generation++
        if (started) place(time, cut = clock == null)
    }

    private fun beginTransition(clock: AnimationBlend?) {
        plan.beginTransition(seconds, clock)
        binding?.beginTransition(clock)
        stage?.transition?.begin(clock)
        transition = clock
    }

    fun skip() {
        if (result != null) return
        beginTransition(null)
        seconds = asset.duration
        place(seconds, cut = true)
        finish(CutsceneResult.COMPLETED)
    }

    fun finish(reason: CutsceneResult) {
        if (result != null) return
        result = reason
        stage.use {
            control.use {
                plan.use {
                    val active = binding ?: return
                    active.close()
                    for (scene in active.stagedScenes) {
                        if (scene.isClosed) continue
                        publish(scene, true)
                    }
                }
            }
        }
    }

    override fun close() = finish(CutsceneResult.CANCELLED)

    companion object {
        const val TICKS_PER_SECOND = 20f
    }
}
