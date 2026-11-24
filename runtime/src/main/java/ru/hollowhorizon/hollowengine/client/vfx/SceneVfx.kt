package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.client.Minecraft
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.joml.*
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorExpressionEvaluator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.fillAnimationVariables
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.SceneComponentKey
import ru.hollowhorizon.hollowengine.client.scene.SceneDrawSystem
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.common.colliders.hostPosition
import ru.hollowhorizon.hollowengine.common.colliders.hostRotation
import ru.hollowhorizon.hollowengine.common.colliders.hostScale
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage
import ru.hollowhorizon.hollowengine.common.scene.ComponentActivity
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import ru.hollowhorizon.hollowengine.common.vfx.VfxEffect
import java.util.*

internal val ClientSceneContext.vfx: SceneVfx?
    get() = systemFor(VfxComponent::class) as? SceneVfx

/** Owns playback for all VFX bindings in a scene. */
internal class SceneVfx : SceneDrawSystem {
    private val effects = HashMap<SceneComponentKey, VfxBoundEffect>()
    private val active = LinkedHashSet<VfxBoundEffect>()

    override val hasDraws: Boolean get() = active.isNotEmpty()
    val needsAnimationVariables: Boolean get() = active.any { it.needsAnimationVariables }

    internal fun scene(): Scene? = active.firstOrNull()?.scene

    override fun onStateChanged(binding: SceneComponentKey, state: ComponentActivity) {
        when (state) {
            ComponentActivity.ACTIVE -> {
                val wasEmpty = active.isEmpty()
                active.add(effects.getOrPut(binding) { VfxBoundEffect(binding) })
                if (wasEmpty && active.isNotEmpty()) ActiveSceneVfx.register(this)
            }

            ComponentActivity.SUSPENDED -> effects[binding]?.let {
                active.remove(it)
                it.pause()
                if (active.isEmpty()) ActiveSceneVfx.unregister(this)
            }

            ComponentActivity.REMOVED -> effects.remove(binding)?.let {
                active.remove(it)
                it.close()
                if (active.isEmpty()) ActiveSceneVfx.unregister(this)
            }
        }
    }

    fun updateWorld(sceneToWorld: Matrix4dc, camera: Vec3, animation: AnimatorEvaluationContext?) {
        for (effect in active) effect.updateWorld(sceneToWorld, camera, animation)
    }

    fun updatePreview(seconds: Float?, emittingAt: ((bone: String?, id: String, time: Float) -> Boolean)?) {
        for (effect in active) effect.updatePreview(seconds, emittingAt)
    }

    override fun collect(frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        for (effect in active) effect.collect(frame, sceneToView)
    }
}

/** Self-contained update loop for all active world [SceneVfx] systems. */
@ClientOnly
internal object ActiveSceneVfx {
    private val systems = Collections.newSetFromMap(IdentityHashMap<SceneVfx, Boolean>())
    private val sceneToWorld = Matrix4d()
    private val rotation = Quaternionf()
    private val animation = AnimatorEvaluationContext()

    val activeCount: Int get() = systems.size

    fun register(vfx: SceneVfx) {
        systems.add(vfx)
    }

    fun unregister(vfx: SceneVfx) {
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
            val scale = hostScale(host, event.partialTick)
            sceneToWorld.translation(position.x, position.y, position.z)
                .rotate(rotation.set(hostRot.x, hostRot.y, hostRot.z, hostRot.w))
                .scale(scale.x.toDouble(), scale.y.toDouble(), scale.z.toDouble())
            val variables = if (vfx.needsAnimationVariables) {
                animation.also { fillAnimationVariables(it, host, event.partialTick) }
            } else null
            vfx.updateWorld(sceneToWorld, event.camera.position, variables)
        }
    }
}

private class VfxBoundEffect(private val key: SceneComponentKey) {
    val scene: Scene get() = key.owner.scene
    private val node get() = key.owner
    private val value get() = key.value as? VfxComponent
    private var asset = ""
    private var own: VfxEffect? = null
    private var native = false
    private var authoredRevision = 0
    private var assetRevision = -1
    private val local = Matrix4f()
    private var worldPlacement: Matrix4d? = null

    private var lastGameTime = Float.NaN
    private var simulationFrame = Long.MIN_VALUE

    private var binding: VfxBoneBinding? = null

    private var emitting = true
    private var conditionMet = true

    val needsAnimationVariables: Boolean
        get() = node.modelVisible && value?.activeWhile?.source?.isNotBlank() == true

    fun pause() {
        lastGameTime = Float.NaN
        simulationFrame = Long.MIN_VALUE
        binding?.instance?.pause()
    }

    fun close() {
        pause()
        binding?.instance?.close()
        binding = null
    }

    /** Advance once even if the level prepares several views of the same scene in a frame. */
    fun updateWorld(sceneToWorld: Matrix4dc, camera: Vec3, animation: AnimatorEvaluationContext?) {
        val spec = playableValue() ?: return pause()
        val frame = TickHandler.renderFrame
        if (simulationFrame == frame) return
        simulationFrame = frame

        use(spec)
        val condition = spec.activeWhile.source
        if (condition.isBlank()) conditionMet = true
        else if (animation != null) {
            conditionMet = animation.entity == null || AnimatorExpressionEvaluator.condition(condition, animation)
        }
        emitting = spec.emitting && conditionMet
        val placement = worldPlacement ?: Matrix4d().also { worldPlacement = it }
        placement.set(sceneToWorld).mul(node.worldTransform.copyTo(local))
        val origin = Vec3(placement.m30(), placement.m31(), placement.m32())
        advance(camera, origin, null, TickHandler.gameTime)
    }

