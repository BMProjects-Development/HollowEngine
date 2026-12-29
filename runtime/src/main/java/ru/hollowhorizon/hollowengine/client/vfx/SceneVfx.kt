package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.LightTexture
import net.minecraft.world.entity.Entity
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4dc
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.handlers.TickHandler
import ru.hollowhorizon.hollowengine.client.scene.WorldSceneSystem
import ru.hollowhorizon.hollowengine.client.scene.WorldSceneSystems
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxViewEffect
import ru.hollowhorizon.hollowengine.common.data.NbtDataStore
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngine
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.*
import kotlin.math.ceil
import kotlin.random.Random
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

internal val Scene.vfxEffects: SceneVfxEffects?
    get() = extensionOrNull()

/**
 * Per-scene standalone VFX simulation host.
 */
class SceneVfxEffects(internal val offscreen: Boolean = false) : AutoCloseable, WorldSceneSystem {
    internal val viewEffects = linkedSetOf<VfxViewEffect<*>>()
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
    internal val sceneAxes = MutableMat4f().setIdentity()
    internal val inverseSceneAxes = MutableMat4f().setIdentity()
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

    private var lastGameTime = Float.NaN
    private var worldSimFrame = Long.MIN_VALUE
    private var lastPreviewTime = Float.NaN
    private var previewPlayed = 0f
    private var hasAnchoredWorld = false
    private val lightCursor = MutableVec3f()

    val emitters: List<VfxEmitter>
        get() {
            ensureTopology()
            return orderedEmitters
        }

    val hasDraws: Boolean get() = !isClosed && activeBehaviors.isNotEmpty()
    internal val hasSimulation: Boolean get() = registered.isNotEmpty()
    internal val hasParticleLights: Boolean
        get() = hasDraws && emitters.any { it.lightBranches.isNotEmpty() && it.isNodeActive }
    internal val hasParticleDecals: Boolean
        get() = hasDraws && emitters.any { it.decalBranches.isNotEmpty() && it.isNodeActive }
    internal var timelineDriven = false
        private set

    private fun setTimelineTime(seconds: Float) {
        timelineDriven = true
        time = seconds
        environment = PreviewFloor
        gameTime = seconds * TICKS_PER_SECOND
        partialTick = gameTime.mod(1f)
    }

    internal fun advanceTimeline(seconds: Float, dt: Float) {
        setTimelineTime(seconds)
        update(dt)
    }

    internal fun finishTimelineFrame(seconds: Float, changed: Boolean) {
        setTimelineTime(seconds)
        if (changed) update(0f) else repose()
        updateFrame()
    }

