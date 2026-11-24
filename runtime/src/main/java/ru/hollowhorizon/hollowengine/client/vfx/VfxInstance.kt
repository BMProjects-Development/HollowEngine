package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.scene.migration.LegacyVfxInstanceMigration
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.data.NbtDataStore
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSection
import ru.hollowhorizon.hollowengine.common.playback.PlaybackSections
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.applyTo
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.*
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.random.Random

/**
 * One playing effect.
 *
 * Time comes from the caller rather than from a clock of its own, because the same instance plays in
 * the world off the game clock and in the editor off a scrubbing timeline.
 */
class VfxInstance private constructor(
    inputs: SceneInputs,
    val asset: String,
    val environment: VfxEnvironment,
    seed: Int,
) : AutoCloseable {
    private class SceneInputs(
        val root: SceneObject,
        val timeline: VfxTimelineSpec,
        val specs: Map<SceneObject, VfxNodeSpec>,
        val curves: Map<SceneObject, List<VfxNodeCurve>>,
        val ownsScene: Boolean,
    )

    constructor(
        effect: VfxEffect,
        asset: String,
        environment: VfxEnvironment = VfxEnvironment.EMPTY,
        seed: Int = Random.nextInt(),
    ) : this(buildLegacy(effect), asset, environment, seed)

    internal constructor(
        source: SceneObject,
        asset: String,
        environment: VfxEnvironment,
        seed: Int = Random.nextInt(),
    ) : this(fromScene(source, ownsScene = false), asset, environment, seed)

    /** Effect-local space root. Owned standalone instances isolate their scene; mounted effects borrow the host node. */
    internal val sceneRoot: SceneObject = inputs.root
    private val ownsScene: Boolean = inputs.ownsScene
    internal val timelineSpec: VfxTimelineSpec = inputs.timeline
    private val expressions: VfxExpressions = VfxExpressions.compile(
        inputs.specs.values.flatMap { it.expressions() } + timelineSpec.sections.flatMap(PlaybackSection::conditions),
        asset,
    )

    internal val rootActive: Boolean
        get() = !sceneRoot.isRemoved && !sceneRoot.scene.isClosed && sceneRoot.enabledInHierarchy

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

    private val bindings = LinkedHashMap<SceneObject, VfxNodeRuntime>()
    private val byLegacyId = HashMap<String, VfxNodeRuntime>()
    private val bySourceAddress = HashMap<SceneAddress, VfxNodeRuntime>()

    /** Every node, parents before children, which is also the order they update and draw in. */
    val allNodes: List<VfxNodeRuntime> = buildList {
        val fallbackTracks = timelineSpec.tracks.groupBy(VfxTrack::node)

        fun collect(parent: SceneObject, baseSeed: Int, step: Int) {
            var order = 0
            for (owner in parent.children) {
                val spec = inputs.specs[owner] ?: continue
                val nodeSeed = baseSeed + order++ * step
                val settingsBinding = VfxBranch.settingsBinding(owner)
                val meshBinding = VfxBranch.meshBinding(owner)
                val nodeCurves = inputs.curves[owner].orEmpty()
                val alias = spec.id.ifBlank { VfxBranch.alias(owner) }
                val driven = drivenProperties(spec, nodeCurves, fallbackTracks[alias].orEmpty())
                val enabledBehavior =
                    if (ownsScene && settingsBinding == null) true else behaviorEnabled(owner, spec, meshBinding)
                val runtime = VfxNodeRuntime(
                    spec = spec,
                    sceneObject = owner,
                    instance = this@VfxInstance,
                    expressions = expressions,
                    seed = nodeSeed,
                    driven = driven,
                    behaviorEnabled = enabledBehavior,
                    settingsBinding = settingsBinding,
                    meshBinding = meshBinding,
                    authoredCurves = nodeCurves,
                )
                bindings[owner] = runtime
                bySourceAddress[runtime.address] = runtime
                byLegacyId.putIfAbsent(runtime.alias, runtime)
                add(runtime)
                collect(owner, nodeSeed, 977)
            }
        }

        collect(sceneRoot, seed, 7919)
    }

    val nodes: List<VfxNodeRuntime> get() = sceneRoot.children.mapNotNull(::runtimeFor)

    internal fun runtimeFor(node: SceneObject): VfxNodeRuntime? = bindings[node]

    private val behaviors: List<VfxNodeBehavior> = allNodes.mapNotNull { it.behavior }

    val emitters: List<VfxEmitter> = behaviors.filterIsInstance<VfxEmitter>()

    private val timeline = VfxTimelinePlayer(timelineSpec, allNodes)

    /** Seconds since the effect started playing. */
    var time: Float = 0f
        private set

    /**
     * Where the timeline is: it runs with the clock, starts over when it loops, and goes where the rules of its
     * sections send it.
     */
    var timelineTime: Float = 0f
        private set

    /** Whether the timeline has just arrived where it is, so a section starting there checks its rules. */
    private var entering = true

    /** Whether a rule or a jump moved the timeline since the start, so it no longer runs with the clock. */
    private var detoured = false

    private val conditionContext = VfxEvalContext()
    private val compiledConditions = HashMap<String, (VfxEvalContext) -> Float>()

    /** How fast the origin is moving, for particles that inherit it. */
    var velocityX: Float = 0f
        private set
    var velocityY: Float = 0f
        private set
    var velocityZ: Float = 0f
        private set

    var partialTick: Float = 0f
    var gameTime: Float = 0f

    /** The data store of the handle, flattened to the numbers expressions read as `d.`. */
    var data: Map<String, Float> = emptyMap()
        private set

    /** Whether anything here is lit by the world, so light is only looked up when it is used. */
    val readsLight: Boolean = allNodes.any { node ->
        when (val spec = node.spec) {
            is VfxSurfaceSpec -> spec.material.lighting == VfxLighting.WORLD
            is VfxModelSpec -> !spec.emissive
            else -> false
        }
    }

    var isStopping: Boolean = false
        private set
    internal var isClosed: Boolean = false
        private set

    /**
     * Whether everything has stopped and nothing is left on screen. Without emitters, an effect
     * ends with a timeline that does not loop.
     */
    val isFinished: Boolean
        get() = when {
            isStopping -> behaviors.all { it.isIdle }
            emitters.isNotEmpty() -> emitters.all { it.isFinished }
            else -> !timelineSpec.loop && timelineTime >= timelineSpec.duration
        }

    /** How many particles this effect may still create this frame; the scene refills it. */
    var budget: Int = Int.MAX_VALUE

    val particleCount: Int get() = emitters.sumOf { it.particles.count }

    init {
        moveTo(Vec3.ZERO, resetAnchor = true)
    }

    fun readData(store: NbtDataStore) {
        data = store.numericPaths()
    }

    /** Takes [values] as the data expressions read as `d.`, by path, as a preview does that has no handle. */
    fun useData(values: Map<String, Float>) {
        data = values
    }

    /** Puts effect space somewhere in the world. The anchor only moves when asked. */
    fun moveTo(position: Vec3, resetAnchor: Boolean = false) {
        if (resetAnchor) anchor = position
        origin = position
        originMinusAnchor.set(
            (origin.x - anchor.x).toFloat(),
            (origin.y - anchor.y).toFloat(),
            (origin.z - anchor.z).toFloat(),
        )
    }

    /** Remembers where the camera is in the world, for distances and camera-facing ribbons. */
    fun setCamera(world: Vec3) {
        camera.set((world.x - origin.x).toFloat(), (world.y - origin.y).toFloat(), (world.z - origin.z).toFloat())
    }

    /** Remembers how fast the origin is moving, for inherited velocity. */
    fun setVelocity(x: Float, y: Float, z: Float) {
        velocityX = x
        velocityY = y
        velocityZ = z
    }

    fun stop(immediate: Boolean) {
        isStopping = true
        behaviors.forEach { it.stop(immediate) }
    }

    /**
     * Whether the effect is held: its clock stands and its emitters make nothing new, while what they made lives
     * out its lifetime, and what the effect draws once rather than on particles is gone until it goes on.
     */
    var isPaused: Boolean = false
        private set

    fun pause() {
        if (isPaused) return
        isPaused = true
        emitters.forEach(VfxEmitter::hold)
        behaviors.forEach(VfxNodeBehavior::pause)
    }

    override fun close() {
        if (isClosed) return
        isClosed = true
        stop(immediate = true)
        behaviors.forEach(VfxNodeBehavior::close)
        if (ownsScene) sceneRoot.scene.close()
    }

    /** Goes on from where it was held: the emitters make particles again. */
    fun resume() {
        if (!isPaused) return
        isPaused = false
        emitters.forEach(VfxEmitter::release)
    }

    /** Lets the effect go on when [emitting], holds it otherwise. */
    fun emit(emitting: Boolean) = if (emitting) resume() else pause()

    /** Advances everything by [dt] seconds and leaves the nodes ready to draw. */
    fun update(dt: Float) {
        if (dt > 0f && !isPaused) {
            time += dt
            advanceTimeline(dt)
        }
        pose()
        behaviors.forEach { it.update(dt) }
    }

    /** Whether [seek] is playing the effect through, which takes the timeline straight along with the clock. */
    private var seeking = false

    /** Moves the timeline on by [dt] seconds, through its sections unless [seeking], starting over when it loops. */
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

    /** Whether the condition [source] of a section holds now. */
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

    /** Moves the timeline to the event [name] and plays on from there; false when the effect has no such event. */
    fun jumpTo(name: String): Boolean {
        val target = timelineSpec.events.firstOrNull { it.name == name }?.time ?: return false
        timelineTime = target
        entering = true
        detoured = true
        pose()
        return true
    }

    /**
     * What an editor holds over the tracks, by node address and property: an edit shown until the playhead moves,
     * written over what the timeline says. Null where nothing is held.
     */
    var held: (address: SceneAddress, property: VfxProperty) -> FloatArray? = { _, _ -> null }

    /** Places the nodes again where they are now, for an editor that changed what it holds. */
    fun repose() = pose()

    /** Places every node for the current time: the authored transform, then the timeline over it. */
    private fun pose() {
        allNodes.forEach { it.reset() }
        if (!timeline.isEmpty) timeline.apply(timelineTime, held)
        allNodes.forEach {
            it.place()
            it.fillContext()
        }
    }

    /** Updates frame-driven behavior once the simulation or a seek has reached its target time. */
    fun updateFrame() {
        behaviors.forEach { it.frame() }
    }

    /** Adds what every active node draws; [placement] maps effect space to the space of the view. */
    fun collect(into: VfxDrawList, placement: Matrix4f) {
        allNodes.forEach { node ->
            if (isPaused && node.parent?.behavior !is VfxEmitter) return@forEach
            node.behavior?.collect(into, placement)
        }
    }

    /** Evaluates render expressions for this view without moving the simulation origin or clock. */
    internal fun collectInWorld(into: VfxDrawList, placement: Matrix4f, viewCamera: Vec3) {
        val x = camera.x
        val y = camera.y
        val z = camera.z
        setCamera(viewCamera)
        allNodes.forEach { it.fillContext() }
        try {
            collect(into, placement)
        } finally {
            camera.set(x, y, z)
            allNodes.forEach { it.fillContext() }
        }
    }

    fun node(id: String): VfxNodeRuntime? = byLegacyId[id]

    internal fun node(address: SceneAddress): VfxNodeRuntime? =
        bySourceAddress[address] ?: sceneRoot.scene.resolve(address)?.let(::runtimeFor)

    /**
     * Takes the placement of [next] - where nodes are, whether they are on, what they are called -
     * without building the effect again. Returns false when [next] differs in anything else.
     */
    fun adoptPlacement(next: VfxEffect): Boolean {
        if (!ownsScene || next.timeline != timelineSpec) return false
        val nextNodes = ArrayList<VfxNodeSpec>(allNodes.size)
        fun matches(spec: VfxNodeSpec, parent: VfxNodeRuntime?): Boolean {
            val runtime = allNodes.getOrNull(nextNodes.size) ?: return false
            if (runtime.parent !== parent || spec.withoutLocalPlacement() != runtime.spec.withoutLocalPlacement()) {
                return false
            }
            nextNodes.add(spec)
            return spec.children.all { matches(it, runtime) }
        }
        if (!next.nodes.all { matches(it, null) } || nextNodes.size != allNodes.size) return false
        allNodes.forEachIndexed { index, node ->
            val spec = nextNodes[index]
            val owner = node.sceneObject
            owner.localTransform.setCompositionOf(
                spec.transform.position,
                VfxFrame.eulerOf(spec.transform.rotation),
                spec.transform.scale
            )
            owner.setEnabled(spec.enabled)
            val name = owner.parent?.availableName(spec.name.ifBlank { owner.name }, owner) ?: owner.name
            owner.rename(name)
            node.authoredTransform = spec.transform
            node.authoredEnabled = spec.enabled
            node.refreshAuthoredPlacement()
        }
        pose()
        return true
    }

    internal fun adoptScenePlacement(source: SceneObject): Boolean {
        if (source !== sceneRoot) return false
        val nextTimeline = VfxBranch.clock(source)?.timeline ?: VfxTimelineSpec()
        if (nextTimeline != timelineSpec) return false
        var index = 0
        fun matches(node: SceneObject): Boolean = VfxBranch.children(node).all { child ->
            val runtime = allNodes.getOrNull(index++) ?: return@all false
            if (runtime.sceneObject !== child) return@all false
            val settings = VfxBranch.settingsBinding(child)
            val mesh = VfxBranch.meshBinding(child)
            if (runtime.settingsBinding != settings || runtime.meshBinding != mesh) return@all false
            val nextSpec = VfxBranch.nodeSpec(child)
            if (runtime.behaviorEnabled != behaviorEnabled(child, nextSpec, mesh)) return@all false
            if (nextSpec.withoutLocalPlacement() != runtime.spec.withoutLocalPlacement()) return@all false
            if (VfxBranch.curves(child, settings) != runtime.authoredCurves) return@all false
            matches(child)
        }
        if (!matches(source) || index != allNodes.size) return false
        allNodes.forEach(VfxNodeRuntime::refreshAuthoredPlacement)
        pose()
        return true
    }

    private fun behaviorEnabled(node: SceneObject, spec: VfxNodeSpec, mesh: UUID?): Boolean =
        VfxBranch.settingsEnabled(node) && (mesh != null || spec !is VfxPlaneSpec && spec !is VfxMeshSpec)

    /**
     * Back to the first moment. No particles, every emitter about to start its first loop, and
     * nodes where timeline has them at zero.
     */
    fun restart() {
        time = 0f
        timelineTime = 0f
        entering = true
        detoured = false
        isStopping = false
        isPaused = false
        behaviors.forEach { it.restart() }
        pose()
    }

    /**
     * Takes the effect from [from] to [to] seconds of a clock it does not keep, such as a timeline's playhead. Going
     * on, it plays the way there in steps short enough for particles to move as they do frame by frame, at most
     * [maxSteps] of them; going back, it starts over and plays up to [to], as a simulation does not run backwards.
     */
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

    /** Whether one more particle fits in the global budget. */
    fun requestParticle(): Boolean {
        if (budget <= 0) return false
        budget--
        return true
    }

    /** The packed light at a particle, or full bright when nothing here is lit by the world. */
    fun lightAt(emitter: VfxEmitter, slot: Int): Int {
        if (!readsLight) return FULL_BRIGHT
        val point = emitter.toEffectSpace(slot, lightCursor)
        return environment.lightAt(origin.x + point.x, origin.y + point.y, origin.z + point.z)
    }

    /** The packed light at a point of effect space. */
    fun lightAt(point: Vec3f): Int {
        if (!readsLight) return FULL_BRIGHT
        return environment.lightAt(origin.x + point.x, origin.y + point.y, origin.z + point.z)
    }

    private val lightCursor = MutableVec3f()

    companion object {
        const val FULL_BRIGHT = 0xF000F0

        /** How finely [seek] plays an effect through, and how many steps it takes at most unless told otherwise. */
        const val SEEK_STEP = 1f / 30f
        const val MAX_SEEK_STEPS = 600
        private const val SEEK_EPSILON = 1.0e-4f
        private val LEGACY_MESH_ID: UUID = UUID.nameUUIDFromBytes("hollowengine:mesh".encodeToByteArray())

        internal fun fromPrefab(
            prefab: ScenePrefab,
            asset: String,
            environment: VfxEnvironment = VfxEnvironment.EMPTY,
            seed: Int = Random.nextInt(),
        ): VfxInstance {
            val scene = Scene(SceneContext.CLIENT_DATA)
            return try {
                val root = scene.create("effect")
                prefab.applyTo(root, syncOnly = false, preserveIds = true)
                VfxInstance(fromScene(root, ownsScene = true), asset, environment, seed)
            } catch (failure: Throwable) {
                scene.close()
                throw failure
            }
        }

        private fun fromScene(root: SceneObject, ownsScene: Boolean): SceneInputs {
            val timeline = VfxBranch.clock(root)?.timeline ?: VfxTimelineSpec()
            val specs = LinkedHashMap<SceneObject, VfxNodeSpec>()
            val curves = HashMap<SceneObject, List<VfxNodeCurve>>()
            fun visit(node: SceneObject) {
                val settingsBinding = VfxBranch.settingsBinding(node)
                specs[node] = VfxBranch.nodeSpec(node)
                val nodeCurves = VfxBranch.curves(node, settingsBinding)
                if (nodeCurves.isNotEmpty()) curves[node] = nodeCurves
                VfxBranch.children(node).forEach(::visit)
            }
            VfxBranch.children(root).forEach(::visit)
            return SceneInputs(root, timeline, specs, curves, ownsScene)
        }

        private fun buildLegacy(effect: VfxEffect): SceneInputs {
            val scene = Scene(SceneContext.CLIENT_DATA)
            return try {
                val root = scene.create("effect")
                val occurrences = HashMap<String, Int>()
                val tracksByNode = effect.timeline.tracks.groupBy(VfxTrack::node)
                val meshAvailable = ComponentDescriptorRegistry.descriptorOrNull(Mesh::class) != null
                val specs = LinkedHashMap<SceneObject, VfxNodeSpec>()
                val curves = HashMap<SceneObject, List<VfxNodeCurve>>()
                fun import(parent: SceneObject, spec: VfxNodeSpec) {
                    val preferred = spec.name.ifBlank { spec.id.ifBlank { "node" } }
                    val name = parent.availableName(preferred)
                    val id = LegacyVfxInstanceMigration.legacyNodeId(occurrences, spec.id)
                    val owner = parent.create(name, id)
                    owner.setEnabled(spec.enabled)
                    owner.localTransform.setCompositionOf(
                        spec.transform.position,
                        VfxFrame.eulerOf(spec.transform.rotation),
                        spec.transform.scale,
                    )
                    val leaf = if (spec.children.isEmpty()) spec else spec.withCommon(children = emptyList())
                    specs[owner] = leaf
                    if (meshAvailable) VfxBranch.mesh(leaf)?.let { owner.attach(it, id = LEGACY_MESH_ID) }
                    val nodeCurves = tracksByNode[spec.id].orEmpty().map { VfxNodeCurve(it.property, it.curves) }
                    if (nodeCurves.isNotEmpty()) curves[owner] = nodeCurves
                    spec.children.forEach { import(owner, it) }
                }
                effect.nodes.forEach { import(root, it) }
                SceneInputs(root, effect.timeline, specs, curves, ownsScene = true)
            } catch (failure: Throwable) {
                scene.close()
                throw failure
            }
        }

        private fun drivenProperties(
            spec: VfxNodeSpec,
            nodeCurves: List<VfxNodeCurve>,
            fallbackTracks: List<VfxTrack>,
        ): Map<VfxProperty, Int> {
            val map = LinkedHashMap<VfxProperty, Int>()
            for (curve in nodeCurves) {
                if (curve.curves.none { it.keys.isNotEmpty() }) continue
                val animatable = VfxAnimatables.of(spec, curve.property) ?: continue
                map.putIfAbsent(curve.property, animatable.kind.channels)
            }
            for (track in fallbackTracks) {
                if (track.curves.none { it.keys.isNotEmpty() }) continue
                val animatable = VfxAnimatables.of(spec, track.property) ?: continue
                map.putIfAbsent(track.property, animatable.kind.channels)
            }
            return map
        }
    }
}

