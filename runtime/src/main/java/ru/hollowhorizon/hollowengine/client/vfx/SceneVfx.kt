package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4d
import org.joml.Matrix4dc
import org.joml.Matrix4f
import org.joml.Quaternionf
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.colliders.hostPosition
import ru.hollowhorizon.hollowengine.common.colliders.hostRotation
import ru.hollowhorizon.hollowengine.common.data.NbtDataStore
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderLevelStageEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderStage
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*
import kotlin.math.ceil
import kotlin.random.Random

internal val Scene.vfxEffects: SceneVfxEffects?
    get() = extensionOrNull()

/**
 * Per-scene standalone VFX simulation host.
 *
 * Manages every active [VfxBehaviorComponent] in a [Scene] (emitters, particle renderers, ribbons,
 * decals, sounds, camera shakes, sky/post passes) directly on its owning [SceneObject] — without
 * needing a separate controller component.
 */
class SceneVfxEffects : AutoCloseable {
    private val registered = LinkedHashSet<VfxBehaviorComponent<*>>()
    private val activeBehaviors = LinkedHashSet<VfxBehaviorComponent<*>>()
    private var orderedBehaviors: List<VfxBehaviorComponent<*>> = emptyList()
    private var orderedEmitters: List<VfxEmitter> = emptyList()
    private var topologyDirty = true
    private var readsLightFlag = false

    var asset: String = ""
    var environment: VfxEnvironment = VfxEnvironment.EMPTY
    var seed: Int = Random.nextInt()
        private set

    var origin: Vec3 = Vec3.ZERO
        private set
    var anchor: Vec3 = Vec3.ZERO
        private set
    val originMinusAnchor = MutableVec3f()
    val camera = MutableVec3f()

    var time: Float = 0f
        private set
    var velocityX: Float = 0f
        private set
    var velocityY: Float = 0f
        private set
    var velocityZ: Float = 0f
        private set

    var partialTick: Float = 0f
    var gameTime: Float = 0f
    var budget: Int = Int.MAX_VALUE
    var data: Map<String, Float> = emptyMap()
        private set

    var isStopping: Boolean = false
        private set
    var isPaused: Boolean = false
        private set
    internal var isClosed: Boolean = false
        private set

    private var lastWorldTime = Float.NaN
    private var worldSimFrame = Long.MIN_VALUE
    private var lastPreviewTime = Float.NaN
    private var previewPlayed = 0f
    private var hasAnchoredWorld = false
    private val lightCursor = MutableVec3f()

    val behaviors: List<VfxBehaviorComponent<*>>
        get() {
            ensureTopology()
            return orderedBehaviors
        }

    val emitters: List<VfxEmitter>
        get() {
            ensureTopology()
            return orderedEmitters
        }

    val hasDraws: Boolean get() = !isClosed && activeBehaviors.isNotEmpty()
    val needsAnimationVariables: Boolean get() = false

    val readsLight: Boolean
        get() {
            ensureTopology()
            return readsLightFlag
        }

    val particleCount: Int
        get() {
            ensureTopology()
            return orderedEmitters.sumOf { it.particles.count }
        }

    val isFinished: Boolean
        get() {
            ensureTopology()
            return when {
                isStopping -> orderedBehaviors.all { it.isIdle }
                orderedEmitters.isNotEmpty() -> orderedEmitters.all { it.isFinished }
                else -> orderedBehaviors.all { it.isIdle }
            }
        }

    internal fun scene(): Scene? = registered.firstOrNull()?.owner?.scene

    fun register(behavior: VfxBehaviorComponent<*>) {
        val wasInactive = activeBehaviors.isEmpty()
        activeBehaviors.add(behavior)
        if (registered.add(behavior)) {
            behavior.runtime = this
            behavior.seed = computeNodeSeed(behavior.owner, registered.size)
            topologyDirty = true
            rebindDependentChildren(behavior)
        } else {
            behavior.runtime = this
        }
        if (wasInactive) ActiveSceneVfx.register(this)
    }

    internal fun onBehaviorSuspended(behavior: VfxBehaviorComponent<*>) {
        if (activeBehaviors.remove(behavior) && activeBehaviors.isEmpty()) {
            ActiveSceneVfx.unregister(this)
        }
    }

    fun unregister(behavior: VfxBehaviorComponent<*>) {
        val wasActive = activeBehaviors.remove(behavior)
        if (registered.remove(behavior)) {
            topologyDirty = true
            rebindDependentChildren(behavior)
        }
        if (wasActive && activeBehaviors.isEmpty()) ActiveSceneVfx.unregister(this)
    }

    internal fun markTopologyDirty() {
        topologyDirty = true
    }

