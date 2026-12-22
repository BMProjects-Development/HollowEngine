package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.coroutines.CompletableDeferred
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorExpressionEvaluator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.EntityConditions
import ru.hollowhorizon.hollowengine.client.models.internal.animator.wrapTime
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObject
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.entities.NpcEntity
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.models.AnimationExpression
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.models.ServerSceneAnimator
import ru.hollowhorizon.hollowengine.common.models.resolveTarget
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.firstModelLocation
import java.util.UUID
import kotlin.math.ceil

/**
 * A clip playing on an entity, as the server that started it sees it: what stops it,
 * what waits for it, what runs at its events, and what jumps it to one.
 */
class AnimationHandle internal constructor(
    val entity: Entity,
    val animation: String,
    private var layer: ClipAnimationLayerSpec,
    clip: AnimationClip,
) {
    private val asset = clip.asset
    private val duration = clip.duration
    private val pace = layer.speed.source.toFloatOrNull()?.coerceAtLeast(MIN_SPEED) ?: 1f
    private val done = CompletableDeferred<Boolean>()
    private val listeners = HashMap<String, MutableList<() -> Unit>>()

    private val cursor = ClipCursor(layer.anchorTime, layer.anchorEntering)
    private var tickedAt = layer.startGameTime ?: entity.level().gameTime

    /** Whether the animation is still playing; false once it has ended, however it did. */
    val isPlaying: Boolean get() = !done.isCompleted

    /** Seconds into the animation, where it was at the last tick. */
    val time: Float get() = cursor.time.coerceIn(0f, duration)

    /** Runs [action] each time the animation reaches the event [name]. */
    fun onEvent(name: String, action: () -> Unit): AnimationHandle {
        listeners.getOrPut(name) { mutableListOf() } += action
        return this
    }

    /** Waits until the animation ends: true if it played through, false if it was stopped or cut short. */
    suspend fun await(): Boolean = done.await()

    /**
     * Moves the animation to the event [name] and plays on from there, its actions run as it arrives;
     * false when the animation has no such event or no longer plays.
     */
    fun jumpTo(name: String): Boolean {
        if (!isPlaying) return false
        val target = asset?.events?.firstOrNull { it.name == name }?.time ?: return false
        val now = entity.level().gameTime
        cursor.seek(target)
        tickedAt = now
        anchor(now, target, entering = true)
        return true
    }

    /** Stops the animation, fading it out over [fadeOut] seconds. */
    fun stop(fadeOut: Float = layer.fadeOut) {
        if (!isPlaying) return
        val now = entity.level().gameTime
        edit { it.fadingOut(now, fadeOut) }
        done.complete(false)
    }

    /** Plays on to this tick, firing events on the way; false once it no longer plays. */
    internal fun tick(): Boolean {
        if (!isPlaying) return false
        if (entity.isRemoved || !isStillOn()) return false.also { done.complete(false) }

        val now = entity.level().gameTime
        val by = (now - tickedAt) / TICKS_PER_SECOND * pace
        tickedAt = now
        if (by > 0f || cursor.entering) advance(by.coerceAtLeast(0f), now)
        if (!isPlaying) return false
        if (layer.playMode != AnimationPlayMode.Once || cursor.time < duration) return true

        if (layer.removeAtGameTime == null) edit { it.copy(removeAtGameTime = now + ticks(it.fadeOut)) }
        done.complete(true)
        return false
    }

    private fun advance(by: Float, now: Long) {
        if (asset == null || !asset.hasRules && asset.events.isEmpty()) {
            val elapsed = (now - requireNotNull(layer.startGameTime)) / TICKS_PER_SECOND * pace
            cursor.time = if (duration > 0f) wrapTime(elapsed, duration, layer.playMode, false).sampleTime else 0f
            cursor.entering = false
            return
        }
        val events = mutableListOf<String>()
        val step = cursor.advanceWithEvents(asset, by, layer.playMode, EntityConditions(entity)) { events += it.name }
        if (step.decided) anchor(now, cursor.time, cursor.entering)
        for (event in events) if (isPlaying) fire(event)
    }

    internal val layerId get() = layer.id

    internal fun continues(mode: AnimationPlayMode, speed: Float): Boolean =
        layer.playMode == mode && pace == speed && isStillOn()

    internal fun replaced() {
        done.complete(false)
    }

    private fun anchor(gameTime: Long, time: Float, entering: Boolean) = edit {
        it.copy(anchorGameTime = gameTime, anchorTime = time, anchorEntering = entering, removeAtGameTime = null)
    }

    private fun edit(change: (ClipAnimationLayerSpec) -> ClipAnimationLayerSpec) {
        AnimationPlayback.edit(entity, createIfMissing = false) { component ->
            val playing = component.layers.filterIsInstance<ClipAnimationLayerSpec>().firstOrNull(::isThis)
                ?: return@edit component
            component.withLayer(change(playing).also { layer = it })
        }
    }

    internal fun isThis(spec: ClipAnimationLayerSpec) = spec.id == layer.id && spec.startGameTime == layer.startGameTime

    private fun fire(name: String) {
        listeners[name]?.toList()?.forEach { action ->
            runCatching(action).onFailure {
                HollowEngine.LOGGER.error(
                    "Animation {} event '{}' failed",
                    animation,
                    name,
                    it
                )
            }
        }
    }

    private fun isStillOn(): Boolean =
        AnimationPlayback.animatorOf(entity)?.layers?.filterIsInstance<ClipAnimationLayerSpec>()
            ?.any { isThis(it) && it.stopAtGameTime == null } == true

    internal companion object {
        const val TICKS_PER_SECOND = 20f
        const val MIN_SPEED = 0.01f

        fun ticks(seconds: Float): Long = ceil(seconds.coerceAtLeast(0f) * TICKS_PER_SECOND).toLong()
    }
}

