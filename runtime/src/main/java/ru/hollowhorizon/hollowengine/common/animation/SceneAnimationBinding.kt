package ru.hollowhorizon.hollowengine.common.animation

import net.minecraft.world.entity.Entity
import net.minecraft.world.level.Level
import java.util.UUID
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.common.attachments.api.sceneObjectOrNull
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.npcs.actions.NpcActionOwner
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.*

/**
 * A timeline routed to its own scene and borrowed subtrees. Use on the scene thread and close on cancellation.
 * The caller resolves the cast, advances playback and dispatches events. Times are in seconds.
 */
class SceneAnimationBinding private constructor(
    private val animation: AnimationAsset,
    private val preview: Boolean,
    private val roles: List<AnimationRole>,
    plan: Map<AnimationRole, AnimationAsset>,
) : AutoCloseable {
    private val ownership = AnimationOwnership()
    private class Layer(val asset: AnimationAsset, val transition: AnimationTransition = AnimationTransition())
    private val layers = plan.entries.groupBy({ it.key.root }, { Layer(it.value) })
    private val registrations = mutableListOf<AutoCloseable>()
    private val listeners = mutableListOf<AutoCloseable>()
    private val roots = layers.keys
    private val scenes = roots.map { it.scene }.distinct()
    private var time = Float.NaN
    private var basis: SceneMotionOrigin? = null
    private val staged = linkedMapOf<Scene, SceneCollision>()
    private class Route(val scene: Scene, val start: SceneWorldSpace, val asset: AnimationAsset, val rotates: Boolean, val transition: AnimationTransition)
    private val routes = mutableListOf<Route>()
    val stagedScenes: Set<Scene> get() = staged.keys

    /** A stage owns placement only for authored motion or a scene-level attachment. */
    fun beginStage(origin: SceneMotionOrigin, initial: Map<Scene, SceneWorldSpace> = emptyMap()) {
        stageAt(origin)
        check(!preview && staged.isEmpty())
        for (role in roles) {
            val channels = role.claims.filter { it.node is Scene && it.component == null }
            if (role.placementConstraints.isEmpty() && channels.isEmpty()) continue
            val scene = role.root.scene
            if (scene.context.side != LogicalSide.SERVER || scene in staged) continue
            val mover = scene.context.movement ?: continue
            if (mover is TickSceneMovement) registrations += mover.claimStage()
            staged[scene] = origin.collision
            if (channels.isNotEmpty()) {
                val start = origin.capture(initial[scene] ?: scene.context.worldSpace())
                val rotates = channels.any { it.property == NodeTrackProperty.ROTATION.name }
                for (layer in layers.getValue(role.root)) {
                    routes += Route(scene, start, layer.asset.withSceneDefaults(start, includePosition = false), rotates, layer.transition)
                }
            }
        }
    }

    fun beginTransition(blend: AnimationBlend?) {
        for (group in layers.values) for (layer in group) layer.transition.begin(blend)
    }

    /** Absolute timeline sampling makes seeks, loops and a skipped ending independent of tick history. */
    fun placeAt(seconds: Float, values: Map<String, Float> = emptyMap(), embodied: (Scene) -> Boolean = { true }) {
        val origin = checkNotNull(basis)
        require(seconds.isFinite())
        val step = SceneSimulationStep(staged = staged)
        for (route in routes) {
            val trajectory = trajectoryFor(route.scene, values)
            val motion = route.transition.motion(trajectory.sample(route.asset, seconds, route.start.position))
            val current = step.base(route.scene)
            val pose = origin.place(motion, current)
            step.propose(route.scene, if (route.rotates) pose else SceneWorldSpace(pose.position, current.rotation, current.scale),
                origin.collision, route.rotates)
        }
        val pose = roles.filter { it.suppliesPose || it.placementConstraints.isNotEmpty() || embodied(it.root.scene) }
            .mapTo(hashSetOf()) { it.root.scene }
        sample(seconds, values, step, pose)
    }

    private fun trajectoryFor(scene: Scene, values: Map<String, Float>): SceneTrajectory {
        val frame = scene.extensionOrNull<Entity>()?.let { AnimatorEvaluationContext(it) } ?: AnimatorEvaluationContext()
        frame.data = values
        return SceneTrajectory(client = scene.context.side == LogicalSide.CLIENT, evaluation = frame)
    }

    /** Select a fixed staging frame before playback. Ordinary clips start at the owner's current pose. */
    fun stageAt(origin: SceneMotionOrigin) {
        check(!closed && time.isNaN()) { "Capture the staging origin before playback" }
        basis = origin
    }

    /** Advance ordinary playback by played seconds, integrating displacement along the traversed intervals. */
    fun advance(
        seconds: Float, values: Map<String, Float> = emptyMap(),
    ): Float {
        require(seconds.isFinite() && seconds >= 0f)
        check(isActive) { "Animation binding has lost an owner" }
        val entering = time.isNaN()
        val from = if (entering) 0f else time
        val to = (from + seconds).coerceAtMost(animation.duration)
        val simulation = if (preview || to <= from) null else SceneSimulationStep(playback = true)
        if (simulation != null) {
            for ((root, assets) in layers) {
                val context = root.scene.context
                if (context.movement == null || !isActive) continue
                val trajectory = trajectoryFor(root.scene, values)
                val origin = basis
                for (layer in assets) {
                    val asset = layer.asset
                    val delta = trajectory.between(asset, from, to)
                    if (origin == null) simulation.advance(root.scene, delta)
                    else origin.advance(simulation, root.scene, trajectory.sample(asset, from), delta, entering)
                }
            }
        }
        sample(to, values, simulation)
        return time
    }
    private var data = emptyMap<String, Float>()
    private var closed = false

    val isActive: Boolean get() = !closed && ownership.active && roles.all { it.actor.isAvailable() }

    private fun install(npcOwner: NpcActionOwner?) {
        ownership.acquire(roles, npcOwner, ::close)
        check(!closed && ownership.active) { "A channel was lost during animation binding" }
        val nodes = roles.flatMap { role -> role.claims.map { it.node } + role.root }.distinct()
        for (node in nodes.filterIsInstance<SceneObject>()) listeners += node.onRemoval(::close)
        for ((root, assets) in layers) {
            val driver = root.poseDriver()
            registrations += root.scene.poseEngine.retainAnimationRoot(root)
            driver.pipeline.register(this, poseContributor(PosePriorities.BOUND_ANIMATION) { target, context ->
                if (!time.isFinite() || context.sceneSample != null || !isActive) return@poseContributor
                val sceneTarget = target.includingRoot()
                for (layer in assets) {
                    val asset = layer.asset
                    val frame = AnimatorEvaluationContext()
                    frame.sampleAt(time, root.scene.context.side, data)
                    frame.variableDefaults = target.molangDefaults
                    (root.scene.transformParent as? SceneMotionPreview)?.let { display ->
                        val motion = SceneTrajectory(sceneTarget, frame.isClientSide, frame).sample(asset, time)
                        if (!motion.empty) display.show(layer.transition.motion(motion))
                    }
                    val pose = asset.sampleAt(sceneTarget, frame, time, sceneTarget.poseNodesByIndex.keys, 1f)
                    sceneTarget.apply(layer.transition.sample(root, pose, frame.animations), LayerBlendMode.Override, 1f)
                    context.animations.addAll(frame.animations)
                }
            })
        }
    }

    /** Updates all owners before solving cross-scene constraints. Repeating a time never advances a layer. */
    fun evaluate(seconds: Float, values: Map<String, Float> = emptyMap()) = sample(seconds, values, null)

    private fun sample(seconds: Float, values: Map<String, Float>, simulation: SceneSimulationStep?, pose: Set<Scene>? = null) {
        require(seconds.isFinite())
        if (!isActive) {
            close()
            error("Animation binding is closed or has lost an owner")
        }
        time = seconds.coerceIn(0f, animation.duration)
        data = values
        try {
            refresh(simulation, pose)
        } catch (failure: Exception) {
            runCatching { close() }.exceptionOrNull()?.let(failure::addSuppressed)
            throw failure
        }
    }

    private fun refresh(simulation: SceneSimulationStep?, pose: Set<Scene>? = null) {
        val released = if (closed) {
            roles.asSequence().flatMap { it.claims }.filter { it.component == null }.mapNotNullTo(hashSetOf()) { it.node as? SceneObject }
        } else emptySet()
        ScenePoseEngine.evaluateAll(scenes, simulation = simulation, shouldPose = { scene, node, _, _ ->
            (pose == null || scene in pose) && roots.any { !it.isRemoved && node.isInBranch(it) }
        }, beforePose = { _, _, driver, _ ->
            if (released.isNotEmpty()) driver.activeTarget?.releaseFrozen(released)
        }) { scene, _ ->
            val owner = scene.extensionOrNull<Entity>()
            val context = if (owner == null) AnimatorEvaluationContext() else AnimatorEvaluationContext(owner)
            context.refreshSide = scene.context.side
            if (!closed && (preview || owner == null)) context.driverTime = time
            if (!closed) context.data = data
            context
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        for (group in layers.values) for (layer in group) layer.transition.clear()
        val failures = SceneFailures()
        for (scene in staged.keys) if (!scene.isClosed) scene.keepPlacement()
        listeners.forEach { failures.capture(it::close) }
        listeners.clear()
        for (root in roots) {
            if (!root.isRemoved && !root.scene.isClosed) {
                (root.scene.transformParent as? SceneMotionPreview)?.reset()
                failures.capture { root.poseDriverOrNull()?.pipeline?.unregister(this) }
            }
        }
        if (time.isFinite()) failures.capture {
            val release = staged.isEmpty() && roles.any { role ->
                val state = role.root.scene.extensionOrNull<SceneFollowState>()
                state?.drivingId?.let { it in role.placementConstraints } == true
            }
            refresh(if (release && !preview) SceneSimulationStep(playback = true) else null)
        }
        registrations.asReversed().forEach { failures.capture(it::close) }
        registrations.clear()
        failures.capture(ownership::close)
        failures.throwIfAny()
    }

    /** Compiling a plan neither acquires channels nor installs a pose contributor. */
    class Prepared internal constructor(
        private val animation: AnimationAsset,
        private val preview: Boolean,
        private val roles: List<AnimationRole>,
        private val plan: Map<AnimationRole, AnimationAsset>,
    ) {
        val stageAnimation = plan[roles.first()] ?: AnimationAsset(duration = animation.duration)
        /** External scenes written by this plan, excluding references used only for reading. */
        val animatedParticipants = roles.filter { it.address.isExternal && it.claims.isNotEmpty() }
            .associate { it.root.scene to it.actor.actions }
        private var installed = false

        fun validateReplacement(previous: SceneAnimationBinding?) {
            check(!installed)
            AnimationOwnership.validate(roles, previous?.roles.orEmpty())
        }

        /** An isolated stage may already be driven by SceneAnimationPlayback, including its VFX clock. */
        fun activate(stageSampledSeparately: Boolean = false, npcOwner: NpcActionOwner? = null): SceneAnimationBinding {
            check(!installed) { "Animation plan has already been activated" }
            validateReplacement(null)
            val bound = if (stageSampledSeparately) roles.drop(1) else roles
            val layers = if (stageSampledSeparately) plan - roles.first() else plan
            val binding = SceneAnimationBinding(animation, preview, bound, layers)
            try {
                binding.install(npcOwner)
                installed = true
                return binding
            } catch (failure: Exception) {
                runCatching { binding.close() }.exceptionOrNull()?.let(failure::addSuppressed)
                throw failure
            }
        }
    }

    companion object {
        /** Lookup only. Loading a missing body or creating its scene belongs to the world owner. */
        fun target(entity: Entity, level: Level): SceneObject? {
            if (entity.level() !== level || entity.isRemoved || !entity.isAlive) return null
            val root = entity.sceneObjectOrNull ?: return null
            return root.takeIf { !it.scene.isClosed && it.scene.extensionOrNull<Entity>() === entity &&
                level.isClientSide == (it.scene.context.side == LogicalSide.CLIENT) }
        }

        /** Accept only entities already attached to this level. No UUID lookup or entity creation happens here. */
        fun bindEntities(
            stage: SceneObject, animation: AnimationAsset, level: Level, actors: Map<SceneAddress, Entity>,
        ): SceneAnimationBinding = bind(stage, animation, actors.mapValues { (address, entity) ->
            requireNotNull(target(entity, level)) { "Unavailable actor '${entity.uuid}' for '$address'" }
        })

        /** Each key is the authored root of a role. No actor is spawned or reparented. */
        fun bind(stage: SceneObject, animation: AnimationAsset, roles: Map<SceneAddress, SceneObject>): SceneAnimationBinding =
            create(stage, animation, roles, preview = false).activate()

        /** Preview roles are visual samples owned by the same isolated preview scene. */
        fun preview(stage: SceneObject, animation: AnimationAsset, samples: Map<SceneAddress, SceneObject>): SceneAnimationBinding {
            require(samples.values.all { it.scene === stage.scene }) { "Preview targets must belong to the preview scene" }
            return create(stage, animation, samples, preview = true).activate()
        }

        /** A self-contained stage resolves all external dependencies against its declared cast. */
        fun prepareStage(
            stage: SceneObject, animation: AnimationAsset, roles: Map<SceneAddress, SceneObject>,
            untracked: Set<UUID> = emptySet(),
        ): Prepared {
            require(untracked.isEmpty() || stage.scene.context.side == LogicalSide.CLIENT) {
                "Only a client may omit owners outside entity tracking range"
            }
            return create(stage, animation, roles, preview = false, isolatedStage = true, untracked = untracked)
        }

        private fun create(
            stage: SceneObject, animation: AnimationAsset, targets: Map<SceneAddress, SceneObject>, preview: Boolean,
            isolatedStage: Boolean = false,
            untracked: Set<UUID> = emptySet(),
        ): Prepared {
            require(animation.duration.isFinite() && animation.duration >= 0f)
            val actors = mutableMapOf<SceneObject, AnimationActor>()
            fun role(address: SceneAddress, root: SceneObject): AnimationRole {
                require(address.relative && !address.isScene) { "Expected a relative role address: $address" }
                require(root.scene.context.side == stage.scene.context.side) { "Wrong logical side for $address" }
                val actor = actors.getOrPut(root) { AnimationActor(root, preview) }
                if (!preview && address.owner != null && actor.entity != null) {
                    require(address.owner == actor.entity.uuid) { "Wrong entity for $address" }
                }
                return AnimationRole(address, actor)
            }
            val roles = buildList {
                add(role(SceneAddress.self(), stage))
                for ((address, target) in targets) {
                    require(!address.isSelfRoot) { "The stage cannot be rebound" }
                    add(role(address, target))
                }
            }
            require(actors.values.mapNotNull { it.level }.distinct().size <= 1) { "Animation owners belong to different levels" }
            val plan = BoundAnimationPlan(stage, roles, isolatedStage, untracked).compile(animation)
            return Prepared(animation, preview, roles, plan)
        }
    }
}
