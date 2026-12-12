package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.*
import java.util.UUID

/** Owns the live instance and publishes protected snapshots on demand. */
internal class ManagedComponent(
    val owner: ComponentOwner,
    val id: UUID,
    private val store: SceneComponentStore,
    initial: GeneratedAccess,
    private val attached: () -> Boolean,
) {
    private val root = SchemaPath()
    private var instance = owned(initial) as GeneratedAccess
    private var snapshot: Any? = initial
    private var editing = false
    private var transitionTick: Int? = null
    private val context get() = owner.scene.context

    init {
        attach(instance, root)
    }

    private fun validate() {
        check(attached() && !owner.isRemoved && !owner.scene.isClosed) { "Stale component reference $id" }
    }

    private fun checkWritable() {
        validate()
        check(!editing) { "Use the draft inside edit for component $id" }
    }

    fun input(): GeneratedAccess {
        validate()
        return instance
    }

    fun stored(): GeneratedAccess = instance

    // Lifecycle callbacks can still inspect the last published value during removal.
    fun publication(): Any = snapshot ?: published(instance).also { snapshot = it }

    fun definition(): DefaultComponent? {
        validate()
        return (owner as? SceneObject)?.defaultComponentEntry(id)
    }

    fun persisted(): Any? {
        validate()
        if (owner is SceneObject && !owner.isPersistent) return null
        return store.persistedComponent(id)
    }

    fun enabled(): Boolean {
        validate()
        return store.inputEnabled(id)
    }

    fun enable(value: Boolean, persist: Boolean) {
        checkWritable()
        if (persist) check(persisted() != null) { "Temporary component $id" }
        store.setEnabled(id, value, persist, keepOutput = true)
    }

    fun visualInput(): Any {
        val value = input()
        if (transitionTick == null || transitionTick != context.interpolationTick) return value
        val alpha = context.partialTick.coerceIn(0f, 1f)
        if (alpha >= 1f) return value
        return sample(value, alpha) as GeneratedAccess
    }

    fun write(path: SchemaPath, value: Any?, immediate: Boolean = false, persist: Boolean = false) {
        checkWritable()
        val saved = if (persist) savedReplacement(path, value) else null
        val leaf = path.field(instance)
        if (leaf != null && leaf.second.mutable) {
            val (parent, field) = leaf
            val binding = bindingOf(parent)
            assign(binding, field.index, value, saved, immediate)
            return
        }
        val next = path.replace(instance, detached(value)) as GeneratedAccess
        val anchors = if (immediate) mapOf(path to path.read(next)) else emptyMap()
        replace(next, saved, replacements = setOf(path), anchors = anchors, changedPath = path)
    }

    private fun savedReplacement(path: SchemaPath, value: Any?): Any =
        path.replace(checkNotNull(persisted()) { "Temporary component $id" }, detached(value))

    private fun assign(binding: LiveBinding, index: Int, value: Any?, saved: Any?, immediate: Boolean) {
        checkWritable()
        binding.checkAccess()
        val before = binding.source.heRead(index)
        val changed = before != value
        val replacement = if (changed) owned(value) else before
        val path = binding.children[index]
        if (!changed && saved == null) {
            if (immediate) snap(before, binding, index)
            return
        }
        store.mutateManaged(id, saved, if (changed) setOf(path) else emptySet()) {
            if (changed) {
                val write = FieldWrite(binding, index, replacement)
                apply(write, if (immediate) mapOf(path to replacement) else emptyMap())
                snapshot = null
            } else if (immediate) snap(before, binding, index)
        }
    }

    fun edit(path: SchemaPath, immediate: Boolean, block: (Any) -> Unit) {
        checkWritable()
        val before = input()
        val draft = ComponentDraft(detached(path.read(before)) as GeneratedAccess, path)
        editing = true
        val result = try {
            draft.run(immediate, block)
        } finally {
            editing = false
        }
        checkWritable()
        check(input() === before) { "Component $id was replaced during edit" }
        replace(path.replace(before, result) as GeneratedAccess, null, draft.writes, draft.snaps)
    }

    fun replace(
        next: GeneratedAccess, saved: Any?, replacements: Set<SchemaPath> = emptySet(),
        anchors: Map<SchemaPath, Any?> = emptyMap(),
        changedPath: SchemaPath? = null,
    ) {
        checkWritable()
        val writes = mutableListOf<FieldWrite>()
        val keepRoot = collect(bindingOf(instance), next, replacements, writes)
        val newRoot = if (keepRoot) null else owned(next) as GeneratedAccess
        val paths = when {
            writes.isEmpty() && newRoot == null -> emptySet()
            changedPath != null -> setOf(changedPath)
            newRoot != null -> setOf(root)
            else -> writes.mapTo(linkedSetOf(), FieldWrite::path)
        }
        if (paths.isEmpty() && saved == null) {
            applySnaps(anchors)
            return
        }
        store.mutateManaged(id, saved, paths) {
            if (newRoot != null) {
                val previous = instance
                attach(newRoot, root, previous, anchors)
                instance = newRoot
                invalidate(previous)
            } else {
                for (write in writes) apply(write, anchors)
                applySnaps(anchors, writes.mapTo(linkedSetOf(), FieldWrite::path))
            }
            if (paths.isNotEmpty()) snapshot = null
        }
    }

    private data class FieldWrite(val binding: LiveBinding, val index: Int, val value: Any?) {
        val path get() = binding.children[index]
    }

    private fun collect(
        binding: LiveBinding, next: GeneratedAccess, replacements: Set<SchemaPath>,
        into: MutableList<FieldWrite>,
    ): Boolean {
        val start = into.size
        for (field in binding.schema.fields) {
            val key = binding.children[field.index]
            val old = binding.source.heRead(field.index)
            val value = next.heRead(field.index)
            if (old === value) continue
            if (old is GeneratedAccess && value is GeneratedAccess && old.javaClass == value.javaClass &&
                replacements.none { it.contains(key) } && collect(bindingOf(old), value, replacements, into)
            ) continue
            if (old == value) continue
            if (!field.mutable) {
                into.subList(start, into.size).clear()
                return false
            }
            into += FieldWrite(binding, field.index, owned(value))
        }
        return true
    }

    private fun apply(write: FieldWrite, anchors: Map<SchemaPath, Any?>) {
        val (binding, index, value) = write
        val before = binding.source.heRead(index)
        val path = write.path
        if (value is GeneratedAccess) attach(value, path, before as? GeneratedAccess, anchors)
        binding.source.heWrite(index, value)
        if (before is GeneratedAccess) invalidate(before)
        binding.update(index, anchors.getOrDefault(path, before), value, path in anchors)
    }

    private fun applySnaps(anchors: Map<SchemaPath, Any?>, writes: Set<SchemaPath> = emptySet()) {
        for ((path, anchor) in anchors) {
            if (writes.any { it.contains(path) } || !path.matches(instance)) continue
            val leaf = path.field(instance)
            if (leaf == null) {
                snapTree(instance)
                continue
            }
            val (parent, field) = leaf
            val binding = bindingOf(parent)
            val value = parent.heRead(field.index)
            if (value is GeneratedAccess) snap(value, binding, field.index)
            else binding.update(field.index, anchor, value, snap = true)
        }
    }

    private fun snap(value: Any?, binding: LiveBinding, index: Int) {
        binding.update(index, value, value, snap = true)
        if (value is GeneratedAccess) snapTree(value)
    }

    private fun snapTree(value: GeneratedAccess) {
        val binding = bindingOf(value)
        for (field in binding.schema.fields) snap(value.heRead(field.index), binding, field.index)
    }

    private fun attach(
        value: GeneratedAccess, path: SchemaPath, old: GeneratedAccess? = null,
        anchors: Map<SchemaPath, Any?> = emptyMap(),
        inheritedAnchor: Any? = null, forced: Boolean = false,
    ) {
        val schema = requireNotNull(ComponentSchema.of(value))
        val before = old?.takeIf { it.javaClass == value.javaClass }
        val oldBinding = before?.let(::bindingOf)
        val forceSubtree = forced || path in anchors
        val baseline = if (forceSubtree) {
            (anchors.getOrDefault(path, inheritedAnchor) as? GeneratedAccess)?.takeIf { it.javaClass == value.javaClass }
        } else before
        val binding = LiveBinding(value, schema, path)
        value.heBind(binding)
        for (field in schema.fields) {
            val index = field.index
            val next = value.heRead(index)
            val key = binding.children[index]
            val forceField = forceSubtree || key in anchors
            val start = anchors.getOrDefault(key, baseline?.heRead(index))
            if (!forceField) oldBinding?.start(index)?.let { binding.update(index, it, next, snap = true) }
            binding.update(index, start, next, snap = forceField)
            if (next is GeneratedAccess) {
                attach(next, key, before?.heRead(index) as? GeneratedAccess, anchors, start, forceField)
            }
        }
    }

    private fun invalidate(value: GeneratedAccess) {
        val binding = bindingOf(value)
        binding.valid = false
        for (field in binding.schema.fields) {
            val child = value.heRead(field.index)
            if (child is GeneratedAccess) invalidate(child)
        }
    }

    private fun bindingOf(source: GeneratedAccess) = source.heBinding() as LiveBinding

    fun previous(path: SchemaPath): Any? {
        val value = input()
        val leaf = path.field(value) ?: return detached(sample(value, 0f))
        val (parent, field) = leaf
        return detached(bindingOf(parent).sampleField(field.index, 0f))
    }

    private fun sample(value: GeneratedAccess, alpha: Float): Any {
        val binding = bindingOf(value)
        var sampled: MutableMap<Int, Any?>? = null
        for (field in binding.schema.fields) {
            val original = value.heRead(field.index)
            val result = binding.sampleField(field.index, alpha)
            if (original !== result && original != result) {
                val updates = sampled ?: mutableMapOf<Int, Any?>().also { sampled = it }
                updates[field.index] = result
            }
        }
        val updates = sampled ?: return value
        return value.heCopy { updates.getOrDefault(it, value.heRead(it)) }
    }

    internal inner class LiveBinding(
        val source: GeneratedAccess, val schema: ComponentSchema, val path: SchemaPath,
    ) : SchemaBinding {
        val children = schema.fields.map { path.child(schema, it.index) }
        var valid = true

        override fun checkAccess() {
            validate()
            check(valid) { "Replaced component property in $id" }
        }

        fun start(index: Int): Number? = source.heValue(index).startAt(context.interpolationTick)

        fun update(index: Int, before: Any?, after: Any?, snap: Boolean) {
            val now = context.interpolationTick ?: return
            if (source.heValue(index).updateStart(now, before, after, snap)) transitionTick = now
        }

        fun sampleField(index: Int, alpha: Float): Any? = sampleCell(source.heValue(index), alpha)

        private fun sampleCell(cell: ComponentValue<*>, alpha: Float): Any? {
            val value = cell.exact
            if (value is GeneratedAccess) return sample(value, alpha)
            return cell.sample(context.interpolationTick, alpha)
        }

        override fun read(value: ComponentValue<*>): Any? {
            checkAccess()
            val exact = value.exact
            if (exact != null && exact.javaClass.isArray) return detached(exact)
            return value.sample(context.interpolationTick, context.partialTick.coerceIn(0f, 1f))
        }

        override fun write(index: Int, value: Any?, immediate: Boolean, persist: Boolean) {
            checkAccess()
            val leaf = children[index]
            if (!schema.fields[index].mutable) {
                write(leaf, value, immediate, persist)
                return
            }
            val saved = if (persist) savedReplacement(leaf, value) else null
            assign(this, index, value, saved, immediate)
        }

        override fun source(index: Int, persisted: Boolean): SourceValue<Any?> {
            checkAccess()
            val root = if (persisted) persisted() else definition()?.value
            val leaf = children[index]
            if (root == null || !leaf.matches(root)) return SourceValue.Absent
            return SourceValue.Present(detached(leaf.read(root)))
        }

        override fun previous(value: ComponentValue<*>): Any? {
            checkAccess()
            return sampleCell(value, 0f)
        }

        override fun edit(block: (Any) -> Unit, immediate: Boolean) {
            checkAccess()
            edit(path, immediate, block)
        }
    }
}

