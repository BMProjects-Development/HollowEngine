package ru.hollowhorizon.hollowengine.common.scene

import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.models.internal.animator.SceneMotionFrame
import ru.hollowhorizon.hollowengine.client.models.internal.v2.links
import ru.hollowhorizon.hollowengine.common.animation.SceneMotion
import ru.hollowhorizon.hollowengine.common.animation.unclaimedMotion
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.utils.stronglyConnectedComponents
import java.util.IdentityHashMap
import java.util.UUID

/** Unconstrained placement survives repeated IK solves and temporary loss of the visual model. */
internal class SceneFollowState {
    var free: SceneWorldSpace? = null
    var drivingId: UUID? = null
    var collision = SceneCollision.RESPECT

    fun release() {
        free = null
        drivingId = null
    }
}

internal val Scene.freePlacement get() = extensionOrNull<SceneFollowState>()?.free
internal fun Scene.keepPlacement(id: UUID? = null) {
    val state = extensionOrNull<SceneFollowState>() ?: return
    if (id != null && id != state.drivingId) return
    state.release()
    if (id != null) context.movement?.placementChanged()
}

/** One simulation step. Contributors propose poses, only the final dependency pass writes to the host. */
internal class SceneSimulationStep(
    private val playback: Boolean = false,
    private val staged: Map<Scene, SceneCollision>? = null,
) {
    private val frames = IdentityHashMap<Scene, SceneMotionFrame>()
    fun frame(scene: Scene) = frames.getOrPut(scene, ::SceneMotionFrame)

    private val desired = IdentityHashMap<Scene, SceneMove>()
    private val committed = IdentityHashMap<Scene, SceneWorldSpace>()

    fun base(scene: Scene) = desired[scene]?.pose ?: (scene.context.movement as? TickSceneMovement)?.pending?.pose
        ?: scene.freePlacement ?: scene.context.worldSpace()

    fun advance(scene: Scene, motion: SceneMotion) {
        if (motion.empty) return
        val previous = desired[scene] ?: (scene.context.movement as? TickSceneMovement)?.pending
        propose(scene, motion.from(base(scene)), previous?.collision ?: SceneCollision.RESPECT,
            motion.rotates || previous?.rotates == true, continuous = previous?.continuous != false)
    }

    fun propose(
        scene: Scene, pose: SceneWorldSpace, collision: SceneCollision = SceneCollision.RESPECT, rotates: Boolean = true,
        continuous: Boolean = false,
    ) {
        check(scene !in committed)
        desired[scene] = SceneMove(pose, collision, rotates, continuous = continuous)
    }

    internal fun moved(scene: Scene) = committed[scene]
    private fun accepted(scene: Scene) = moved(scene) ?: scene.context.worldSpace()

    internal fun commit(scene: Scene, link: PlacementLink?) {
        if (scene.context.side != LogicalSide.SERVER || scene.isClosed || scene in committed) return
        val mover = scene.context.movement ?: return
        if (staged != null && scene !in staged) return
        if (mover is TickSceneMovement) {
            if (mover.staged && staged == null) return
            if (playback) {
                desired[scene]?.let { mover.pending = it }
                return
            }
            mover.pending?.let { desired.putIfAbsent(scene, it) }
            mover.pending = null
        }
        frames[scene]?.let { advance(scene, scene.unclaimedMotion(it.motion)) }
        val previous = scene.extensionOrNull<SceneFollowState>()
        if (link == null && previous?.free == null && scene !in desired) return
        val free = base(scene)
        val resolved = link?.takeUnless { it.target.scene.isClosed }?.resolve(free, accepted(link.target.scene))
        val releasing = resolved == null && previous?.free != null
        if (releasing && staged != null && previous.drivingId?.let { id ->
                val constraint = scene.component(id) as? ChildOf
                constraint != null && scene.componentEnabled(id) && constraint.targetAddress != null && constraint.target == null
            } == true) {
            scene.keepPlacement(previous.drivingId)
            return
        }
        val collision = staged?.get(scene) ?: if (resolved != null) link.constraint.collision
            else desired[scene]?.collision ?: previous?.collision?.takeIf { releasing } ?: SceneCollision.RESPECT
        if (resolved != null) {
            val state = previous ?: scene.extension(::SceneFollowState)
            state.free = free.snapshot()
            state.drivingId = link.constraint.componentId
            state.collision = collision
        } else previous?.release()
        val actual = if (mover is TickSceneMovement) {
            val rotates = resolved != null || releasing || desired[scene]?.rotates == true
            val rigidLink = if (resolved != null && link.constraint.weight == 1f) link.constraint.componentId else null
            val continuous = resolved == null && !releasing && desired[scene]?.continuous == true
            mover.apply(SceneMove(resolved ?: free, collision, rotates, rigidLink, continuous))
        } else mover.move(resolved ?: free, collision)
        committed[scene] = actual
        if (releasing) mover.placementChanged()
    }
}