internal fun ClipAnimationLayerSpec.fadingOut(now: Long, duration: Float) = copy(
    fadeOut = duration,
    stopAtGameTime = now,
    removeOnEnd = false,
    removeAtGameTime = now + AnimationHandle.ticks(duration),
)

/** Starts model and file clips through the same [AnimatorComponent] and ticks handles on the server. */
object AnimationPlayback {
    private val ENTITY_ANIMATOR_ID = UUID.nameUUIDFromBytes("hollowengine:entity_animator".encodeToByteArray())
    private val playing = ArrayList<AnimationHandle>()

    internal fun resolve(entity: Entity, animation: String): AnimationClip? =
        ModelAnimations.resolve(animation, entity.sceneObjectOrNull?.firstModelLocation(), client = false)

    fun start(
        entity: Entity, animation: String, fadeIn: Float, fadeOut: Float, speed: Float,
        playMode: AnimationPlayMode = AnimationPlayMode.Once,
    ): AnimationHandle? {
        check(!entity.level().isClientSide) { "Animations are started on the server" }
        if (entity is NpcEntity && entity.isControlled) return null
        require(speed.isFinite() && fadeIn.isFinite() && fadeOut.isFinite())
        val model = entity.sceneObjectOrNull?.firstModelLocation()
        val id = ModelAnimations.playbackId(animation, model)
        val clip = ModelAnimations.resolve(animation, model, client = false) ?: run {
            HollowEngine.LOGGER.warn("Could not resolve animation '{}' for {}", animation, entity)
            return null
        }
        val pace = speed.coerceAtLeast(MIN_SPEED)
        val active = playing.firstOrNull { it.entity === entity && it.layerId == id && it.isPlaying }
        if (playMode != AnimationPlayMode.Once && active?.continues(playMode, pace) == true) return active
        clip.asset?.let { AnimatorExpressionEvaluator.prepareNow(it.conditions()) }
        val now = entity.level().gameTime
        val once = playMode == AnimationPlayMode.Once
        val layer = ClipAnimationLayerSpec(
            id = id,
            animation = animation,
            playMode = playMode,
            speed = AnimationExpression(pace.toString()),
            priority = PLAYBACK_PRIORITY,
            fadeIn = fadeIn,
            fadeOut = fadeOut,
            removeOnEnd = once,
            startGameTime = now,
            removeAtGameTime = if (!once || clip.asset?.hasRules == true) null
                else now + AnimationHandle.ticks(clip.duration / pace + fadeOut.coerceAtLeast(0f)).coerceAtLeast(1L),
        )
        edit(entity) { it.withLayer(layer) }
        val handle = AnimationHandle(entity, animation, layer, clip)
        playing.add(handle)
        active?.replaced()
        return handle
    }

