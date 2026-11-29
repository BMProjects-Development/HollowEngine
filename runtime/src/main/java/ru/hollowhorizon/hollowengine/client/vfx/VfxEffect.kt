package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.data.NbtDataStore
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSection
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSections
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.*
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.random.Random

/**
 * Runtime lifecycle for [VfxComponent] on a [SceneObject]: runs VFX playback, timeline curves,
 * and particle simulation directly over the existing scene tree without mirroring nodes.
 */
class VfxEffect(
    val owner: SceneObject,
    val id: UUID,
    internal var spec: VfxComponent,
) : ComponentLifecycle, Renderable, AutoCloseable {
    var asset: String = owner.sceneSource?.location ?: owner.address.toString()
    var environment: VfxEnvironment = VfxEnvironment.EMPTY
    var previewControlled: Boolean = false
        internal set
    var seed: Int = Random.nextInt()
        private set

    private var ownsScene: Boolean = false
    private var active: Boolean = false
    internal val timelineSpec: VfxTimelineSpec get() = spec.timeline

    private var expressions: VfxExpressions = VfxExpressions.EMPTY
    private var expressionSources: List<String> = emptyList()
    private var timeline: VfxTimelinePlayer? = null

    private var branchNodesList: List<SceneObject> = emptyList()
    private var behaviorsList: List<VfxBehaviorComponent<*>> = emptyList()
    private var emittersList: List<VfxEmitter> = emptyList()
    private var readsLightFlag: Boolean = false

    private var branchDirty: Boolean = true
    private var syncedBranchRevision: Int = -1
    private var branchSignature: BranchSignature? = null

    private data class BranchSignature(
        val asset: String,
        val nodes: List<SceneObject>,
        val specs: List<VfxNodeSpec?>,
        val settingsIds: List<UUID?>,
        val curves: List<List<VfxNodeCurve>>,
        val timeline: VfxTimelineSpec,
    )

    val branchNodes: List<SceneObject>
        get() {
            ensureSynced()
            return branchNodesList
        }

    val emitters: List<VfxEmitter>
        get() {
            ensureSynced()
            return emittersList
        }

    internal val rootActive: Boolean
        get() = !owner.isRemoved && !owner.scene.isClosed && owner.enabledInHierarchy && owner.componentEnabled(id)

    val needsAnimationVariables: Boolean
        get() = owner.visibleInHierarchy && spec.activeWhile.source.isNotBlank()

    override val hasDraws: Boolean
        get() = active && !isClosed && owner.visibleInHierarchy && (spec.autoPlay || previewControlled)

    /** Where effect space sits in the world. */
    var origin: Vec3 = Vec3.ZERO
        private set

    /** Where world-space particles are measured from; fixed, so they do not follow a moving origin. */
    var anchor: Vec3 = Vec3.ZERO
        private set

    /** [origin] minus [anchor], the only part of the two a float can safely hold. */
    val originMinusAnchor = MutableVec3f()

    /** Where the camera is, in effect space; whoever plays the effect keeps it current. */
    val camera = MutableVec3f()

    var time: Float = 0f
        private set
    var timelineTime: Float = 0f
        private set

    private var entering = true
    private var detoured = false
    private val conditionContext = VfxEvalContext()
    private val compiledConditions = HashMap<String, (VfxEvalContext) -> Float>()

    var velocityX: Float = 0f
        private set
    var velocityY: Float = 0f
        private set
    var velocityZ: Float = 0f
        private set

    var partialTick: Float = 0f
    var gameTime: Float = 0f

    var data: Map<String, Float> = emptyMap()
        private set

    val readsLight: Boolean
        get() {
            ensureSynced()
            return readsLightFlag
        }

    var isStopping: Boolean = false
        private set
    var isPaused: Boolean = false
        private set
    internal var isClosed: Boolean = false
        private set

    val isFinished: Boolean
        get() {
            ensureSynced()
            return when {
                isStopping -> behaviorsList.all { it.isIdle }
                emittersList.isNotEmpty() -> emittersList.all { it.isFinished }
                else -> !timelineSpec.loop && timelineTime >= timelineSpec.duration
            }
        }

    var budget: Int = Int.MAX_VALUE

    val particleCount: Int
        get() {
            ensureSynced()
            return emittersList.sumOf { it.particles.count }
        }

    private val framePlacement = Matrix4f()
    private val lightCursor = MutableVec3f()
    private var seeking = false

    var held: (address: SceneAddress, property: VfxProperty) -> FloatArray? = { _, _ -> null }

    init {
        moveTo(Vec3.ZERO, resetAnchor = true)
    }

    override fun attach(owner: ComponentOwner, id: UUID) {
        invalidateBranch()
    }

    override fun activate() {
        active = true
        SceneRenderables.register(owner, id, this)
        owner.scene.extension(::SceneVfxEffects).register(this)
        invalidateBranch()
    }

    override fun change(value: Any) {
        val next = value as? VfxComponent ?: return
        val timelineChanged = spec.timeline != next.timeline
        spec = next
        if (timelineChanged) compiledConditions.clear()
        invalidateBranch()
        owner.scene.extensionOrNull<SceneVfxEffects>()?.refreshRegistration()
    }

    override fun suspend() {
        active = false
        pause()
        SceneRenderables.unregister(owner, id)
        owner.scene.extensionOrNull<SceneVfxEffects>()?.unregister(this)
    }

    override fun remove() {
        SceneRenderables.unregister(owner, id)
        owner.scene.extensionOrNull<SceneVfxEffects>()?.unregister(this)
        close()
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!hasDraws) return
        ensureSynced()
        owner.worldTransform.copyTo(framePlacement).mulLocal(sceneToView)
        val bucketPlacement = frame.vfx().submit(frame, this, framePlacement)
        if (bucketPlacement !== framePlacement) bucketPlacement.set(framePlacement)
    }

    fun invalidateBranch() {
        branchDirty = true
    }

    fun useSeed(value: Int) {
        if (seed == value) return
        seed = value
        invalidateBranch()
    }

    fun usePreviewDefaults(assetName: String, env: VfxEnvironment, previewSeed: Int) {
        val assetChanged = asset != assetName
        asset = assetName
        environment = env
        previewControlled = true
        if (seed != previewSeed || assetChanged) {
            seed = previewSeed
            compiledConditions.clear()
            invalidateBranch()
        }
    }

    fun isBehaviorActive(behavior: VfxBehaviorComponent<*>): Boolean {
        if (!rootActive || !behavior.owner.componentEnabled(behavior.componentId)) return false
        var current: SceneObject? = behavior.owner
        while (current != null && current !== owner) {
            if (current.isRemoved || !current.enabled) return false
            if (current !== behavior.owner) {
                val settingsId = VfxBranch.settingsBinding(current)
                if (settingsId != null && !current.componentEnabled(settingsId)) return false
            }
            current = current.parent
        }
        return current === owner
    }

    fun readData(store: NbtDataStore) {
        data = store.numericPaths()
    }

    fun useData(values: Map<String, Float>) {
        data = values
    }

    fun moveTo(position: Vec3, resetAnchor: Boolean = false) {
        if (resetAnchor) anchor = position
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
        if (!immediate && !isClosed) ensureSynced()
        behaviorsList.forEach { it.stop(immediate) }
    }

    fun pause() {
        if (isPaused) return
        isPaused = true
        emittersList.forEach(VfxEmitter::hold)
        behaviorsList.forEach(VfxBehaviorComponent<*>::pause)
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        active = false
        stop(immediate = true)
        behaviorsList.forEach(VfxBehaviorComponent<*>::close)
        val nodesToRestore = branchNodesList.toList()
        if (!owner.isRemoved && !owner.scene.isClosed) {
            owner.scene.defer {
                if (!owner.scene.isClosed) restoreNodesOverrides(nodesToRestore)
            }
        }
        if (ownsScene && !owner.scene.isClosed) {
            owner.scene.close()
        }
    }

    fun resume() {
        if (!isPaused) return
        isPaused = false
        ensureSynced()
        emittersList.forEach(VfxEmitter::release)
    }

    fun emit(emitting: Boolean) = if (emitting) resume() else pause()

    fun update(dt: Float) {
        if (dt > 0f && !isPaused) {
            time += dt
            advanceTimeline(dt)
        }
        ensureSynced()
        pose()
        behaviorsList.forEach { it.update(dt) }
    }

    fun repose() {
        ensureSynced()
        pose()
    }

    fun updateFrame() {
        ensureSynced()
        behaviorsList.forEach { it.frame() }
    }

    fun collect(into: VfxDrawList, placement: Matrix4f) {
        ensureSynced()
        behaviorsList.forEach { behavior ->
            if (isPaused && behavior.owner.parent?.vfxEmitter() == null) return@forEach
            behavior.collect(into, placement)
        }
    }

    internal fun collectInWorld(into: VfxDrawList, placement: Matrix4f, viewCamera: Vec3) {
        val x = camera.x
        val y = camera.y
        val z = camera.z
        setCamera(viewCamera)
        ensureSynced()
        behaviorsList.forEach { it.fillContext(this) }
        try {
            collect(into, placement)
        } finally {
            camera.set(x, y, z)
            behaviorsList.forEach { it.fillContext(this) }
        }
    }

    fun jumpTo(name: String): Boolean {
        val target = timelineSpec.events.firstOrNull { it.name == name }?.time ?: return false
        timelineTime = target
        entering = true
        detoured = true
        ensureSynced()
        pose()
        return true
    }

    fun restart() {
        time = 0f
        timelineTime = 0f
        entering = true
        detoured = false
        isStopping = false
        isPaused = false
        ensureSynced()
        behaviorsList.forEach { it.restart() }
        pose()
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
        if (target < at || detoured) {
            restart()
            at = 0f
        }
        seeking = true
        try {
            playTo(at, target, maxSteps, emittingAt, advance)
        } finally {
            seeking = false
        }
    }

    fun requestParticle(): Boolean {
        if (budget <= 0) return false
        budget--
        return true
    }

    fun lightAt(emitter: VfxEmitter, slot: Int): Int {
        if (!readsLightFlag) return FULL_BRIGHT
        val point = emitter.toEffectSpace(slot, lightCursor)
        return environment.lightAt(origin.x + point.x, origin.y + point.y, origin.z + point.z)
    }

    fun lightAt(point: Vec3f): Int {
        if (!readsLightFlag) return FULL_BRIGHT
        return environment.lightAt(origin.x + point.x, origin.y + point.y, origin.z + point.z)
    }

    internal fun ensureSynced() {
        if (owner.isRemoved || owner.scene.isClosed) return
        if (!branchDirty && owner.branchRevision == syncedBranchRevision) return
        rebuildIfNeeded()
    }

    private fun rebuildIfNeeded() {
        val collectedNodes = ArrayList<SceneObject>()
        val collectedSpecs = ArrayList<VfxNodeSpec?>()
        val collectedSettingsIds = ArrayList<UUID?>()
        val collectedCurves = ArrayList<List<VfxNodeCurve>>()
        val collectedBehaviors = ArrayList<VfxBehaviorComponent<*>>()
        val collectedSeeds = ArrayList<Int>()

        fun collect(parent: SceneObject, baseSeed: Int, step: Int) {
            var order = 0
            for (child in VfxBranch.children(parent)) {
                val nodeSeed = baseSeed + order++ * step
                val settingsId = VfxBranch.settingsBinding(child)
                val nodeSpec = VfxBranch.surfaceSpec(child)
                val nodeCurves = VfxBranch.curves(child, settingsId)
                collectedNodes.add(child)
                collectedSpecs.add(nodeSpec)
                collectedSettingsIds.add(settingsId)
                collectedCurves.add(nodeCurves)
                child.vfxBehavior()?.let { behavior ->
                    collectedBehaviors.add(behavior)
                    collectedSeeds.add(nodeSeed)
                }
                collect(child, nodeSeed, 977)
            }
        }
        collect(owner, seed, 7919)

        val nextSignature = BranchSignature(
            asset = asset,
            nodes = collectedNodes,
            specs = collectedSpecs,
            settingsIds = collectedSettingsIds,
            curves = collectedCurves,
            timeline = timelineSpec,
        )

        if (nextSignature != branchSignature) {
            val previousNodes = branchNodesList
            if (previousNodes.isNotEmpty()) {
                val nextNodeSet = collectedNodes.toHashSet()
                for (node in previousNodes) {
                    if (node !in nextNodeSet && !node.isRemoved) {
                        savedNodePoses.remove(node)?.let(node::setRuntimeTransform)
                        node.setRuntimeEnabled(null)
                    }
                }
            }

            val sources = buildList {
                collectedSpecs.filterNotNull().forEach { addAll(it.expressions()) }
                timelineSpec.sections.forEach { addAll(it.conditions()) }
            }.filter { it.isNotBlank() }.distinct()
            if (sources != expressionSources || expressions === VfxExpressions.EMPTY && sources.isNotEmpty()) {
                expressions = VfxExpressions.compile(sources, asset)
                expressionSources = sources
            }

            branchNodesList = collectedNodes
            behaviorsList = collectedBehaviors
            emittersList = collectedBehaviors.filterIsInstance<VfxEmitter>()
            readsLightFlag = collectedBehaviors.any { it.readsLight }

            collectedBehaviors.forEach(VfxBehaviorComponent<*>::clearDriveFlags)
            timeline = if (collectedCurves.any { it.isNotEmpty() }) {
                VfxTimelinePlayer(collectedNodes, collectedSpecs, collectedCurves, savedNodePoses)
                    .takeUnless(VfxTimelinePlayer::isEmpty)
            } else null
            for (i in collectedBehaviors.indices) {
                collectedBehaviors[i].syncEffect(this, expressions, collectedSeeds[i])
            }
            if (isPaused) {
                emittersList.forEach(VfxEmitter::hold)
                behaviorsList.forEach(VfxBehaviorComponent<*>::pause)
            }
            branchSignature = nextSignature
            pose()
        } else {
            pose()
        }
        branchDirty = false
        syncedBranchRevision = owner.branchRevision
    }

    private fun pose() {
        if (owner.isRemoved || owner.scene.isClosed) return
        val player = timeline
        if (player == null) {
            restoreNodesOverrides(branchNodesList)
        } else {
            player.apply(branchNodesList, timelineTime, held)
        }
        syncedBranchRevision = owner.branchRevision
        behaviorsList.forEach {
            it.place()
            it.fillContext(this)
        }
    }

    private fun restoreNodesOverrides(nodes: List<SceneObject>) {
        for (node in nodes) {
            if (node.isRemoved) continue
            savedNodePoses.remove(node)?.let(node::setRuntimeTransform)
            node.setRuntimeEnabled(null)
        }
    }

    private val savedNodePoses = LinkedHashMap<SceneObject, TrsTransformF>()

    private fun advanceTimeline(dt: Float) {
        val spec = timelineSpec
        val duration = spec.duration
        val next = timelineTime + dt
        val straight = if (spec.loop && duration > 0f) next.mod(duration) else next
        if (seeking || !spec.hasRules) {
            timelineTime = straight
            entering = false
            return
        }
        var at = PlaybackSections.advance(spec.sections, spec.events, timelineTime, dt, entering, ::holds).time
        if (spec.loop && duration > 0f && at >= duration) {
            at = PlaybackSections.advance(
                spec.sections, spec.events, 0f, (at - duration).mod(duration), true, ::holds
            ).time
        }
        if (abs(at - straight) > PlaybackSections.EPSILON) detoured = true
        entering = false
        timelineTime = at
    }

    private fun holds(source: String): Boolean {
        val compiled = compiledConditions.getOrPut(source) { expressions.float(source) }
        conditionContext.age = timelineTime
        conditionContext.effectTime = time
        conditionContext.emitterAge = time
        conditionContext.gameTime = gameTime
        conditionContext.partialTick = partialTick
        conditionContext.data = data
        return compiled(conditionContext) != 0f
    }

    private fun playTo(
        at: Float,
        target: Float,
        maxSteps: Int,
        emittingAt: (Float) -> Boolean,
        advance: (Float) -> Unit,
    ) {
        val distance = target - at
        if (distance <= SEEK_EPSILON) {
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

    companion object {
        const val FULL_BRIGHT = 0xF000F0
        const val SEEK_STEP = 1f / 30f
        const val MAX_SEEK_STEPS = 600
        private const val SEEK_EPSILON = 1.0e-4f

        internal fun fromPrefab(
            prefab: ScenePrefab,
            asset: String,
            environment: VfxEnvironment = VfxEnvironment.EMPTY,
            seed: Int = Random.nextInt(),
        ): VfxEffect {
            val scene = Scene(ClientSceneContext())
            return try {
                val root = scene.create("effect")
                prefab.applyTo(root, syncOnly = false, preserveIds = true)
                if (VfxBranch.clockBinding(root) == null) {
                    root.attach(VfxComponent(), id = VfxBranch.clockId)
                }
                val effect = checkNotNull(root.vfxEffect())
                effect.asset = asset
                effect.environment = environment
                effect.ownsScene = true
                effect.useSeed(seed)
                effect.ensureSynced()
                effect
            } catch (failure: Throwable) {
                scene.close()
                throw failure
            }
        }
    }
}

/**
 * Plays the timeline of an effect directly onto its [SceneObject] hierarchy (`persist = false`) and
 * [VfxBehaviorComponent] property drives.
 */
private class VfxTimelinePlayer(
    nodes: List<SceneObject>,
    specs: List<VfxNodeSpec?>,
    nodeCurves: List<List<VfxNodeCurve>>,
    private val savedNodePoses: MutableMap<SceneObject, TrsTransformF>,
) {
    private class PreparedTrack(
        val node: SceneObject,
        val property: VfxProperty,
        val channels: Int,
        val defaults: FloatArray,
        val curves: List<Pair<Int, VfxCurve>>,
    )

    private val tracks: List<PreparedTrack>
    private val drivenPoseNodes: Set<SceneObject>
    private val drivenEnabledNodes: Set<SceneObject>
    private val tracksByNode: Map<SceneObject, List<PreparedTrack>>
    private val values = FloatArray(4)
    private val scratchTransform = TrsTransformF()

    val isEmpty: Boolean get() = tracks.isEmpty()

    init {
        val seen = HashSet<Pair<SceneObject, VfxProperty>>()
        val prepared = ArrayList<PreparedTrack>()
        val poseNodes = LinkedHashSet<SceneObject>()
        val enabledNodes = LinkedHashSet<SceneObject>()
        for (index in nodes.indices) {
            val node = nodes[index]
            for (curve in nodeCurves[index]) {
                val track = prepare(node, specs[index], curve.property, curve.curves) ?: continue
                if (seen.add(node to curve.property)) {
                    prepared += track
                    when (curve.property) {
                        VfxProperty.POSITION, VfxProperty.ROTATION, VfxProperty.SCALE -> poseNodes += node
                        VfxProperty.ENABLED -> enabledNodes += node
                        else -> node.vfxBehavior()?.ensureDrive(curve.property, track.channels)?.let { drive ->
                            track.curves.forEach { (channel, _) -> drive.active[channel] = true }
                        }
                    }
                }
            }
        }
        tracks = prepared
        drivenPoseNodes = poseNodes
        drivenEnabledNodes = enabledNodes
        tracksByNode = prepared.groupBy { it.node }
    }

    fun apply(
        branchNodes: List<SceneObject>,
        time: Float,
        held: (SceneAddress, VfxProperty) -> FloatArray? = { _, _ -> null },
    ) {
        for (node in branchNodes) {
            if (node.isRemoved) continue
            if (node !in drivenPoseNodes) savedNodePoses.remove(node)?.let(node::setRuntimeTransform)
            if (node !in drivenEnabledNodes) node.setRuntimeEnabled(null)
        }
        for ((node, nodeTracks) in tracksByNode) {
            if (node.isRemoved) continue
            var pos: Vec3f? = null
            var rot: Vec3f? = null
            var scale: Vec3f? = null
            for (track in nodeTracks) {
                evaluate(track, time, held(node.address, track.property))
                when (track.property) {
                    VfxProperty.ENABLED -> node.setRuntimeEnabled(values[0] >= 0.5f)
                    VfxProperty.POSITION -> pos = Vec3f(values[0], values[1], values[2])
                    VfxProperty.ROTATION -> rot = Vec3f(values[0], values[1], values[2])
                    VfxProperty.SCALE -> scale = Vec3f(values[0], values[1], values[2])
                    else -> {
                        val drive = node.vfxBehavior()?.ensureDrive(track.property, track.channels) ?: continue
                        for (channel in 0 until track.channels) drive.values[channel] = values[channel]
                    }
                }
            }
            if (pos != null || rot != null || scale != null) {
                val basePose = savedNodePoses.getOrPut(node) { TrsTransformF().set(node.localTransform) }
                scratchTransform.setCompositionOf(
                    pos ?: Vec3f(basePose.translation),
                    rot?.let(::eulerRotationXyz) ?: basePose.rotation,
                    scale ?: Vec3f(basePose.scale),
                )
                node.setRuntimeTransform(scratchTransform)
            }
        }
    }

    private fun prepare(
        node: SceneObject,
        spec: VfxNodeSpec?,
        propertyKind: VfxProperty,
        sourceCurves: List<VfxTrackCurve>,
    ): PreparedTrack? {
        val property = VfxAnimatables.of(node, propertyKind, spec) ?: return null
        val channels = property.kind.channels
        val curves = sourceCurves.filter { it.visible && it.channel in 0 until channels && it.keys.isNotEmpty() }
            .map { it.channel to VfxCurve(it.keys) }
        if (curves.isEmpty()) return null
        return PreparedTrack(node, propertyKind, channels, property.read(), curves)
    }

    private fun evaluate(track: PreparedTrack, time: Float, heldValues: FloatArray?) {
        val baseline = when (track.property) {
            VfxProperty.POSITION -> VfxBranch.nodeTransform(track.node).position
            VfxProperty.ROTATION -> VfxBranch.nodeTransform(track.node).rotation
            VfxProperty.SCALE -> VfxBranch.nodeTransform(track.node).scale
            else -> null
        }
        for (channel in 0 until track.channels) {
            values[channel] = track.defaults.getOrElse(channel) { 0f }
        }
        baseline?.let {
            values[0] = it.x
            values[1] = it.y
            values[2] = it.z
        }
        track.curves.forEach { (channel, curve) ->
            values[channel] = curve.valueAt(time, values[channel])
        }
        heldValues?.let {
            for (channel in 0 until track.channels) values[channel] = it.getOrElse(channel) { values[channel] }
        }
    }
}