    internal fun releaseTimeline() {
        timelineDriven = false
        lastGameTime = Float.NaN
        lastPreviewTime = Float.NaN
        previewPlayed = time
    }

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
            if (isPaused && !isStopping) return false
            if (isStopping) return activeBehaviors.all { !it.isNodeActive || it.isIdle }
            var emitting = false
            for (behavior in activeBehaviors) {
                if (behavior !is VfxEmitter || !behavior.isNodeActive) continue
                emitting = true
                if (!behavior.isFinished) return false
            }
            return emitting || activeBehaviors.all { !it.isNodeActive || it.isIdle }
        }

    override fun shouldRemove(): Boolean = !hasDraws

    override fun updateWorld(scene: Scene, host: Entity, sceneToWorld: Matrix4dc, cameraPosition: Vec3) {
        if (host.isRemoved) return
        updateWorld(sceneToWorld, cameraPosition)
    }

    fun register(behavior: VfxBehaviorComponent<*>) {
        val wasInactive = activeBehaviors.isEmpty()
        if (activeBehaviors.add(behavior)) topologyDirty = true
        if (registered.add(behavior)) {
            behavior.runtime = this
            behavior.seed = computeNodeSeed(behavior.owner, registered.size)
            if (!offscreen) behavior.owner.scene.poseEngine.hasLiveEffects = { hasDraws }
            topologyDirty = true
        } else {
            behavior.runtime = this
        }
        if (!offscreen && wasInactive) ActiveSceneVfx.register(behavior.owner.scene, this)
    }

    internal fun onBehaviorSuspended(behavior: VfxBehaviorComponent<*>) {
        if (!activeBehaviors.remove(behavior)) return
        topologyDirty = true
        if (activeBehaviors.isEmpty()) ActiveSceneVfx.unregister(this)
    }

    fun unregister(behavior: VfxBehaviorComponent<*>) {
        val wasActive = activeBehaviors.remove(behavior)
        if (registered.remove(behavior)) {
            topologyDirty = true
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
            if (isPaused && behavior !is VfxEmitter) return@forEach
            behavior.collect(into, placement)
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
        val point = emitter.toWorldOffset(emitter.particles.positionX[slot], emitter.particles.positionY[slot],
            emitter.particles.positionZ[slot], lightCursor)
        return environment.lightAt(origin.x + point.x, origin.y + point.y, origin.z + point.z)
    }

    fun lightAt(point: Vec3f): Int {
        if (!readsLightFlag) return LightTexture.FULL_BRIGHT
        return environment.lightAt(origin.x + point.x, origin.y + point.y, origin.z + point.z)
    }

    /** WorldSceneSystems supplies a rigid transform. Keep the double-precision origin separate. */
    internal fun orient(sceneToWorld: Matrix4dc) {
        sceneAxes.set(
            sceneToWorld.m00().toFloat(), sceneToWorld.m10().toFloat(), sceneToWorld.m20().toFloat(), 0f,
            sceneToWorld.m01().toFloat(), sceneToWorld.m11().toFloat(), sceneToWorld.m21().toFloat(), 0f,
            sceneToWorld.m02().toFloat(), sceneToWorld.m12().toFloat(), sceneToWorld.m22().toFloat(), 0f,
            0f, 0f, 0f, 1f,
        )
        sceneAxes.transpose(inverseSceneAxes)
    }

    fun updateWorld(sceneToWorld: Matrix4dc, viewCamera: Vec3) {
        val frame = TickHandler.renderFrame
        if (worldSimFrame == frame) return
        val level = Minecraft.getInstance().level ?: return
        worldSimFrame = frame
        environment = VfxWorldEnvironment(level)
        orient(sceneToWorld)
        val nextOrigin = Vec3(sceneToWorld.m30(), sceneToWorld.m31(), sceneToWorld.m32())
        advance(nextOrigin, viewCamera, TickHandler.gameTime, TickHandler.partialTick)
    }

    /** The owner advances the scene once per frame, independently of how often it is drawn. */
    internal fun updateOffscreen(viewCamera: Vec3, ticks: Float, partialTick: Float) {
        check(offscreen)
        advance(Vec3.ZERO, viewCamera, ticks, partialTick)
    }

    private fun advance(nextOrigin: Vec3, viewCamera: Vec3, now: Float, partial: Float) {
        val dt = when {
            lastGameTime.isNaN() -> 0f
            else -> ((now - lastGameTime) / TICKS_PER_SECOND).coerceIn(0f, MAX_STEP_SECONDS)
        }
        if (dt > 0f && hasAnchoredWorld) {
            setVelocity(
                ((nextOrigin.x - origin.x) / dt).toFloat(),
                ((nextOrigin.y - origin.y) / dt).toFloat(),
                ((nextOrigin.z - origin.z) / dt).toFloat(),
            )
        }
        lastGameTime = now
        moveTo(nextOrigin)
        setCamera(viewCamera)
        partialTick = partial
        gameTime = now
        budget = VfxBudget.share(1)
        update(dt)
        updateFrame()
    }

    fun updatePreview(seconds: Float?, viewCamera: Vec3 = Vec3.ZERO) {
        if (timelineDriven) {
            setCamera(viewCamera)
            return
        }
        environment = PreviewFloor
        if (seconds == null) {
            val now = PreviewEpoch.elapsedNow().toDouble(DurationUnit.SECONDS).toFloat() * TICKS_PER_SECOND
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
        registered.forEach { it.stop(immediate = true); it.close() }
        activeBehaviors.clear()
        viewEffects.clear()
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
        for (behavior in registered) {
            if (behavior is VfxEmitter && behavior.isNodeActive) behavior.syncChildren()
        }
        if (!topologyDirty) return
        topologyDirty = false
        val sorted = registered
            .filterNot { it.owner.isRemoved }
            .sortedBy { depthOf(it.owner) }
        orderedBehaviors = sorted
        orderedEmitters = buildList {
            for (behavior in sorted) {
                if (behavior is VfxEmitter) {
                    add(behavior)
                    behavior.collectEmitters(this)
                }
            }
        }
        readsLightFlag = activeBehaviors.any { it.readsLight }
        sorted.forEach { behavior ->
            behavior.runtime = this
            behavior.ensureBound()
        }
        if (isPaused) {
            orderedEmitters.forEach(VfxEmitter::hold)
            orderedBehaviors.forEach(VfxBehaviorComponent<*>::pause)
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

internal object ActiveSceneVfx {
    val activeCount: Int get() = WorldSceneSystems.activeCountOf(SceneVfxEffects::class.java)

    fun register(scene: Scene, vfx: SceneVfxEffects) = WorldSceneSystems.register(scene, vfx)

    fun unregister(vfx: SceneVfxEffects) = WorldSceneSystems.unregister(vfx)
}

class VfxRenderEntry(val behavior: VfxBehaviorComponent<*>, val placement: Matrix4f)

private val PreviewFloor = VfxPlaneEnvironment()
private val PreviewEpoch = TimeSource.Monotonic.markNow()
