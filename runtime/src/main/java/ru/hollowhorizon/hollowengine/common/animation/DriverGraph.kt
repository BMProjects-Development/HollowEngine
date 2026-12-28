package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.LOGGER
import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.GeneratedAccess
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*

/** One graph per logical scene. Resolve addresses and dependencies only on structural changes. */
internal class DriverGraph(private val scene: Scene) : AutoCloseable {
    val transforms = DrivenTransforms()

    private sealed interface Slot {
        val name: String
        val channel: Int
        fun read(): Float?
    }

    private data class TransformSlot(
        val node: SceneObject, val part: DriverTransform, override val channel: Int, val poses: DrivenTransforms,
    ) : Slot {
        override val name get() = part.name
        override fun read() = poses.read(node, part, channel)
    }

    private data class ComponentSlot(
        val entry: ComponentEntry, override val name: String, override val channel: Int, val type: NumericType<*>,
    ) : Slot {
        val access = ComponentFields.Channel(name, channel, type)
        val field = AnimationRestState.Field(entry, checkNotNull(ComponentSchema.of(entry.data)?.get(name.substringBefore('.'))).index,
            name.substringAfter('.', ""))
        override fun read() = access.read(entry.data)
    }

    private class Binding(
        val owner: Driver, val slot: Slot, val formula: ChannelFormula, val inputs: Map<String, Slot>,
    ) {
        private val variables = mutableMapOf<String, Float>()
        var lastValue = 0f
        var needsPose = false
        fun evaluate(context: AnimatorEvaluationContext): Float? {
            for ((key, input) in inputs) variables[key] = input.read() ?: return null
            val time = context.driverTime ?: context.life_time
            return context.withChannels(time, time, 0f, 1f, variables) { formula.sample(context) }
        }
    }

    private val members = linkedSetOf<Driver>()
    private var order = emptyList<Binding>()
    private data class FormulaKey(val source: String, val inputs: Set<String>)
    private val formulas = mutableMapOf<FormulaKey, ChannelFormula>()
    private var dirty = true
    private val retained = mutableMapOf<Slot, Binding>()
    private val activeChannels = mutableMapOf<AnimationRestState.Field, Int>()
    private val subscription = scene.onChanged.register { event ->
        if (event is SceneChangedEvent.Hierarchy || event is SceneChangedEvent.Activity ||
            event is SceneChangedEvent.Component && (event.change !is ComponentChange.Properties || event.replicate)
        ) invalidate()
    }

    fun hasIn(root: SceneObject) = members.any { it.sceneObject?.isInBranch(root) == true }

    fun add(component: Driver) {
        members += component
        invalidate()
    }

    fun remove(component: Driver) {
        members -= component
        for (slot in retained.filterValues { it.owner === component }.keys) release(slot)
        order = order.filterNot { it.owner === component }
        invalidate()
    }

    fun invalidate() { dirty = true }

    private fun release(slot: Slot) {
        if (retained.remove(slot) == null) return
        if (slot is TransformSlot) {
            transforms.release(slot.node, slot.part, slot.channel)
            return
        }
        check(slot is ComponentSlot)
        val field = slot.field
        val rest = scene.animationRest
        val entry = slot.entry
        val remaining = activeChannels.getValue(field) and (1 shl slot.channel).inv()
        if (remaining == 0) activeChannels.remove(field) else activeChannels[field] = remaining
        if (remaining != 0 && !entry.owner.isRemoved && entry.store.contains(entry)) {
            rest.initial(field)?.let(slot.access::initial)?.let {
                slot.access.write(entry.data as GeneratedAccess, it) {}
            }
        }
        rest.release(field)
    }

    private fun resolve(owner: SceneObject, property: DriverProperty): Slot? {
        val address = property.target
        val node = owner.resolveOwner(address.node) ?: return null
        if (node.scene !== scene || node.isRemoved) return null
        val id = address.id
        if (id == null) {
            if (node !is SceneObject || property.channel !in 0..2) return null
            val part = DriverTransform.entries.find { it.name == property.property } ?: return null
            return TransformSlot(node, part, property.channel, transforms)
        }
        val entry = node.componentSet.entry(id) ?: return null
        if (entry.data !is GeneratedAccess || entry.data is Driver) return null
        val field = ComponentFields.animatable(entry.data).singleOrNull { it.name == property.property } ?: return null
        if (property.channel !in field.values.indices) return null
        return ComponentSlot(entry, field.name, property.channel, field.type as? NumericType<*> ?: return null)
    }

