package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.client.models.internal.v2.links
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.stronglyConnectedComponents
import kotlin.math.floor
import java.util.UUID

/** Read-only dependency check. A prefab constraint and an attachment use the same address space. */
internal class AnimationDependencies(private val roles: List<AnimationRole>, private val untracked: Set<UUID>) {
    private val stage = roles.first().root
    private val edges = linkedMapOf<ComponentOwner, MutableSet<ComponentOwner>>()
    private val timed = mutableListOf<Link>()
    private data class Link(val owner: ComponentOwner, val target: SceneObject, val window: AnimationWindow, val clock: AnimationWindowClock?)

    fun validate() {
        val visited = hashSetOf<ComponentOwner>()
        fun inspect(owner: ComponentOwner) {
            if (!visited.add(owner)) return
            for ((id, value) in owner.components) {
                val strict = owner.scene === stage.scene
                if (strict) {
                    val payload = SceneComponentData.encode(value, true)
                    if (payload != null) SceneAddress.remapBindings(payload.getCompound("data")) { address ->
                        if (address.isExternal && address.owner !in untracked) resolve(owner, address)
                        address
                    }
                }
                if (owner.componentEnabled(id)) constraint(owner, value, strict)
            }
            if (owner is SceneObject) owner.children.forEach(::inspect)
        }
        for (role in roles) {
            inspect(role.root.scene)
            inspect(role.root)
        }
        fun graph(links: List<Link>): Map<ComponentOwner, Set<ComponentOwner>> {
            val graph = edges.mapValuesTo(linkedMapOf()) { it.value.toMutableSet() }
            for (link in links) graph.getOrPut(link.owner, ::linkedSetOf).add(link.target)
            return graph
        }
        fun checkGraph(graph: Map<ComponentOwner, Set<ComponentOwner>>) {
            val cycle = cycle(graph)
            require(cycle == null) { "Cyclic animation constraints: ${cycle?.joinToString(" -> ") { it.ownerAddress.toString() }}" }
        }
        checkGraph(edges)
        if (timed.isEmpty() || cycle(graph(timed)) == null) return
        val boundaries = sortedSetOf<Float>()
        for (link in timed) {
            for (window in link.clock?.project(link.window) ?: listOf(link.window)) {
                boundaries += window.start
                window.end?.let(boundaries::add)
            }
        }
        fun checkAt(time: Float) {
            checkGraph(graph(timed.filter { link ->
                val local = if (link.clock == null) time else link.clock.local(time) ?: return@filter false
                link.window.contains(local)
            }))
        }
        var previous: Float? = null
        for (time in boundaries) {
            previous?.let { checkAt(it + (time - it) * 0.5f) }
            checkAt(time)
            previous = time
        }
    }

    private fun resolve(owner: ComponentOwner, address: SceneAddress): ComponentOwner {
        val target = requireNotNull(owner.resolveOwner(address)) { "Unreachable constraint target '$address' on '${owner.ownerAddress}'" }
        if (address.isExternal) require(roles.any { it.address.owner == address.owner && it.root.scene === target.scene }) {
            "Undeclared animation owner '$address'"
        }
        return target
    }

    fun constraint(
        owner: ComponentOwner, value: Any, strict: Boolean, windows: List<AnimationWindow>? = null,
        clock: AnimationWindowClock? = null,
    ) {
        fun link(source: ComponentOwner, address: SceneAddress?) {
            if (address == null || address.owner in untracked) return
            val target = if (strict) resolve(owner, address) as? SceneObject else owner.resolveOwner(address) as? SceneObject
            if (target == null) {
                require(!strict) { "A constraint requires a node at '$address'" }
                return
            }
            require((source as? SceneObject)?.spatialScope === target.spatialScope) {
                "Constraint target '$address' is outside the animation space"
            }
            if (source.scene !== target.scene) roles.filter { it.root.scene === target.scene }.forEach { it.suppliesPose = true }
            if (windows == null) edges.getOrPut(source, ::linkedSetOf).add(target)
            else for (window in windows) timed += Link(source, target, window, clock)
            var node: SceneObject = target
            while (true) {
                val parent = node.transformParent
                if (parent == null && node.spatialScope != null) break
                if (!edges.getOrPut(node, ::linkedSetOf).add(parent ?: node.scene)) break
                node = parent ?: break
            }
        }
        when (value) {
            is ChildOf -> link(owner, value.targetAddress)
            is IkChain -> if (owner is SceneObject) for (bone in value.links(owner)) {
                link(bone, value.targetAddress)
                link(bone, value.poleAddress)
            }
        }
    }

    private fun cycle(graph: Map<ComponentOwner, Set<ComponentOwner>>) =
        stronglyConnectedComponents(graph.keys.toList(), graph).firstOrNull {
            it.size > 1 || it.first() in graph[it.first()].orEmpty()
        }
}

/** Maps a constraint window back through the placements enclosing its clip. */
internal class AnimationWindowClock(
    private val asset: AnimationAsset, private val clip: AnimationClipPlacement,
    private val duration: Float, private val parent: AnimationWindowClock?,
) {
    fun local(time: Float): Float? {
        val at = if (parent == null) time else parent.local(time) ?: return null
        val row = asset.clips.filter { it.row == clip.row }
        if (AnimationNla.evaluateRow(row, at).none { it.placement === clip }) return null
        return clip.localTimeAt(at, duration)
    }

    fun project(window: AnimationWindow): List<AnimationWindow> {
        val local = intervals(window)
        return if (parent == null) local else local.flatMap(parent::project)
    }

    private fun intervals(window: AnimationWindow): List<AnimationWindow> = buildList {
        val low = maxOf(0f, window.start)
        val high = minOf(duration, window.end ?: duration)
        if (low > high || clip.length <= AnimationClipPlacement.DURATION_EPSILON) return@buildList
        if (duration <= AnimationClipPlacement.DURATION_EPSILON || low == 0f && high == duration &&
            clip.playMode != AnimationPlayMode.Once) {
            add(AnimationWindow(clip.start, clip.end))
            return@buildList
        }
        val trim = clip.trimIn.coerceAtLeast(0f)
        val end = trim + (minOf(clip.end, asset.duration) - clip.start) * clip.safeSpeed
        if (end < trim) return@buildList
        fun emit(start: Float, finish: Float) {
            val a = maxOf(trim, start)
            val b = minOf(end, finish)
            if (a <= b) add(AnimationWindow(clip.start + (a - trim) / clip.safeSpeed, clip.start + (b - trim) / clip.safeSpeed))
        }
        when (clip.playMode) {
            AnimationPlayMode.Once -> emit(low, high)
            AnimationPlayMode.ClampForever -> emit(low, if (high == duration) end else high)
            AnimationPlayMode.PingPong, AnimationPlayMode.Loop -> {
                val period = if (clip.playMode == AnimationPlayMode.PingPong) 2f * duration else duration
                val first = floor(trim / period).toLong()
                val last = floor(end / period).toLong()
                for (i in first..last) {
                    val base = i * period
                    emit(base + low, base + high)
                    if (clip.playMode == AnimationPlayMode.PingPong) emit(base + period - high, base + period - low)
                }
            }
        }
    }
}