private fun SceneWorldSpace.snapshot() = SceneWorldSpace(Vector3d(position), QuatF(rotation), Vec3f(scale))

internal class PlacementLink(val constraint: ChildOf, val target: SceneObject) {
    fun resolve(free: SceneWorldSpace, space: SceneWorldSpace): SceneWorldSpace? {
        if (constraint.isDestroyed || !constraint.isActive || target.isRemoved || target.scene.isClosed || !target.isActive || constraint.target !== target) return null
        val matrix = MutableMat4f().set(target.worldTransform).mul(constraint.localOffsetMatrix())
        val position = space.toWorld(matrix.getTranslation())
        val rotation = (space.rotation * target.worldTransform.getRotation() * constraint.offsetOrientation()).normed()
        if (!position.isFinite || !rotation.sqrLength().isFinite()) return null
        val weight = constraint.weight.coerceIn(0f, 1f)
        if (weight == 1f) return SceneWorldSpace(position, rotation, free.scale)
        return SceneWorldSpace(
            Vector3d(free.position).lerp(position, weight.toDouble()),
            free.rotation.mix(rotation, weight).normed(), free.scale,
        )
    }
}

/** A target consumes its ancestor transforms, the placement of its scene and any IK goals driving that chain. */
internal class ScenePlacementPlan(private val scenes: List<Scene>) {
    private val links = linkedMapOf<Scene, PlacementLink>()
    private val edges = linkedMapOf<ComponentOwner, MutableSet<ComponentOwner>>()
    private val cycles = mutableListOf<ChildOfCycle>()
    private val dependencies = scenes.associateWith { linkedSetOf<Scene>() }

    init {
        for (scene in scenes) {
            for ((owner, id) in scene.activeBindings(ChildOf::class)) {
                val link = owner.component(id) as? ChildOf ?: continue
                if (!link.weight.isFinite() || link.weight <= 0f) continue
                val target = link.target?.takeIf { it.isActive && !it.isRemoved } ?: continue
                if (owner is Scene) {
                    if (target.spatialScope == null) links[scene] = PlacementLink(link, target)
                } else if (owner is SceneObject && owner.sharesSpaceWith(target)) edge(owner, target)
            }
            for ((owner, id) in scene.activeBindings(IkChain::class)) {
                val ik = owner.component(id) as? IkChain ?: continue
                if (ik.blend <= 0f && ik.weight.source.toFloatOrNull() == 0f) continue
                val tip = owner as? SceneObject ?: continue
                val goals = listOfNotNull(ik.target, ik.pole)
                if (goals.isEmpty()) continue
                for (bone in ik.links(tip)) for (goal in goals) edge(bone, goal)
            }
        }
        for ((scene, link) in links) edge(scene, link.target)
        for (group in stronglyConnectedComponents(edges.keys.toList(), edges)) {
            if (group.size < 2) continue
            val cyclic = group.filterIsInstance<Scene>()
            if (cyclic.isEmpty()) continue
            cycles += ChildOfCycle(group.filterIsInstance<SceneObject>(), cyclic)
            for (scene in cyclic) {
                links.remove(scene)
                edges.remove(scene)
            }
        }
        for ((owner, targets) in edges) {
            val deps = dependencies[owner.scene] ?: continue
            for (target in targets) if (target.scene !== owner.scene && target.scene in dependencies) deps += target.scene
        }
    }

    private fun edge(owner: ComponentOwner, target: SceneObject) {
        edges.getOrPut(owner, ::linkedSetOf).add(target)
        var node = target
        while (true) {
            val parent = node.transformParent
            if (parent == null && node.spatialScope != null) break
            if (!edges.getOrPut(node, ::linkedSetOf).add(parent ?: node.scene)) break
            node = parent ?: break
        }
    }

    fun report() = SceneConstraintReport(links.size, cycles)

    fun finish(step: SceneSimulationStep?, solve: (List<Scene>) -> Unit) {
        fun evaluate(group: List<Scene>) {
            for (scene in group) {
                val link = links[scene]
                step?.commit(scene, link)
                val display = scene.transformParent as? ScenePlacementParent ?: continue
                display.constrain(link)
            }
            solve(group)
        }
        for (group in stronglyConnectedComponents(scenes, dependencies)) {
            if (group.size == 1 || group.none { it in links }) {
                evaluate(group)
                continue
            }
            val remaining = group.toMutableSet()
            while (remaining.isNotEmpty()) {
                val ready = remaining.filter { links[it]?.target?.scene !in remaining }
                check(ready.isNotEmpty()) { "Unresolved placement cycle" }
                evaluate(ready)
                remaining.removeAll(ready.toSet())
            }
        }
    }
}
