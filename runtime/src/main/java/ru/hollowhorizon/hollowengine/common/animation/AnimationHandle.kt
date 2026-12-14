package ru.hollowhorizon.hollowengine.common.animation

import kotlinx.coroutines.CompletableDeferred
import net.minecraft.server.MinecraftServer
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorExpressionEvaluator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.EntityConditions
import ru.hollowhorizon.hollowengine.common.attachments.api.AttachmentRegistry
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObject
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.tick.TickEvent
import ru.hollowhorizon.hollowengine.common.models.AnimationExpression
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.models.ServerSceneAnimator
import ru.hollowhorizon.hollowengine.common.models.resolveTarget
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.UUID
import kotlin.math.ceil

/**
 * An authored `.anim` playing on an entity, as the server that started it sees it: what stops it,
 * what waits for it, what runs at its events, and what jumps it to one.
 */
class AnimationHandle internal constructor(
    val entity: Entity,
    val animation: String,
    private var layer: ClipAnimationLayerSpec,
    private val asset: AnimationAsset,
) {
    private val done = CompletableDeferred<Boolean>()
    private val listeners = HashMap<String, MutableList<() -> Unit>>()

    private var cursor = layer.anchorTime
    private var entering = layer.anchorEntering
    private var tickedAt = layer.startGameTime ?: entity.level().gameTime

    /** Whether the animation is still playing; false once it has ended, however it did. */
    val isPlaying: Boolean get() = !done.isCompleted

    /** Seconds into the animation, where it was at the last tick. */
    val time: Float get() = cursor.coerceIn(0f, asset.duration)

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
        val target = asset.events.firstOrNull { it.name == name }?.time ?: return false
        val now = entity.level().gameTime
        cursor = target
        entering = true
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
        val speed = layer.speed.source.toFloatOrNull()?.coerceAtLeast(MIN_SPEED) ?: 1f
        val by = (now - tickedAt) / TICKS_PER_SECOND * speed
        tickedAt = now
        val step = asset.advance(cursor, by, entering, EntityConditions(entity)) { from, to, landed ->
            asset.events.forEach { event ->
                val reached = if (landed) event.time >= from else event.time > from
                if (reached && event.time <= to) fire(event.name)
            }
        }
        entering = false
        cursor = step.time
        if (step.decided) anchor(now, cursor, entering = false)
        if (cursor < asset.duration) return true

        if (layer.removeAtGameTime == null) edit { it.copy(removeAtGameTime = now + ticks(it.fadeOut)) }
        done.complete(true)
        return false
    }

    internal fun replaced() {
        done.complete(false)
    }

    private fun anchor(gameTime: Long, time: Float, entering: Boolean) = edit {
        it.copy(anchorGameTime = gameTime, anchorTime = time, anchorEntering = entering)
    }

    private fun edit(change: (ClipAnimationLayerSpec) -> ClipAnimationLayerSpec) {
        AnimationPlayback.edit(entity, createIfMissing = false) { component ->
            val playing = component.layers.filterIsInstance<ClipAnimationLayerSpec>().firstOrNull(::isThis)
                ?: return@edit component
            component.withLayer(change(playing).also { layer = it })
        }
    }

    private fun isThis(spec: ClipAnimationLayerSpec) = spec.id == layer.id && spec.startGameTime == layer.startGameTime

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

/** Starts `.anim` animations on entities through their unified [AnimatorComponent] and ticks handles on the server. */
object AnimationPlayback {
    private val ENTITY_ANIMATOR_ID = UUID.nameUUIDFromBytes("hollowengine:entity_animator".encodeToByteArray())
    private val playing = ArrayList<AnimationHandle>()

    /**
     * Plays [animation] on [entity] as a high-priority layer on its [AnimatorComponent]; returns null with a warning
     * when the server cannot read the `.anim` asset.
     */
    fun start(entity: Entity, animation: String, fadeIn: Float, fadeOut: Float, speed: Float): AnimationHandle? {
        check(!entity.level().isClientSide) { "Animations are started on the server" }
        val asset = AnimationAssets.of(animation, client = false) ?: run {
            HollowEngine.LOGGER.warn("Animation '{}' could not be read, so {} plays nothing", animation, entity)
            return null
        }
        AnimatorExpressionEvaluator.prepareNow(asset.conditions())

        val now = entity.level().gameTime
        val pace = speed.coerceAtLeast(MIN_SPEED)
        val layer = ClipAnimationLayerSpec(
            id = layerId(animation),
            animation = animation,
            playMode = AnimationPlayMode.Once,
            speed = AnimationExpression(pace.toString()),
            priority = PLAYBACK_PRIORITY,
            fadeIn = fadeIn,
            fadeOut = fadeOut,
            removeOnEnd = true,
            startGameTime = now,
            removeAtGameTime = if (asset.hasRules) null else now + AnimationHandle.ticks(asset.duration / pace + fadeOut),
        )
        playing.filter { it.entity === entity && it.animation == animation }.forEach(AnimationHandle::replaced)
        edit(entity) { it.withLayer(layer) }
        return AnimationHandle(entity, animation, layer, asset).also(playing::add)
    }

    /** Stops [animation] on [entity] however it was started. */
    fun stop(entity: Entity, animation: String, fadeOut: Float) {
        val handles = playing.filter { it.entity === entity && it.animation == animation && it.isPlaying }
        if (handles.isNotEmpty()) return handles.forEach { it.stop(fadeOut) }

        val now = entity.level().gameTime
        edit(entity, createIfMissing = false) { component ->
            val layer = component.layers.filterIsInstance<ClipAnimationLayerSpec>()
                .firstOrNull { it.id == layerId(animation) && it.stopAtGameTime == null } ?: return@edit component
            component.withLayer(layer.fadingOut(now, fadeOut))
        }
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
            AttachmentRegistry.forEachSceneRoot(level) { _, root ->
                ServerSceneAnimator.expireLayers(root.scene, level.gameTime)
            }
        }
    }

    private fun layerId(animation: String) = "anim:$animation"

    private const val PLAYBACK_PRIORITY = 200
    private const val MIN_SPEED = 0.01f
}

@SubscribeEvent
fun onAnimationServerTick(event: TickEvent.Server) {
    AnimationPlayback.tick(event.server)
}