    fun useSeed(value: Int) {
        if (seed == value) return
        seed = value
        topologyDirty = true
        ensureTopology()
        orderedBehaviors.forEachIndexed { i, b -> b.rebindWithSeed(seed + i * 7919) }
    }

    fun readData(store: NbtDataStore) {
        data = store.numericPaths()
    }

    fun useData(values: Map<String, Float>) {
        data = values
    }

    fun moveTo(position: Vec3, resetAnchor: Boolean = false) {
        if (resetAnchor || !hasAnchoredWorld) {
            anchor = position
            hasAnchoredWorld = true
        }
        origin = position
        originMinusAnchor.set(
            (origin.x - anchor.x).toFloat(),
            (origin.y - anchor.y).toFloat(),
            (origin.z - anchor.z).toFloat(),
        )
    }

    fun setCamera(world: Vec3) {
        camera.set((world.x - origin.x).toFloat(), (world.y - origin.y).toFloat(), (world.z - origin.z).toFloat())
    }

    fun setVelocity(x: Float, y: Float, z: Float) {
        velocityX = x
        velocityY = y
        velocityZ = z
    }

    fun stop(immediate: Boolean) {
        isStopping = true
        ensureTopology()
        orderedBehaviors.forEach { it.stop(immediate) }
    }

    fun pause() {
        if (isPaused) return
        isPaused = true
        ensureTopology()
        orderedEmitters.forEach(VfxEmitter::hold)
        orderedBehaviors.forEach(VfxBehaviorComponent<*>::pause)
    }

    fun resume() {
        if (!isPaused) return
        isPaused = false
        ensureTopology()
        orderedEmitters.forEach(VfxEmitter::release)
    }

    fun emit(emitting: Boolean) = if (emitting) resume() else pause()

    fun restart() {
        time = 0f
        isStopping = false
        isPaused = false
        ensureTopology()
        orderedBehaviors.forEach(VfxBehaviorComponent<*>::restart)
        pose()
    }

    fun update(dt: Float) {
        if (dt > 0f && !isPaused) time += dt
        ensureTopology()
        pose()
        orderedBehaviors.forEach { if (it.isNodeActive) it.update(dt) }
    }

    fun updateFrame() {
        ensureTopology()
        orderedBehaviors.forEach { it.frame() }
    }

    fun repose() {
        ensureTopology()
        pose()
    }

    fun collect(into: VfxDrawList, placement: Matrix4f) {
        ensureTopology()
        orderedBehaviors.forEach { behavior ->
            if (isPaused && behavior.owner.parent?.vfxEmitter() == null) return@forEach
            behavior.collect(into, placement)
        }
    }

    internal fun collectInWorld(into: VfxDrawList, placement: Matrix4f, viewCamera: Vec3) {
        val x = camera.x
        val y = camera.y
        val z = camera.z
        setCamera(viewCamera)
        ensureTopology()
        orderedBehaviors.forEach { it.fillContext(this) }
        try {
            collect(into, placement)
        } finally {
            camera.set(x, y, z)
            orderedBehaviors.forEach { it.fillContext(this) }
        }
    }

    fun seek(
        from: Float,
        to: Float,
        maxSteps: Int = MAX_SEEK_STEPS,
        emittingAt: (Float) -> Boolean = { true },
        advance: (Float) -> Unit = ::update,
    ) {
        val target = to.coerceAtLeast(0f)
        var at = from
        if (target < at) {
            restart()
            at = 0f
        }
        val distance = target - at
        if (distance <= 1.0e-4f) {
            emit(emittingAt(target))
            advance(0f)
            return
        }
        val steps = ceil(distance / SEEK_STEP).toInt().coerceIn(1, maxSteps)
        val step = distance / steps
        for (index in 1..steps) {
            emit(emittingAt(at + step * index))
            advance(step)
        }
    }

    fun requestParticle(): Boolean {
        if (budget <= 0) return false
        budget--
        return true
    }

    fun lightAt(emitter: VfxEmitter, slot: Int): Int {
        if (!readsLightFlag) return LightTexture.FULL_BRIGHT
        val point = emitter.toEffectSpace(slot, lightCursor)
        return environment.lightAt(origin.x + point.x, origin.y + point.y, origin.z + point.z)
    }

    fun lightAt(point: Vec3f): Int {
        if (!readsLightFlag) return LightTexture.FULL_BRIGHT
        return environment.lightAt(origin.x + point.x, origin.y + point.y, origin.z + point.z)
    }