    private fun rebuild() {
        dirty = false
        val bindings = mutableListOf<Binding>()
        val sources = mutableSetOf<FormulaKey>()
        for (driver in members) {
            val root = driver.sceneObject ?: continue
            if (driver.expression.isBlank()) continue
            val output = resolve(root, driver.output) ?: continue
            val inputs = driver.inputs.mapNotNull { input ->
                resolve(root, input.source)?.let { input.name to it }
            }.toMap()
            if (inputs.size != driver.inputs.size || inputs.keys.any { !driver.inputs.validInputName(it) }) continue
            val key = FormulaKey(driver.expression, inputs.keys.toSet())
            sources += key
            val formula = formulas.getOrPut(key) { ChannelFormula(key.source, driverLanguage(key.inputs)) }
            if (formula.error != null) {
                LOGGER.warn("Invalid driver for {}: {}", output.name, formula.error)
                continue
            }
            bindings += Binding(driver, output, formula, inputs)
        }
        formulas.keys.retainAll(sources)
        val pending = bindings.groupBy { it.slot }.toMutableMap()
        val earlyOutputs = hashSetOf<Slot>()
        order = buildList {
            while (pending.isNotEmpty()) {
                val ready = pending.values.mapNotNull { it.singleOrNull() }
                    .filter { binding -> binding.inputs.values.none { it in pending } }
                if (ready.isEmpty()) {
                    LOGGER.warn("Cyclic or competing property drivers: {}", pending.keys.map { it.name })
                    break
                }
                for (binding in ready) {
                    binding.needsPose = binding.slot is TransformSlot || binding.inputs.values.any { it !in earlyOutputs }
                    if (!binding.needsPose) earlyOutputs += binding.slot
                    add(binding)
                    pending.remove(binding.slot)
                }
            }
        }
        val live = order.mapTo(hashSetOf()) { it.slot }
        for (field in retained.keys - live) release(field)
    }

    fun prepare(scope: SceneObject?, context: (SceneObject) -> AnimatorEvaluationContext): Frame? {
        if (dirty) rebuild()
        if (order.isEmpty()) return null
        return Frame(scope, context)
    }

    inner class Frame(
        private val scope: SceneObject?, private val context: (SceneObject) -> AnimatorEvaluationContext,
    ) {
        private val clocks = mutableMapOf<SceneObject, AnimatorEvaluationContext>()

        init { sample(afterAnimation = false) }

        fun finish() {
            // A clip may have detached a source or target between the two sampling phases.
            if (dirty) rebuild()
            sample(afterAnimation = true)
            transforms.apply()
        }

        private fun sample(afterAnimation: Boolean) {
            for (binding in order) {
                val root = binding.owner.sceneObject ?: continue
                if (scope != null && !root.isInBranch(scope)) continue
                val slot = binding.slot
                if (!afterAnimation && slot is TransformSlot) transforms.restore(slot.node)
                if (binding.needsPose != afterAnimation) continue
                val value = binding.evaluate(clocks.getOrPut(root) { context(root) })
                if (value == null) {
                    release(slot)
                    continue
                }
                if (slot is TransformSlot) {
                    transforms.set(slot.node, slot.part, slot.channel, value)
                    retained[slot] = binding
                    continue
                }
                check(slot is ComponentSlot)
                val applied = slot.access.write(slot.entry.data as GeneratedAccess, value) {
                    binding.lastValue = value
                    if (retained.put(slot, binding) == null) {
                        activeChannels[slot.field] = channels(slot.field) or (1 shl slot.channel)
                        scene.animationRest.retain(slot.field)
                    }
                }
                if (!applied) release(slot)
            }
        }
    }

    /** Once all clips let go, restore unbound channels and keep the latest driver samples. */
    fun restoreIfOnlyDrivers(field: AnimationRestState.Field, users: Int, original: Any?) {
        if (original == null || channels(field).countOneBits() != users) return
        val samples = retained.values.filter { (it.slot as? ComponentSlot)?.field == field }
        val values = samples.associate { it.slot.channel to it.lastValue }
        (samples.first().slot as ComponentSlot).access.restore(field.entry.data as GeneratedAccess, original, values)
    }

    fun channels(field: AnimationRestState.Field) = activeChannels[field] ?: 0

    override fun close() {
        subscription.close()
        for (field in retained.keys.toList()) release(field)
        formulas.clear()
        members.clear()
        order = emptyList()
    }
}
