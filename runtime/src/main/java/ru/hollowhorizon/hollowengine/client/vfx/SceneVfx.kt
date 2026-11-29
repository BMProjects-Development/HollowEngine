package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Matrix4dc
import org.joml.Matrix4f
import org.joml.Quaternionf
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorExpressionEvaluator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.common.colliders.hostPosition
import ru.hollowhorizon.hollowengine.common.colliders.hostRotation
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import java.util.*

internal val Scene.vfxEffects: SceneVfxEffects?
    get() = extensionOrNull()

/** Per-scene coordinator for active [VfxEffect] runtimes (world & preview clock/playback loop). */
internal class SceneVfxEffects : AutoCloseable {
    private val effects = LinkedHashSet<VfxEffect>()
    private val active = LinkedHashSet<VfxEffect>()
    private val clocks = IdentityHashMap<VfxEffect, Clock>()

    val hasDraws: Boolean get() = effects.any { it.hasDraws }
    val needsAnimationVariables: Boolean get() = active.any { it.needsAnimationVariables }

    internal fun scene(): Scene? = active.firstOrNull()?.owner?.scene

    fun register(effect: VfxEffect) {
        effects.add(effect)
        if (effect.spec.autoPlay && effect.owner.visibleInHierarchy) {
            val wasEmpty = active.isEmpty()
            active.add(effect)
            if (wasEmpty && active.isNotEmpty()) ActiveSceneVfx.register(this)
        }
    }

    fun refreshRegistration() {
        var anyActive = false
        for (effect in effects) {
            if (!effect.isClosed && effect.spec.autoPlay && effect.owner.visibleInHierarchy) {
                active.add(effect)
                anyActive = true
            } else {
                active.remove(effect)
                clocks.remove(effect)
            }
        }
        if (anyActive) ActiveSceneVfx.register(this) else ActiveSceneVfx.unregister(this)
    }

    fun unregister(effect: VfxEffect) {
        effects.remove(effect)
        active.remove(effect)
        clocks.remove(effect)
        if (active.isEmpty()) ActiveSceneVfx.unregister(this)
    }

    fun updateWorld(sceneToWorld: Matrix4dc, camera: Vec3, animation: AnimatorEvaluationContext?) {
        refreshRegistration()
        for (effect in active.toList()) {
            clocks.getOrPut(effect) { Clock() }.updateWorld(effect, sceneToWorld, camera, animation)
        }
    }

    fun updatePreview(
        seconds: Float?,
        emittingAt: ((owner: SceneObject, bindingId: UUID, time: Float) -> Boolean)?,
    ) {
        refreshRegistration()
        for (effect in active.toList()) {
            clocks.getOrPut(effect) { Clock() }.updatePreview(effect, seconds, emittingAt)
        }
    }

    override fun close() {
        ActiveSceneVfx.unregister(this)
        active.clear()
        effects.clear()
        clocks.clear()
    }

    private class Clock {
        private val local = Matrix4f()
        private var worldPlacement: Matrix4d? = null
        private var lastGameTime = Float.NaN
        private var simulationFrame = Long.MIN_VALUE
        private var conditionMet = true
        private var played = 0f

        fun updateWorld(
            effect: VfxEffect,
            sceneToWorld: Matrix4dc,
            camera: Vec3,
            animation: AnimatorEvaluationContext?,
        ) {
            val spec = effect.spec
            if (!effect.owner.visibleInHierarchy || !spec.autoPlay) {
                lastGameTime = Float.NaN
                simulationFrame = Long.MIN_VALUE
                effect.pause()
                return
            }
            val frame = TickHandler.renderFrame
            if (simulationFrame == frame) return
            simulationFrame = frame

            val condition = spec.activeWhile.source
            if (condition.isBlank()) conditionMet = true
            else if (animation != null) {
                conditionMet = animation.entity == null || AnimatorExpressionEvaluator.condition(condition, animation)
            }
            val emitting = spec.emitting && conditionMet
            val placement = worldPlacement ?: Matrix4d().also { worldPlacement = it }
            placement.set(sceneToWorld).mul(local.set(
                effect.owner.worldTransform.m00, effect.owner.worldTransform.m10, effect.owner.worldTransform.m20, effect.owner.worldTransform.m30,
                effect.owner.worldTransform.m01, effect.owner.worldTransform.m11, effect.owner.worldTransform.m21, effect.owner.worldTransform.m31,
                effect.owner.worldTransform.m02, effect.owner.worldTransform.m12, effect.owner.worldTransform.m22, effect.owner.worldTransform.m32,
                effect.owner.worldTransform.m03, effect.owner.worldTransform.m13, effect.owner.worldTransform.m23, effect.owner.worldTransform.m33,
            ))
            val origin = Vec3(placement.m30(), placement.m31(), placement.m32())
            advance(effect, emitting, camera, origin, null, TickHandler.gameTime)
        }