private fun SceneObject.availableName(preferred: String, except: SceneObject? = null): String {
    var name = preferred
    var suffix = 2
    while (children.any { it !== except && it.name == name }) name = "$preferred (${suffix++})"
    return name
}

/**
 * Plays the timeline of an effect onto its live nodes.
 *
 * Curves are sampled the same way the curve editor draws them.
 */
class VfxTimelinePlayer(private val spec: VfxTimelineSpec, nodes: List<VfxNodeRuntime>) {
    /** Curves paired with the channel they drive, resolved once. */
    private class PreparedTrack(
        val node: VfxNodeRuntime,
        val property: VfxProperty,
        val channels: Int,
        val defaults: FloatArray,
        val curves: List<Pair<Int, VfxCurve>>,
        val drive: VfxDrive?,
    )

    private val tracks: List<PreparedTrack>
    private val values = FloatArray(4)

    val isEmpty: Boolean get() = tracks.isEmpty()

    init {
        val seen = HashSet<Pair<VfxNodeRuntime, VfxProperty>>()
        val prepared = ArrayList<PreparedTrack>()
        for (node in nodes) {
            for (curve in node.authoredCurves) {
                val track = prepare(node, curve.property, curve.curves) ?: continue
                if (seen.add(node to curve.property)) prepared += track
            }
        }
        val byAlias = nodes.associateBy { it.alias }
        for (track in spec.tracks) {
            val node = byAlias[track.node] ?: continue
            if ((node to track.property) in seen) continue
            val preparedTrack = prepare(node, track.property, track.curves) ?: continue
            seen += node to track.property
            prepared += preparedTrack
        }
        tracks = prepared
    }

