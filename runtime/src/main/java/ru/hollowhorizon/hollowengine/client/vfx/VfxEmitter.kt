package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.client.renderer.LightTexture
import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.utils.math.rotateBy
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxUvAnimationSpec
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Standalone particle emitter component. Simulates SoA particles; child renderer components draw them.
 */
class VfxEmitter(
    owner: SceneObject,
    componentId: UUID,
    spec: VfxEmitterSpec,
) : VfxBehaviorComponent<VfxEmitterSpec>(owner, componentId, spec) {
    var particles: VfxParticles = VfxParticles(spec.emission.maxParticles.coerceIn(1, MAX_PARTICLES_PER_EMITTER))
        private set

    val simToRender: MutableMat4f = MutableMat4f().setIdentity()

    private var random = Random(seed)

    private var rate: VfxFloatSampler = scalar("emission.rate", spec.emission.rate, 0f)
    private var shape: VfxEmitterShape = VfxEmitterShape(spec.shape, this)

    private var lifetime: VfxFloatSampler = scalar("spawn.lifetime", spec.spawn.lifetime, 1f)
    private var speed: VfxFloatSampler = scalar("spawn.speed", spec.spawn.speed, 0f)
    private var offset: VfxVec3Sampler = vector("spawn.offset", spec.spawn.offset, 0f)
    private var inheritVelocity: VfxFloatSampler = scalar("spawn.inheritVelocity", spec.spawn.inheritVelocity, 0f)

    private var gravity: VfxFloatSampler = scalar("motion.gravity", spec.motion.gravity, 0f, VfxRangeMode.PER_PARTICLE)
    private var drag: VfxFloatSampler = scalar("motion.drag", spec.motion.drag, 0f, VfxRangeMode.PER_PARTICLE)

    private var modules: List<VfxModule> = emptyList()

    /** Set when this emitter spawns from the particles of the emitter it sits under. */
    internal var subInput: VfxSubEmitterInput? = null
        private set

    /** The renderers directly under this emitter look up their channels here while it simulates. */
    private val looks = ArrayList<VfxParticleLook>()
    private val children = VfxEmitterBlueprints()

    override val rendersDraws: Boolean get() = true

    override val hasDraws: Boolean
        get() {
            if (!isNodeActive) return false
            syncChildren()
            return children.hasDraws
        }

    override val readsLight: Boolean
        get() {
            syncChildren()
            return children.readsLight
        }

    fun addLook(look: VfxParticleLook) {
        if (look !in looks) looks += look
    }

    fun removeLook(look: VfxParticleLook) {
        if (looks.remove(look)) look.close()
    }

    /** The flipbook grid the renderer cuts the material region into; one cell without a flipbook. */
    var uvColumns: Int = 1
        private set
    var uvRows: Int = 1
        private set

    val enabled: Boolean get() = owner.enabled

    var age: Float = 0f
        private set

    private var sleepLeft: Float = 0f
    private var spawnDebt: Float = 0f
    private var born: Int = 0
    private var stopping: Boolean = false
    private var held: Boolean = false
    private var sampleLight = false

    private val sourceExhausted: Boolean
        get() {
            if (particles.count > 0) return false
            if (stopping) return true
            val input = subInput ?: return !spec.emission.loop && isExpired()
            return input.events.size == 0 && input.source.sourceExhausted
        }

    val isFinished: Boolean get() = sourceExhausted && children.isFinished

    override val isIdle: Boolean get() = particles.count == 0 && children.isIdle

    private val spawnOrigin = MutableVec3f()
    private var spawnRotation: QuatF = QuatF.IDENTITY
    private val spawnScale = MutableVec3f(Vec3f.ONES)

    private val scratchPosition = MutableVec3f()
    private val scratchDirection = MutableVec3f()
    private val scratchVector = MutableVec3f()

    var stepVelocityX: Float = 0f
    var stepVelocityY: Float = 0f
    var stepVelocityZ: Float = 0f

    var previousX: Float = 0f
    var previousY: Float = 0f
    var previousZ: Float = 0f

    init {
        rebuildSamplersAndModules()
        restart()
    }

    override fun activate() {
        children.markDirty()
        super.activate()
        syncChildren()
    }

    override fun suspend() {
        children.suspendAll()
        super.suspend()
    }

    override fun close() {
        children.removeAll()
        subInput?.close()
        subInput = null
    }

    override fun onBind() {
        val targetCapacity = spec.emission.maxParticles.coerceIn(1, MAX_PARTICLES_PER_EMITTER)
        if (particles.capacity != targetCapacity) {
            looks.forEach { it.close() }
            looks.clear()
            particles = VfxParticles(targetCapacity)
            restart()
            children.invalidateBindings()
        } else if (born == 0 && age == 0f) {
            random = Random(seed)
            context.rng = random
            spawnDebt = spec.emission.burst.toFloat()
            rollEmitterRandoms()
        }
        rebuildSamplersAndModules()
        syncChildren()
    }

    override fun rebindWithSeed(nextSeed: Int) {
        super.rebindWithSeed(nextSeed)
        children.rebindSeeds(nextSeed)
        refreshLooks()
    }

    internal fun syncChildren() {
        if (!active) return
        val host = runtime ?: return
        if (children.sync(this, host)) refreshLooks()
    }

    /** A paused preview may render edited channels without a simulation step. */
    private fun refreshLooks() {
        for (look in looks) {
            if (!look.needsRefresh) continue
            for (slot in 0 until particles.count) {
                fillParticleContext(slot)
                look.step(slot, context)
            }
        }
    }

    internal val meshBranches get() = children.meshes
    internal val lightBranches get() = children.branches.lights
    internal val decalBranches get() = children.branches.decals

    internal fun collectEmitters(out: MutableList<VfxEmitter>) = children.collectEmitters(out)

    internal fun findBlueprint(node: SceneObject): VfxBehaviorComponent<*>? = children.find(node)

    private var boundMaxParticles: Int = -1
    private var boundSubEmission: VfxSubEmission? = null
    private var boundShapeModel: String = ""

    override fun requiresFullRebind(paths: Set<SchemaPath>?): Boolean {
        if (boundMaxParticles != spec.emission.maxParticles) return true
        if (boundSubEmission != spec.subEmission) return true
        return boundShapeModel != spec.shape.model
    }

    override fun onParametersChanged() {
        // A key at time zero can override the burst before the first simulation step.
        if (age == 0f && born == 0) spawnDebt = spec.emission.burst.toFloat()
        rebuildSamplersAndModules()
    }

    private fun rebuildSamplersAndModules() {
        boundMaxParticles = spec.emission.maxParticles
        boundSubEmission = spec.subEmission
        boundShapeModel = spec.shape.model
        rate = scalar("emission.rate", spec.emission.rate, 0f)
        shape = VfxEmitterShape(spec.shape, this)
        lifetime = scalar("spawn.lifetime", spec.spawn.lifetime, 1f)
        speed = scalar("spawn.speed", spec.spawn.speed, 0f)
        offset = vector("spawn.offset", spec.spawn.offset, 0f)
        inheritVelocity = scalar("spawn.inheritVelocity", spec.spawn.inheritVelocity, 0f)
        gravity = scalar("motion.gravity", spec.motion.gravity, 0f, VfxRangeMode.PER_PARTICLE)
        drag = scalar("motion.drag", spec.motion.drag, 0f, VfxRangeMode.PER_PARTICLE)
        modules = spec.modules
            .filter { it.enabled }
            .mapNotNull { module ->
                VfxModuleRuntimes.create(module, VfxModuleContext(spec, expressions))
            }
        val sub = spec.subEmission
        val source = parentEmitter
        if (sub == null || source == null || subInput?.matches(sub, source, expressions) != true) {
            subInput?.close()
            subInput = if (sub != null && source != null) VfxSubEmitterInput(sub, source, this) else null
        }
        val flipbook = spec.modules.filterIsInstance<VfxUvAnimationSpec>().firstOrNull { it.enabled }
        uvColumns = flipbook?.columns?.coerceAtLeast(1) ?: 1
        uvRows = flipbook?.rows?.coerceAtLeast(1) ?: 1
    }

    override fun stop(immediate: Boolean) {
        if (immediate) particles.clear()
        stopping = true
        children.stopAll(immediate)
    }

    fun hold() {
        held = true
        children.holdAll()
    }

    fun release() {
        if (!held) return
        held = false
        children.releaseAll()
        if (subInput == null && !spec.emission.loop && isExpired()) startLoop()
    }

    override fun pause() {
        children.pauseAll()
    }

    override fun restart() {
        particles.clear()
        subInput?.events?.clear()
        random = Random(seed)
        context.rng = random
        context.variables.clear()
        age = 0f
        sleepLeft = 0f
        born = 0
        stopping = false
        held = false
        spawnDebt = spec.emission.burst.toFloat()
        rollEmitterRandoms()
        children.restartAll()
    }

    private fun rollEmitterRandoms() {
        repeat(4) { context.variables["emitter_random_${it + 1}"] = random.nextFloat() }
    }

    override val placementAxes: Mat4f
        get() = when (spec.space) {
            VfxSimulationSpace.WORLD -> runtime?.sceneAxes ?: Mat4f.IDENTITY
            VfxSimulationSpace.LOCAL -> Mat4f.IDENTITY
        }

    override fun onPlaced() {
        when (spec.space) {
            VfxSimulationSpace.LOCAL -> {
                VfxSpace.toFollowedMatrix(position, rotation, scale, simToRender, spec.inheritRotation, spec.inheritScale)
                spawnOrigin.set(Vec3f.ZERO)
                spawnRotation = if (spec.inheritRotation) QuatF.IDENTITY else rotation
                spawnScale.set(if (spec.inheritScale) Vec3f.ONES else scale)
            }

            VfxSimulationSpace.WORLD -> {
                val offset = runtime?.originMinusAnchor ?: Vec3f.ZERO
                simToRender.set(runtime?.inverseSceneAxes ?: Mat4f.IDENTITY).translate(-offset.x, -offset.y, -offset.z)
                spawnOrigin.set(position).add(offset)
                spawnRotation = rotation
                spawnScale.set(scale)
            }
        }
        subInput?.place(simToRender)
        syncChildren()
        runtime?.let(children::placeAll)
    }

    override fun update(dt: Float) {
        if (dt <= 0f || !isNodeActive) return
        syncChildren()
        sampleLight = children.needsParticleLight

        val maxStep = spec.maxStep.coerceAtLeast(MIN_STEP)
        val steps = ceil(dt / maxStep).toInt().coerceIn(1, MAX_SUBSTEPS)
        val step = dt / steps
        repeat(steps) { advance(step) }
        children.updateAll(dt)
    }

    override fun frame() {
        if (!isNodeActive) return
        children.frameAll()
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!isNodeActive) return
        ensureBound()
        syncChildren()
        submitBlueprintDraws(frame, sceneToView)
    }

    internal fun submitBlueprintDraws(frame: RenderFrame, sceneToView: Matrix4fc) {
        if (!isNodeActive) return
        syncChildren()
        children.submitToBucket(frame, sceneToView)
    }

    override fun collect(into: VfxDrawList, placement: Matrix4f) {
        if (!isNodeActive) return
        syncChildren()
        val host = runtime ?: return
        children.collectDraws(into, placement, host)
    }

    private fun advance(dt: Float) {
        val input = subInput
        if (input != null) {
            age += dt
            if (enabled && !stopping) spawnEvents(input)
            input.events.clear()
        } else if (spec.subEmission == null && !held) {
            age += dt
            advanceEmission(dt)
        }

        fillEmitterContext()
        modules.forEach { it.beginStep(this, dt) }
        simulate(dt)
    }

    private fun advanceEmission(dt: Float) {
        if (sleepLeft > 0f) {
            sleepLeft -= dt
            if (sleepLeft <= 0f) startLoop()
        } else if (isExpired()) {
            val emission = spec.emission
            if (emission.loop && !stopping) {
                sleepLeft = emission.loopDelay
                if (sleepLeft <= 0f) startLoop()
            }
        }

        if (enabled && !stopping && !isExpired() && sleepLeft <= 0f) emit(dt)
    }

    private fun spawnEvents(input: VfxSubEmitterInput) {
        val events = input.events
        for (event in 0 until events.size) {
            repeat(events.count(event)) {
                if (!spawn(input, event)) return
            }
        }
    }

    private fun startLoop() {
        age = 0f
        born = 0
        spawnDebt += spec.emission.burst.toFloat()
        rollEmitterRandoms()
    }

    private fun isExpired(): Boolean {
        val duration = spec.emission.duration
        return duration > 0f && age >= duration
    }

    private fun emit(dt: Float) {
        fillEmitterContext()
        val perSecond = rate.eval(context)
        if (perSecond > 0f) spawnDebt += perSecond * dt

        while (spawnDebt >= 1f) {
            spawnDebt -= 1f
            if (!spawn()) {
                spawnDebt = 0f
                return
            }
        }
    }

    private fun spawn(input: VfxSubEmitterInput? = null, event: Int = -1): Boolean {
        val host = runtime ?: return false
        if (!host.requestParticle()) return false

        val slot = particles.allocate()
        if (slot < 0) return false

        fillEmitterContext()
        val events = input?.events
        context.particleRandom = random.nextFloat()
        context.parentRandom = events?.random(event) ?: 0f
        context.particleIndex = born.toFloat()
        context.age = 0f
        context.progress = 0f
        context.speed = 0f

        val life = lifetime.eval(context).coerceAtLeast(MIN_LIFETIME)
        context.lifetime = life

        shape.pick(scratchPosition, scratchDirection, context, random)
        offset.eval(context, scratchVector)
        scratchPosition.add(scratchVector)

        val launch = speed.eval(context)
        scratchDirection.set(
            scratchDirection.x * launch,
            scratchDirection.y * launch,
            scratchDirection.z * launch,
        )

        applySpawnSpace(scratchPosition, point = events == null)
        applySpawnSpace(scratchDirection, point = false)
        if (events != null) {
            scratchPosition.set(
                scratchPosition.x + events.x(event),
                scratchPosition.y + events.y(event),
                scratchPosition.z + events.z(event),
            )
            scratchDirection.set(
                scratchDirection.x + events.velocityX(event),
                scratchDirection.y + events.velocityY(event),
                scratchDirection.z + events.velocityZ(event),
            )
        }

        particles.positionX[slot] = scratchPosition.x
        particles.positionY[slot] = scratchPosition.y
        particles.positionZ[slot] = scratchPosition.z

        val inherit = if (events == null) inheritVelocity.eval(context) else 0f
        particles.velocityX[slot] = scratchDirection.x + host.velocityX * inherit
        particles.velocityY[slot] = scratchDirection.y + host.velocityY * inherit
        particles.velocityZ[slot] = scratchDirection.z + host.velocityZ * inherit

        particles.age[slot] = 0f
        particles.lifetime[slot] = life
        particles.random[slot] = context.particleRandom
        particles.index[slot] = context.particleIndex
        particles.parentRandom[slot] = context.parentRandom
        particles.frame[slot] = 0f

        looks.forEach { it.spawn(slot, context) }

        particles.light[slot] = if (sampleLight && modules.isNotEmpty()) host.lightAt(this, slot) else LightTexture.FULL_BRIGHT

        born++
        modules.forEach { it.onSpawn(this, slot) }
        fire(VfxParticleEvent.SPAWN, slot, 0f)
        return true
    }

    private fun fire(event: VfxParticleEvent, slot: Int, dt: Float) {
        for (child in children.emitters) {
            if (!child.isNodeActive) continue
            val childInput = child.subInput ?: continue
            if (childInput.source === this) childInput.take(event, slot, dt)
        }
    }

    fun particleCollided(slot: Int, dt: Float) {
        if (hasSubEmitters()) fire(VfxParticleEvent.COLLISION, slot, dt)
    }

    private fun hasSubEmitters(): Boolean = children.emitters.any {
        it.isNodeActive && it.subInput?.source === this
    }

    private fun die(slot: Int, dt: Float) {
        if (hasSubEmitters()) {
            fillParticleContext(slot)
            fire(VfxParticleEvent.DEATH, slot, dt)
        }
        particles.kill(slot)
    }

    private fun simulate(dt: Float) {
        val host = runtime ?: return
        val hasSubs = hasSubEmitters()
        var slot = 0
        while (slot < particles.count) {
            particles.age[slot] += dt
            if (particles.age[slot] >= particles.lifetime[slot]) {
                die(slot, dt)
                continue
            }

            fillParticleContext(slot)

            stepVelocityX = 0f
            stepVelocityY = 0f
            stepVelocityZ = 0f
            modules.forEach { it.onStep(this, slot, dt) }

            val fall = gravity.eval(context)
            if (fall != 0f) particles.velocityY[slot] -= fall * dt

            val friction = drag.eval(context)
            if (friction > 0f) {
                val keep = (1f - friction * dt).coerceIn(0f, 1f)
                particles.velocityX[slot] *= keep
                particles.velocityY[slot] *= keep
                particles.velocityZ[slot] *= keep
            }

            previousX = particles.positionX[slot]
            previousY = particles.positionY[slot]
            previousZ = particles.positionZ[slot]

            particles.positionX[slot] += (particles.velocityX[slot] + stepVelocityX) * dt
            particles.positionY[slot] += (particles.velocityY[slot] + stepVelocityY) * dt
            particles.positionZ[slot] += (particles.velocityZ[slot] + stepVelocityZ) * dt

            modules.forEach { it.onMoved(this, slot, dt) }

            if (slot < particles.count && particles.age[slot] >= particles.lifetime[slot]) {
                die(slot, dt)
                continue
            }

            looks.forEach { it.step(slot, context) }
            if (hasSubs) fire(VfxParticleEvent.ALIVE, slot, dt)

            if (sampleLight) particles.light[slot] = host.lightAt(this, slot)
            slot++
        }
    }

    fun fillEmitterContext() {
        val host = runtime ?: return
        context.emitterAge = age
        context.emitterCount = particles.count.toFloat()
        context.effectTime = host.time
        context.partialTick = host.partialTick
        context.gameTime = host.gameTime
        context.data = host.data
    }

    fun fillParticleContext(slot: Int) {
        fillEmitterContext()
        val life = particles.lifetime[slot]
        context.age = particles.age[slot]
        context.lifetime = life
        context.progress = if (life > 0f) (particles.age[slot] / life).coerceIn(0f, 1f) else 1f
        context.positionX = particles.positionX[slot]
        context.positionY = particles.positionY[slot]
        context.positionZ = particles.positionZ[slot]
        val vx = particles.velocityX[slot]
        val vy = particles.velocityY[slot]
        val vz = particles.velocityZ[slot]
        context.velocityX = vx
        context.velocityY = vy
        context.velocityZ = vz
        context.speed = sqrt(vx * vx + vy * vy + vz * vz)
        context.particleRandom = particles.random[slot]
        context.particleIndex = particles.index[slot]
        context.parentRandom = particles.parentRandom[slot]
    }

    fun toEffectSpace(slot: Int, into: MutableVec3f): MutableVec3f {
        into.set(particles.positionX[slot], particles.positionY[slot], particles.positionZ[slot])
        return simToRender.transform(into, 1f)
    }

    /** Convert a simulated point to world axes relative to the current host origin. */
    internal fun toWorldOffset(x: Float, y: Float, z: Float, into: MutableVec3f): MutableVec3f {
        into.set(x, y, z)
        val host = runtime ?: return simToRender.transform(into, 1f)
        if (spec.space == VfxSimulationSpace.WORLD) return into.subtract(host.originMinusAnchor)
        simToRender.transform(into, 1f)
        return host.sceneAxes.transform(into, 0f)
    }

    fun nodeToSimPoint(point: Vec3f, into: MutableVec3f): MutableVec3f {
        into.set(point)
        applySpawnSpace(into, point = true)
        return into
    }

    fun nodeToSimDirection(direction: Vec3f, into: MutableVec3f): MutableVec3f {
        into.set(direction)
        applySpawnSpace(into, point = false)
        return into
    }

    private fun applySpawnSpace(vector: MutableVec3f, point: Boolean) {
        vector.set(vector.x * spawnScale.x, vector.y * spawnScale.y, vector.z * spawnScale.z)
        if (spawnRotation !== QuatF.IDENTITY) {
            val rotated = (vector as Vec3f).rotateBy(spawnRotation)
            vector.set(rotated.x, rotated.y, rotated.z)
        }
        if (point) vector.add(spawnOrigin)
    }

    fun noiseSeed(axis: Int): Int = seed + axis * 6151

    private fun scalar(
        saltKey: String,
        value: VfxValue,
        default: Float,
        range: VfxRangeMode = VfxRangeMode.FRESH,
    ): VfxFloatSampler = VfxSamplers.scalar(value, expressions, default, range, saltKey.hashCode())

    private fun vector(
        saltKey: String,
        value: VfxVec3Value,
        default: Float,
        range: VfxRangeMode = VfxRangeMode.FRESH,
    ): VfxVec3Sampler = VfxSamplers.vec3(value, expressions, default, range, saltKey.hashCode())

    companion object {
        private const val MIN_STEP = 1f / 240f
        private const val MAX_SUBSTEPS = 8
        private const val MIN_LIFETIME = 0.01f
        const val MAX_PARTICLES_PER_EMITTER = 20_000
    }
}