        fun updatePreview(
            effect: VfxEffect,
            seconds: Float?,
            emittingAt: ((owner: SceneObject, bindingId: UUID, time: Float) -> Boolean)?,
        ) {
            val spec = effect.spec
            if (!effect.owner.visibleInHierarchy || !spec.autoPlay) {
                lastGameTime = Float.NaN
                effect.pause()
                return
            }
            val pos = effect.owner.worldTransform.getTranslation()
            val origin = Vec3(pos.x.toDouble(), pos.y.toDouble(), pos.z.toDouble())
            if (seconds == null) {
                val now = (System.nanoTime() - PreviewEpoch) / NANOS_PER_TICK
                advance(effect, spec.emitting, Vec3.ZERO, origin, PreviewFloor, now)
            } else {
                seek(effect, origin, PreviewFloor, seconds) { at ->
                    emittingAt?.invoke(effect.owner, effect.id, at) ?: spec.emitting
                }
            }
        }

        private fun advance(
            effect: VfxEffect,
            emitting: Boolean,
            cameraPosition: Vec3,
            origin: Vec3,
            environment: VfxEnvironment?,
            now: Float,
        ) {
            effect.environment = environment ?: VfxWorldEnvironment(Minecraft.getInstance().level ?: return)
            val dt = when {
                lastGameTime.isNaN() -> 0f
                else -> ((now - lastGameTime) / TICKS_PER_SECOND).coerceIn(0f, MAX_STEP_SECONDS)
            }
            lastGameTime = now
            val partialTick = if (environment == null) TickHandler.partialTick else now.mod(1f)
            place(effect, cameraPosition, origin, now, partialTick)
            effect.emit(emitting)
            effect.update(dt)
            effect.updateFrame()
        }

        private fun seek(
            effect: VfxEffect,
            origin: Vec3,
            environment: VfxEnvironment,
            seconds: Float,
            emittingAt: (Float) -> Boolean,
        ) {
            effect.environment = environment
            val now = seconds * TICKS_PER_SECOND
            place(effect, Vec3.ZERO, origin, now, now.mod(1f))
            effect.seek(played, seconds, emittingAt = emittingAt) { dt ->
                effect.budget = VfxBudget.share(1)
                effect.update(dt)
            }
            played = seconds.coerceAtLeast(0f)
            effect.updateFrame()
        }

        private fun place(effect: VfxEffect, cameraPosition: Vec3, origin: Vec3, now: Float, partialTick: Float) {
            effect.moveTo(origin)
            effect.setCamera(cameraPosition)
            effect.partialTick = partialTick
            effect.gameTime = now
            effect.budget = VfxBudget.share(1)
        }
    }

    private companion object {
        const val TICKS_PER_SECOND = 20f
        const val MAX_STEP_SECONDS = 0.25f
    }
}

/** Self-contained update loop for all active world [SceneVfxEffects]. */
@ClientOnly
internal object ActiveSceneVfx {
    private val systems = Collections.newSetFromMap(IdentityHashMap<SceneVfxEffects, Boolean>())
    private val sceneToWorld = Matrix4d()
    private val rotation = Quaternionf()
    private val animation = AnimatorEvaluationContext()

    val activeCount: Int get() = systems.size

    fun register(vfx: SceneVfxEffects) {
        systems.add(vfx)
    }

    fun unregister(vfx: SceneVfxEffects) {
        systems.remove(vfx)
    }

    @SubscribeEvent(5)
    fun onUpdateVfx(event: RenderLevelStageEvent) {
        if (event.stage != RenderStage.AFTER_SKY || systems.isEmpty()) return
        val level = Minecraft.getInstance().level ?: return
        for (vfx in systems.toList()) {
            if (!vfx.hasDraws) {
                systems.remove(vfx)
                continue
            }
            val scene = vfx.scene() ?: continue
            if (scene.isClosed) {
                systems.remove(vfx)
                continue
            }
            val host = scene.context.capability(Entity::class) ?: continue
            if (host.level() !== level || host.isRemoved) continue
            val position = hostPosition(host, event.partialTick)
            val hostRot = hostRotation(host, event.partialTick)
            sceneToWorld.translation(position.x, position.y, position.z)
                .rotate(rotation.set(hostRot.x, hostRot.y, hostRot.z, hostRot.w))
            val variables = if (vfx.needsAnimationVariables) {
                animation.also { fillAnimationVariables(it, host, event.partialTick) }
            } else null
            vfx.updateWorld(sceneToWorld, event.camera.position, variables)
        }
    }
}

/** One placed effect, already advanced, with the matrix that places it in front of the camera. */
class VfxBoneBinding(val effect: VfxEffect, val placement: Matrix4f)

/** The ground of an effect played in a preview: the floor the model stands on, at its origin. */
private val PreviewFloor = VfxPlaneEnvironment()

private const val NANOS_PER_TICK = 50_000_000f

/** When previews started counting, so their clock stays small enough for a float to keep its fractions. */
private val PreviewEpoch = System.nanoTime()
