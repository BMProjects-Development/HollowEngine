package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import ru.hollowhorizon.hollowengine.common.animation.AnimationBlend
import ru.hollowhorizon.hollowengine.common.utils.math.Easing
import ru.hollowhorizon.hollowengine.common.utils.math.Easing.Easing as Curve
import net.minecraft.client.Minecraft
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.SceneAnimationPlayback
import ru.hollowhorizon.hollowengine.client.sounds.AnimationAudioPlayer
import ru.hollowhorizon.hollowengine.common.animation.ClipCursor
import ru.hollowhorizon.hollowengine.common.animation.SceneAnimationBinding
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.playback.TimelineEvent
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneUiRequest
import java.util.UUID

@Serializable
enum class CutsceneResult { COMPLETED, CANCELLED, REPLACED, FAILED }

/** One isolated client timeline. Only its owner advances time, never an individual view. */
class CutsceneRun(
    val path: String,
    val asset: CutsceneAsset,
    val loop: Boolean = false,
    val anchor: CutsceneAnchor = CutsceneAnchor.WHERE_RECORDED,
    context: SceneContext? = null,
    location: CutsceneLocation? = null,
    serverPlacement: CutsceneBasis? = null,
    actors: Map<UUID, SceneObject> = emptyMap(),
    deferred: Boolean = false,
    private val serverDriven: Boolean = false,
    private val partialCast: Boolean = serverDriven,
) : AutoCloseable {
    val id: UUID = UUID.randomUUID()
    internal val follows = asset.placement.reference == null && CutsceneAnchors.follows(anchor)
    var placement: CutsceneBasis = serverPlacement ?: resolvePlacement(asset.placement, location, anchor, path)
        private set
    private var space = placement.space
    private val cast = actors.toMutableMap()
    private val scene = Scene(when (context) {
        null -> ClientSceneContext(placement = { space })
        is ClientSceneContext -> ClientSceneContext(context.hostEntity, context.preserveUnresolvedBindings, context.runsScripts) { space }
        else -> object : SceneContext by context {
            override fun worldSpace() = space
            override fun resolveExternalScene(ownerId: UUID) = cast[ownerId]
            override fun resolveExternalOwner(ownerId: UUID) = cast[ownerId]?.scene
        }
    }.also { if (it is ClientSceneContext) it.externalRoots = cast })
    val root = scene.create("cutscene")
    private val playback = SceneAnimationPlayback(AnimationAudioPlayer())
    private var audioLoops = 0
    private val views = mutableSetOf<CutsceneView>()
    private var prepared: SceneAnimationBinding.Prepared
    private var binding: SceneAnimationBinding? = null
    private val cursor = ClipCursor()
    private var transition: AnimationBlend? = null
    private var seekRevision = 0L
    var onMarker: ((TimelineEvent) -> Unit)? = null
    var seconds = 0f
        private set
    var speed = 1f
        set(value) {
            require(value.isFinite() && value >= 0f)
            field = value
        }
    var paused = false
    var result: CutsceneResult? = null
        private set

    init {
        try {
            require(scene.context.side == LogicalSide.CLIENT)
            asset.scene.applyTo(root)
            prepared = asset.prepare(root, cast, partial = partialCast)
            if (deferred) playback.seek(root, prepared.stageAnimation, 0f) else activate()
        } catch (failure: Exception) {
            runCatching { finish(CutsceneResult.FAILED) }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    internal fun validateReplacement(previous: CutsceneRun?) = prepared.validateReplacement(previous?.binding)

    internal fun rebind(next: Map<UUID, SceneObject>) {
        check(partialCast && result == null)
        if (next == cast && binding?.isActive == true) return
        binding?.close()
        cast.clear()
        cast.putAll(next)
        prepared = asset.prepare(root, cast, partial = true)
        binding = prepared.activate(stageSampledSeparately = true)
        sample(seconds)
    }

    internal fun activate(previous: CutsceneRun? = null, at: Float = 0f) {
        check(binding == null && result == null)
        val conflict = previous?.prepared?.animatedParticipants?.keys?.any { it in prepared.animatedParticipants } == true
        try {
            if (conflict) previous.binding?.close()
            binding = prepared.activate(stageSampledSeparately = true)
            if (at == 0f) sample(0f) else seek(at)
        } catch (failure: Exception) {
            runCatching { finish(CutsceneResult.FAILED) }.exceptionOrNull()?.let(failure::addSuppressed)
            if (conflict) {
                runCatching { previous.restoreBinding() }.exceptionOrNull()?.let(failure::addSuppressed)
            }
            throw failure
        }
    }

    private fun restoreBinding() {
        prepared = asset.prepare(root, cast, partial = partialCast)
        binding = prepared.activate(stageSampledSeparately = true)
        sample(seconds)
    }

    internal fun follow(target: CutsceneBasis?) {
        if (!follows || result != null) return
        val next = CutsceneAnchors.place(asset.placement.offset, anchor, target)
        if (next != placement) {
            placement = next
            space = next.space
        }
    }

    /** Preview windows never suppress the player's HUD. */
    fun openView(gameHud: Boolean = false, send: (SceneUiRequest) -> Unit = {}): CutsceneView {
        check(result == null)
        return CutsceneView(this, gameHud, views::remove, send).also(views::add)
    }

    fun jumpTo(marker: String, blend: Float = 0f, easing: Curve = Easing.linear): Boolean {
        val event = asset.animation.events.firstOrNull { it.name == marker } ?: return false
        seek(event.time, blend, easing)
        return true
    }

    fun seek(time: Float, blend: Float = 0f, easing: Curve = Easing.linear) =
        seek(time, AnimationBlend.forSeek(blend, easing, asset.duration - time.coerceAtLeast(0f), loop))

    internal fun seek(time: Float, clock: AnimationBlend?) {
        check(result == null)
        require(time.isFinite())
        seekRevision++
        transition = clock
        binding?.beginTransition(clock)
        playback.beginTransition(clock)
        cursor.seek(time.coerceIn(0f, asset.duration))
        cursor.entering = false
        sample(cursor.time)
        playback.audio.seek(seconds, clock)
        audioLoops = 0
    }

    internal fun presentAudio(playing: Boolean) {
        playback.audio.update(root, asset.animation, seconds, playing, speed, loops = audioLoops)
        audioLoops = 0
    }

    fun advance(deltaSeconds: Float) {
        require(deltaSeconds.isFinite() && deltaSeconds >= 0f)
        if (result != null || paused || speed == 0f) return
        val duration = asset.duration
        if (duration == 0f || !loop && seconds >= duration) {
            if (!serverDriven) finish(CutsceneResult.COMPLETED)
            return
        }
        val delta = speed * deltaSeconds
        require(delta.isFinite())
        if (delta == 0f) return
        transition?.let {
            it.advance(delta)
            if (it.finished) transition = null
        }
        val mode = if (loop) AnimationPlayMode.Loop else AnimationPlayMode.Once
        val markers = if (onMarker == null) null else mutableListOf<TimelineEvent>()
        if (loop) audioLoops += ((seconds + delta) / duration).toInt()
        val end = cursor.advanceWithEvents(asset.animation, delta, mode) { markers?.add(it) }
        sample(end.coerceIn(0f, duration))
        val revision = seekRevision
        for (marker in markers.orEmpty()) {
            if (result != null) return
            onMarker?.invoke(marker)
            if (revision != seekRevision) return
        }
        if (!serverDriven && !loop && end >= duration) finish(CutsceneResult.COMPLETED)
    }

    private fun sample(time: Float) {
        checkNotNull(binding).evaluate(time)
        playback.seek(root, prepared.stageAnimation, time)
        seconds = time
        views.forEach { it.publish() }
    }

    internal fun finish(reason: CutsceneResult) {
        if (result != null) return
        result = reason
        scene.use {
            binding.use {
                playback.use {
                    views.toList().forEach(CutsceneView::close)
                }
            }
        }
    }

    override fun close() = finish(CutsceneResult.CANCELLED)
}

private fun resolvePlacement(
    placement: CutscenePlacement, location: CutsceneLocation?, anchor: CutsceneAnchor, path: String,
): CutsceneBasis {
    val result = placement.resolve(location)
    val authored = requireNotNull(result.basis) {
        "Cannot place $path: ${result.problem} (${placement.reference?.uuid ?: placement.dimension})"
    }
    if (placement.reference != null) return authored
    val target = when (anchor.kind) {
        CutsceneAnchorKind.PLAYER, CutsceneAnchorKind.ENTITY -> CutsceneAnchors.target(anchor, Minecraft.getInstance().player)
        else -> null
    }
    return CutsceneAnchors.place(authored, anchor, target)
}
