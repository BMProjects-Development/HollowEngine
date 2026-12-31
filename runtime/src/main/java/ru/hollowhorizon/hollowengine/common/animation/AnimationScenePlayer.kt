package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*

/** Applies timed attachments, property tracks and enabled tracks to a live subtree. */
internal class AnimationScenePlayer {
    private val attached = linkedMapOf<ComponentEntry, AnimationAttachment>()
    private var activeRoot: SceneObject? = null
    private var removal: AutoCloseable? = null
    private val switches = Windows<SceneObject>(
        { it.scene.animationRest.switches.retain(it) },
        { it.scene.animationRest.switches.release(it) },
    )
    private val fields = Windows<AnimationRestState.Field>(
        { it.entry.owner.scene.animationRest.retain(it) },
        { it.entry.owner.scene.animationRest.release(it) },
    )
    private val enabled = Windows<ComponentEntry>(
        { it.owner.scene.animationRest.components.retain(it) },
        { it.owner.scene.animationRest.components.release(it) },
    )
    private val clockOwner = Any()
    private val clocks = Windows<ClipClock>({}, { it.release(clockOwner) })
    private val windows = listOf(switches, fields, enabled, clocks)

    private fun sampleClock(entry: ComponentEntry, time: Float) {
        val clock = entry.clipClock ?: return
        clocks += clock
        clock.sample(clockOwner, time)
    }

    val isActive get() = activeRoot != null

    fun apply(root: SceneObject, target: PoseTarget?, moments: List<AnimationMoment>) {
        if (activeRoot !== root && isActive) clear()
        if (root.isRemoved || root.scene.isClosed || moments.none {
                it.transition != null || it.animation.attachments.isNotEmpty() || it.animation.properties.isNotEmpty() ||
                    it.animation.nodes.any { node -> node.property == NodeTrackProperty.ENABLED }
            }) {
            if (isActive) clear()
            return
        }
        try {
            val active = mutableSetOf<ComponentEntry>()
            val failures = SceneFailures()

            applyAttachments(root, moments, active)
            detachStaleComponents(active, failures)
            applyTracks(root, moments)
            fields.endFrame(failures)
            applySwitches(root, target, moments)
            switches.endFrame(failures)
            enabled.endFrame(failures)
            clocks.endFrame(failures)
            if (activeRoot == null) {
                activeRoot = root
                removal = root.onRemoval(::clear)
            }
            failures.throwIfAny()
        } catch (failure: Exception) {
            runCatching { clear() }.exceptionOrNull()?.let { if (it !== failure) failure.addSuppressed(it) }
            throw failure
        }
    }

    fun clear() {
        val failures = SceneFailures()
        removal?.close()
        removal = null
        activeRoot = null
        samples.clear()
        detachStaleComponents(emptySet(), failures)
        windows.forEach { it.clear(failures) }
        failures.throwIfAny()
    }

    private class Windows<T>(private val enter: (T) -> Unit, private val exit: (T) -> Unit) {
        private val active = linkedSetOf<T>()
        private val seen = hashSetOf<T>()

        operator fun plusAssign(target: T) {
            visit(target)
        }

        fun visit(target: T): Boolean {
            if (active.add(target)) enter(target)
            return seen.add(target)
        }

        fun seen(target: T) = target in seen

        fun endFrame(failures: SceneFailures) {
            val iterator = active.iterator()
            while (iterator.hasNext()) {
                val target = iterator.next()
                if (target in seen) continue
                iterator.remove()
                failures.capture { exit(target) }
            }
            seen.clear()
        }

        fun clear(failures: SceneFailures) {
            seen.clear()
            endFrame(failures)
        }
    }

    private fun setEnabled(entry: ComponentEntry, value: Boolean) {
        enabled += entry
        entry.store.setEnabled(entry.id, value, replicate = false)
    }