    fun updateWorld(sceneToWorld: Matrix4dc, viewCamera: Vec3) {
        val frame = TickHandler.renderFrame
        if (worldSimFrame == frame) return
        worldSimFrame = frame

        val level = Minecraft.getInstance().level ?: return
        environment = VfxWorldEnvironment(level)
        val nextOrigin = Vec3(sceneToWorld.m30(), sceneToWorld.m31(), sceneToWorld.m32())
        val now = TickHandler.gameTime
        val dt = when {
            lastWorldTime.isNaN() -> 0f
            else -> ((now - lastWorldTime) / TICKS_PER_SECOND).coerceIn(0f, MAX_STEP_SECONDS)
        }
        if (dt > 0f && hasAnchoredWorld) {
            setVelocity(
                ((nextOrigin.x - origin.x) / dt).toFloat(),
                ((nextOrigin.y - origin.y) / dt).toFloat(),
                ((nextOrigin.z - origin.z) / dt).toFloat(),
            )
        }
        lastWorldTime = now
        moveTo(nextOrigin)
        setCamera(viewCamera)
        partialTick = TickHandler.partialTick
        gameTime = now
        budget = VfxBudget.share(1)
        update(dt)
        updateFrame()
    }

    fun updatePreview(seconds: Float?, viewCamera: Vec3 = Vec3.ZERO) {
        environment = PreviewFloor
        if (seconds == null) {
            val now = (System.nanoTime() - PreviewEpoch) / NANOS_PER_TICK
            val dt = when {
                lastPreviewTime.isNaN() -> 0f
                else -> ((now - lastPreviewTime) / TICKS_PER_SECOND).coerceIn(0f, MAX_STEP_SECONDS)
            }
            lastPreviewTime = now
            moveTo(Vec3.ZERO)
            setCamera(viewCamera)
            partialTick = now.mod(1f)
            gameTime = now
            budget = VfxBudget.share(1)
            update(dt)
            updateFrame()
        } else {
            val now = seconds * TICKS_PER_SECOND
            moveTo(Vec3.ZERO)
            setCamera(viewCamera)
            partialTick = now.mod(1f)
            gameTime = now
            seek(previewPlayed, seconds) { dt ->
                budget = VfxBudget.share(1)
                update(dt)
            }
            previewPlayed = seconds.coerceAtLeast(0f)
            updateFrame()
        }
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        ActiveSceneVfx.unregister(this)
        orderedBehaviors.forEach { it.stop(immediate = true); it.close() }
        activeBehaviors.clear()
        registered.clear()
        orderedBehaviors = emptyList()
        orderedEmitters = emptyList()
    }

    private fun pose() {
        orderedBehaviors.forEach {
            it.place()
            it.fillContext(this)
        }
    }

    private fun ensureTopology() {
        if (!topologyDirty) return
        topologyDirty = false
        val sorted = registered
            .filterNot { it.owner.isRemoved }
            .sortedBy { depthOf(it.owner) }
        orderedBehaviors = sorted
        orderedEmitters = sorted.filterIsInstance<VfxEmitter>()
        readsLightFlag = sorted.any { it.readsLight }
        sorted.forEach { behavior ->
            behavior.runtime = this
            behavior.ensureBound()
        }
        if (isPaused) {
            orderedEmitters.forEach(VfxEmitter::hold)
            orderedBehaviors.forEach(VfxBehaviorComponent<*>::pause)
        }
    }

    private fun rebindDependentChildren(behavior: VfxBehaviorComponent<*>) {
        if (behavior !is VfxEmitter) return
        for (child in behavior.owner.children) {
            child.vfxBehavior()?.invalidateBinding()
        }
    }

    private fun depthOf(node: SceneObject): Int {
        var depth = 0
        var cursor = node.parent
        while (cursor != null) {
            depth++
            cursor = cursor.parent
        }
        return depth
    }

    private fun computeNodeSeed(node: SceneObject, order: Int): Int = seed + order * 7919 + node.name.hashCode()

    companion object {
        const val SEEK_STEP = 1f / 30f
        const val MAX_SEEK_STEPS = 600
        private const val TICKS_PER_SECOND = 20f
        private const val MAX_STEP_SECONDS = 0.25f
    }
}

/** Self-contained update loop for all active world [SceneVfxEffects]. */
@ClientOnly
internal object ActiveSceneVfx {
    private val systems = Collections.newSetFromMap(IdentityHashMap<SceneVfxEffects, Boolean>())
    private val sceneToWorld = Matrix4d()
    private val rotation = Quaternionf()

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
            vfx.updateWorld(sceneToWorld, event.camera.position)
        }
    }
}

/** One placed VFX behavior, already simulated, with the scene-to-view placement matrix. */
class VfxRenderEntry(val behavior: VfxBehaviorComponent<*>, val placement: Matrix4f)

/** The ground of an effect played in a preview: the floor the scene stands on, at its origin. */
private val PreviewFloor = VfxPlaneEnvironment()

private const val NANOS_PER_TICK = 50_000_000f
private val PreviewEpoch = System.nanoTime()