    fun updatePreview(seconds: Float?, emittingAt: ((bone: String?, id: String, time: Float) -> Boolean)?) {
        val spec = playableValue() ?: return pause()
        use(spec)
        emitting = spec.emitting
        node.worldTransform.copyTo(local)
        val origin = Vec3(local.m30().toDouble(), local.m31().toDouble(), local.m32().toDouble())
        if (seconds == null) {
            val now = (System.nanoTime() - PreviewEpoch) / NANOS_PER_TICK
            advance(Vec3.ZERO, origin, PreviewFloor, now)
        } else {
            val bone = node.modelSource?.let { node.poseName }
            seek(origin, PreviewFloor, seconds) { at -> emittingAt?.invoke(bone, spec.id, at) ?: spec.emitting }
        }
    }

    fun collect(frame: RenderFrame, sceneToView: Matrix4fc) {
        val playing = binding ?: return
        val spec = playableValue() ?: return
        if (native != (spec.timeline != null) || spec.effect != asset || spec.ownEffect != own) return
        val placement = frame.vfx().submit(frame, playing)
        node.worldTransform.copyTo(placement).mulLocal(sceneToView)
    }

    private fun playableValue() = value?.takeIf {
        node.modelVisible && it.autoPlay && (it.timeline != null || it.effect.isNotBlank() || it.ownEffect != null)
    }

    private fun advance(
        cameraPosition: Vec3,
        origin: Vec3,
        environment: VfxEnvironment?,
        now: Float,
    ) {
        val playing = binding?.instance ?: create(environment) ?: return
        val dt = when {
            lastGameTime.isNaN() -> 0f
            else -> ((now - lastGameTime) / TICKS_PER_SECOND).coerceIn(0f, MAX_STEP_SECONDS)
        }
        lastGameTime = now

        val partialTick = if (environment == null) TickHandler.partialTick else now.mod(1f)
        place(playing, cameraPosition, origin, now, partialTick)
        playing.emit(emitting)
        playing.update(dt)
        playing.updateFrame()
    }

    /** Seconds into the clock [seek] is given that the effect has been played to. */
    private var played = 0f

    /**
     * Puts the effect where it is [seconds] into a clock it does not keep, as a preview does that follows a
     * timeline; see [VfxInstance.seek]. [emittingAt] says when on that clock the effect makes particles.
     */
    private fun seek(origin: Vec3, environment: VfxEnvironment, seconds: Float, emittingAt: (Float) -> Boolean) {
        val playing = binding?.instance ?: create(environment)?.also { played = 0f } ?: return
        val now = seconds * TICKS_PER_SECOND
        place(playing, Vec3.ZERO, origin, now, now.mod(1f))
        playing.seek(played, seconds, emittingAt = emittingAt) { dt ->
            playing.budget = VfxBudget.share(1)
            playing.update(dt)
        }
        played = seconds.coerceAtLeast(0f)
        playing.updateFrame()
    }

    /** Supplies the origin and camera in the same coordinate space. */
    private fun place(playing: VfxInstance, cameraPosition: Vec3, origin: Vec3, now: Float, partialTick: Float) {
        playing.moveTo(origin)
        playing.setCamera(cameraPosition)
        playing.partialTick = partialTick
        playing.gameTime = now
        playing.budget = VfxBudget.share(1)
    }

    /**
     * Plays [asset], or [own] in its place, from now on. A change that only moves or switches nodes keeps the
     * running effect; any other starts it over.
     */
    private fun use(spec: VfxComponent) {
        val asset = spec.effect
        val own = spec.ownEffect
        val nextNative = spec.timeline != null
        val currentRevision = if (!nextNative && own == null && asset.isNotBlank()) VfxAssets.revision else assetRevision
        if (nextNative == native && asset == this.asset && own == this.own &&
            (!native || authoredRevision == node.branchRevision) &&
            currentRevision == assetRevision
        ) return
        val playing = binding?.instance
        val keeps = playing != null && nextNative == native && currentRevision == assetRevision && if (native) {
            playing.adoptScenePlacement(node)
        } else {
            val next = own ?: VfxAssets[asset]
            asset == this.asset && next != null && playing.adoptPlacement(next)
        }
        native = nextNative
        authoredRevision = node.branchRevision
        assetRevision = currentRevision
        this.asset = asset
        this.own = own
        if (!keeps) {
            binding?.instance?.close()
            binding = null
        }
    }

    /** Starts the effect in [environment], or in the world when none is given. */
    private fun create(environment: VfxEnvironment?): VfxInstance? {
        val surroundings = environment ?: VfxWorldEnvironment(Minecraft.getInstance().level ?: return null)
        val instance = when {
            native -> VfxInstance(node, node.address.toString(), surroundings)
            own != null -> VfxInstance(checkNotNull(own), asset, surroundings)
            else -> VfxAssets.instantiate(asset, surroundings) ?: return null
        }
        binding = VfxBoneBinding(instance, Matrix4f())
        return instance
    }

    private companion object {
        const val TICKS_PER_SECOND = 20f
        const val MAX_STEP_SECONDS = 0.25f
    }
}

/** One placed effect, already advanced, with the matrix that places it in front of the camera. */
class VfxBoneBinding(val instance: VfxInstance, val placement: Matrix4f)

/** What the attachment plays: its own copy of the effect, or the file; null while the file is missing. */
fun VfxComponent.played(): VfxEffect? = ownEffect ?: VfxAssets[effect]

/** The ground of an effect played in a preview: the floor the model stands on, at its origin. */
private val PreviewFloor = VfxPlaneEnvironment()

private const val NANOS_PER_TICK = 50_000_000f

/** When previews started counting, so their clock stays small enough for a float to keep its fractions. */
private val PreviewEpoch = System.nanoTime()