    private fun applyAttachments(
        root: SceneObject,
        moments: List<AnimationMoment>,
        active: MutableSet<ComponentEntry>,
    ) {
        for (moment in moments) {
            if (moment.animation.attachments.isEmpty()) continue
            val scopedRoot = root.resolveRelative(moment.scopePath) ?: continue
            for (attachment in moment.animation.attachments) {
                if (attachment.target.isExternal || !attachment.isActive(moment.time)) continue
                val node = resolveAnimationTarget(scopedRoot, attachment.target) ?: continue
                val entry = node.componentSet.entry(attachment.id)
                if (entry != null && attached[entry] === attachment) {
                    active += entry
                    sampleClock(entry, moment.time)
                    continue
                }
                val value = SceneComponentData.readPrefabResolvingSelf(attachment.component, scopedRoot) ?: continue
                if (value.data !is Component || node.attachmentProblem(value.data, local = true, replacing = attachment.id) != null) continue
                if (entry == null) {
                    node.attachLocal(value.data, attachment.id, value.enabled)
                    val created = node.componentSet.entry(attachment.id) ?: continue
                    attached[created] = attachment
                    node.scene.animationRest.attached.add(created)
                    active += created
                    sampleClock(created, moment.time)
                    continue
                }
                if (entry.type != ComponentRegistry.canonicalType(value.data::class)) continue
                sampleClock(entry, moment.time)
                val config = value.data.schema().configuration
                if (entry in attached) {
                    attached[entry] = attachment
                    active += entry
                    entry.store.set(entry.id, value.data, replicate = false)
                    entry.store.setEnabled(entry.id, value.enabled, replicate = false)
                    node.scene.animationRest.received(entry, config.mapTo(hashSetOf()) { it.key }, structural = true)
                } else {
                    for (field in config) fields += AnimationRestState.Field(entry, field.index)
                    entry.store.set(entry.id, value.data, replicate = false)
                    setEnabled(entry, value.enabled)
                }
            }
        }
    }

    private data class TargetField(val entry: ComponentEntry, val name: String)
    private class Step(val moment: AnimationMoment, val value: DiscreteValue, val scope: SceneObject)
    private val samples = mutableMapOf<TargetField, DiscreteSample>()

    private fun applyTracks(
        root: SceneObject,
        moments: List<AnimationMoment>,
    ) {
        if (moments.none { it.transition != null || it.animation.properties.isNotEmpty() }) {
            samples.clear()
            return
        }
        val steps = linkedMapOf<TargetField, Step>()
        for (moment in moments) {
            val scopedRoot = root.resolveRelative(moment.scopePath) ?: continue
            val grouped = LinkedHashMap<ComponentEntry, MutableList<PropertyAnimationTrack>>()
            for (track in moment.animation.properties) {
                val componentId = track.componentId ?: continue
                if (track.valueType.isNotEmpty() && AnimationValueTypes.byId(track.valueType) == null) continue
                val targetNode = resolveAnimationTarget(scopedRoot, track.target) ?: continue
                if (targetNode.isRemoved) continue
                val entry = targetNode.componentSet.entry(componentId) ?: continue
                if (track.discrete.isNotEmpty()) {
                    if (moment.additive || moment.weight <= 0f) continue
                    val value = track.discreteAt(moment.time) ?: continue
                    val key = TargetField(entry, ComponentFields.fieldName(entry.data, track.property))
                    val previous = steps[key]
                    if (previous == null || moment.supersedes(previous.moment)) {
                        steps[key] = Step(moment, value, scopedRoot)
                    }
                    continue
                }
                sampleClock(entry, moment.time)
                if (track.property == ComponentFields.ENABLED_PROPERTY) {
                    setEnabled(entry, ComponentFields.evaluateEnabled(track, moment.time, entry.enabled))
                } else {
                    grouped.getOrPut(entry) { ArrayList() }.add(track)
                }
            }
            for ((entry, tracks) in grouped) {
                val input = entry.data
                val schema = ComponentSchema.of(input)
                var result = input
                for (track in tracks) {
                    result = ComponentFields.applyTrack(
                        result, track.property, moment.time, track, moment.weight, moment.transition, entry,
                    ) { name ->
                        val index = schema?.get(name.substringBefore('.'))?.index ?: return@applyTrack null
                        val field = AnimationRestState.Field(entry, index, name.substringAfter('.', ""))
                        if (!fields.visit(field) || moment.weight >= 1f && track.curves.all { it.influence >= 1f }) return@applyTrack null
                        if (field.path.isNotEmpty() && fields.seen(field.copy(path = ""))) return@applyTrack null
                        entry.owner.scene.animationRest.initial(field)
                    } ?: result
                }
                if (result !== input) entry.store.set(entry.id, result, replicate = false)
            }
        }
        if (moments.any { it.transition != null }) {
            for (transition in moments.mapNotNull { it.transition }.distinct()) transition.apply { fields += it }
        }
        samples.keys.retainAll(steps.keys)
        for ((key, step) in steps) {
            val (entry, name) = key
            val input = entry.data
            val schema = ComponentSchema.of(input) ?: continue
            val sample = samples.getOrPut(key, ::DiscreteSample)
            val result = ComponentFields.applyDiscrete(input, name, step.value, sample, step.scope) { path ->
                val field = schema[path.substringBefore('.')] ?: return@applyDiscrete null
                fields.visit(AnimationRestState.Field(entry, field.index, path.substringAfter('.', "")))
                null
            } ?: continue
            sampleClock(entry, step.moment.time)
            if (result !== input) entry.store.set(entry.id, result, replicate = false)
        }
    }