    /** Writes the tracks at [time] of the timeline onto their nodes, with what [held] has over them. */
    fun apply(time: Float, held: (SceneAddress, VfxProperty) -> FloatArray? = { _, _ -> null }) {
        tracks.forEach { track -> apply(track, time, held(track.node.address, track.property)) }
    }

    private fun prepare(
        node: VfxNodeRuntime,
        propertyKind: VfxProperty,
        sourceCurves: List<VfxTrackCurve>,
    ): PreparedTrack? {
        val property = VfxAnimatables.of(node.spec, propertyKind) ?: return null
        val channels = property.kind.channels

        val curves = sourceCurves.filter { it.visible && it.channel in 0 until channels && it.keys.isNotEmpty() }
            .map { it.channel to VfxCurve(it.keys) }
        if (curves.isEmpty()) return null

        val drive = node.drive(propertyKind)
        drive?.let { target -> curves.forEach { (channel, _) -> target.active[channel] = true } }

        return PreparedTrack(node, propertyKind, channels, property.read(), curves, drive)
    }

    private fun apply(track: PreparedTrack, time: Float, held: FloatArray?) {
        for (channel in 0 until track.channels) {
            values[channel] = track.defaults.getOrElse(channel) { 0f }
        }

        val placement = when (track.property) {
            VfxProperty.POSITION -> track.node.transform.position
            VfxProperty.ROTATION -> track.node.transform.rotation
            VfxProperty.SCALE -> track.node.transform.scale
            else -> null
        }
        placement?.let {
            values[0] = it.x
            values[1] = it.y
            values[2] = it.z
        }
        track.curves.forEach { (channel, curve) ->
            values[channel] = curve.valueAt(time, values[channel])
        }
        held?.let {
            for (channel in 0 until track.channels) values[channel] = it.getOrElse(channel) { values[channel] }
        }

        when (track.property) {
            VfxProperty.ENABLED -> track.node.enabled = values[0] >= 0.5f
            VfxProperty.POSITION -> track.node.transform =
                track.node.transform.copy(position = Vec3f(values[0], values[1], values[2]))

            VfxProperty.ROTATION -> track.node.transform =
                track.node.transform.copy(rotation = Vec3f(values[0], values[1], values[2]))

            VfxProperty.SCALE -> track.node.transform =
                track.node.transform.copy(scale = Vec3f(values[0], values[1], values[2]))

            else -> track.drive?.let { drive ->
                for (channel in 0 until track.channels) drive.values[channel] = values[channel]
            }
        }
    }
}