/** Writes stay private until the block succeeds, including writes through a nested reference. */
private class ComponentDraft(val value: GeneratedAccess, val root: SchemaPath) {
    val writes = mutableSetOf<SchemaPath>()
    val snaps = mutableMapOf<SchemaPath, Any?>()
    private var snap = false

    fun run(immediate: Boolean, block: (Any) -> Unit): Any {
        bind(value, root)
        edit(value, immediate, block)
        return requireNotNull(detached(value))
    }

    private fun edit(instance: Any, immediate: Boolean, block: (Any) -> Unit) {
        val previous = snap
        snap = previous || immediate
        try {
            block(instance)
        } finally {
            snap = previous
        }
    }

    private fun bind(instance: GeneratedAccess, path: SchemaPath) {
        val schema = requireNotNull(ComponentSchema.of(instance))
        instance.heBind(object : SchemaBinding {
            override fun read(value: ComponentValue<*>) = value.exact
            override fun edit(block: (Any) -> Unit, immediate: Boolean) = edit(instance, immediate, block)
            override fun write(index: Int, value: Any?, immediate: Boolean, persist: Boolean) {
                check(!persist) { "A draft property has no persisted state" }
                val key = path.child(schema, index)
                val next = detached(value)
                instance.heWrite(index, next)
                writes += key
                if (snap || immediate) {
                    snaps.keys.removeAll(key::contains)
                    snaps[key] = detached(next)
                }
                if (next is GeneratedAccess) bind(next, key)
            }
        })
        for (field in schema.fields) {
            val child = instance.heRead(field.index)
            if (child is GeneratedAccess) bind(child, path.child(schema, field.index))
        }
    }
}