    /** Stops [animation] on [entity] however it was started. */
    fun stop(entity: Entity, animation: String, fadeOut: Float) {
        if (entity is NpcEntity && entity.isControlled) return
        val model = entity.sceneObjectOrNull?.firstModelLocation()
        val id = ModelAnimations.playbackId(animation, model)
        val handles = playing.filter { it.entity === entity && it.layerId == id && it.isPlaying }
        val now = entity.level().gameTime
        edit(entity, createIfMissing = false) { component ->
            component.withLayers(component.layers.mapNotNull { layer ->
                when {
                    layer !is ClipAnimationLayerSpec || layer.stopAtGameTime != null -> layer
                    layer.id != id && ModelAnimations.playbackId(layer.animation, model) != id -> layer
                    fadeOut <= 0f -> null
                    else -> layer.fadingOut(now, fadeOut)
                }
            })
        }
        handles.forEach(AnimationHandle::replaced)
    }

    fun clear(entity: Entity) {
        if (entity is NpcEntity && entity.isControlled) return
        edit(entity, createIfMissing = false) { component ->
            component.withLayers(component.layers.filterNot { it is ClipAnimationLayerSpec })
        }
        playing.filter { it.entity === entity }.forEach(AnimationHandle::replaced)
    }

    /** Remove script playback while preserving authored animator layers. */
    internal fun interrupt(entity: Entity) {
        val handles = playing.filter { it.entity === entity && it.isPlaying }
        if (handles.isEmpty()) return
        edit(entity, createIfMissing = false) { component ->
            component.withLayers(component.layers.filterNot { layer ->
                layer is ClipAnimationLayerSpec && handles.any { it.isThis(layer) }
            })
        }
        handles.forEach(AnimationHandle::replaced)
    }

    internal fun animatorOf(entity: Entity): AnimatorComponent? = entity.sceneObjectOrNull?.rootAnimator()

    internal fun SceneObject.rootAnimator(): AnimatorComponent? =
        components.values.firstNotNullOfOrNull { value ->
            (value as? AnimatorComponent)?.takeIf { it.resolveTarget(this) === this }
        }

    internal fun edit(
        entity: Entity,
        createIfMissing: Boolean = true,
        change: (AnimatorComponent) -> AnimatorComponent,
    ) {
        val root = if (createIfMissing) entity.sceneObject else entity.sceneObjectOrNull ?: return
        val current = root.rootAnimator()
        if (current != null) {
            val updated = change(current)
            if (updated !== current) root.setComponent(current.componentId, updated)
            return
        }
        if (!createIfMissing) return
        val default = AnimatorComponent()
        val updated = change(default)
        if (updated != default) root.attach(updated, id = ENTITY_ANIMATOR_ID)
    }

    internal fun tick(server: MinecraftServer) {
        if (playing.isNotEmpty()) playing.toList().forEach { handle -> if (!handle.tick()) playing.remove(handle) }
        for (level in server.allLevels) {
            AttachmentRegistry.forEachScene(level) { _, scene ->
                ServerSceneAnimator.expireLayers(scene, level.gameTime)
            }
        }
    }

    private const val PLAYBACK_PRIORITY = 200
    private const val MIN_SPEED = 0.01f
}

@SubscribeEvent
fun onAnimationServerTick(event: TickEvent.Server) {
    AnimationPlayback.tick(event.server)
}