    private fun applySwitches(
        root: SceneObject,
        target: PoseTarget?,
        moments: List<AnimationMoment>,
    ) {
        for (moment in moments) {
            val scope = moment.scopePath
            val scopedRoot = root.resolveRelative(scope) ?: continue
            val scopedTarget = if (scope.isEmpty()) target else target?.scopedTo(scopedRoot)
            for (track in moment.animation.nodes) {
                if (track.property != NodeTrackProperty.ENABLED) continue
                val node = resolveNodeTrack(scopedRoot, scopedTarget, track) ?: continue
                if (node.isRemoved) continue
                switches += node
                node.enabled = track.enabledAt(moment.time)
            }
        }
    }

    private fun detachStaleComponents(keep: Set<ComponentEntry>, failures: SceneFailures) {
        for (entry in attached.keys.filter { it !in keep }) {
            attached.remove(entry)
            val node = entry.owner
            node.scene.animationRest.attached.remove(entry)
            if (!node.isRemoved && !node.scene.isClosed && entry.store.contains(entry)) {
                failures.capture {
                    node.detachInternal(entry.id, recordDefaultRemoval = false)
                }
            }
        }
    }

    private fun resolveNodeTrack(
        scopedRoot: SceneObject,
        target: PoseTarget?,
        track: NodeAnimationTrack,
    ): SceneObject? {
        if (track.target != null) return resolveAnimationTarget(scopedRoot, track.target) as? SceneObject
        if (track.node.isBlank()) return scopedRoot
        target?.node(track.node)?.takeUnless { it.isRemoved }?.let { return it }
        return findDescendantByName(scopedRoot, track.node)
    }

    private fun findDescendantByName(node: SceneObject, name: String): SceneObject? {
        for (child in node.children) {
            if (child.name == name) return child
            findDescendantByName(child, name)?.let { return it }
        }
        return null
    }

}

internal fun resolveAnimationTarget(root: SceneObject, address: SceneAddress?): ComponentOwner? = when {
    address?.isScene == true -> root.resolveOwner(address)
    address == null -> root
    address.relative && !address.isExternal -> root.resolveRelative(address.path)
    else -> root.resolveAddress(address)
}
