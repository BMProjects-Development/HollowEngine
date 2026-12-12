package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.schema.*

/** Binds a schema tree to its entry. Only the entry owns the root and its publication. */
internal class ComponentBinding(
    val entry: ComponentEntry,
    initial: GeneratedAccess,
    private val runtimeOwned: Boolean = false,
) {
    val owner = entry.owner
    val id get() = entry.id
    private val store get() = entry.store
    private val root = SchemaPath()
    private val liveComponent = initial.takeIf { it is Component }
    internal val isLive get() = liveComponent != null
    private val instance get() = liveComponent ?: entry.live
    private var immediateWrites = false
    private var editing = false
    private var transitionTick: Int? = null
    private val context get() = owner.scene.context

    init {
        attach(initial, root)
    }

    /** Runtime nodes keep their fields through asynchronous stop handlers, then release the whole binding. */
    private fun validateOwner() {
        if (!runtimeOwned) entry.validate()
    }

    private fun checkWritable() {
        validateOwner()
        checkNotEditing()
    }

    private fun checkNotEditing() {
        check(!editing) { "Use the draft inside edit for component $id" }
    }

    fun input(): GeneratedAccess {
        entry.validate()
        return instance
    }

    fun definition(): DefaultComponent? {
        entry.validate()
        return (owner as? SceneObject)?.defaultComponentEntry(id)
    }

    fun persisted(): Any? {
        entry.validate()
        return savedInput()
    }

    private fun savedInput(): Any? {
        if (owner is SceneObject && !owner.isPersistent) return null
        return if (entry.persistent) entry.saved else null
    }

    fun enabled(): Boolean {
        entry.validate()
        return entry.inputEnabled
    }

    fun enable(value: Boolean, persist: Boolean) {
        checkWritable()
        if (persist) check(savedInput() != null) { "Temporary component $id" }
        store.setEnabled(entry, value, persist, keepOutput = true)
    }

    fun visualInput(): Any {
        val value = instance
        if (transitionTick == null || transitionTick != context.interpolationTick) return value
        val alpha = context.partialTick.coerceIn(0f, 1f)
        if (alpha >= 1f) return value
        return sample(value, alpha) as GeneratedAccess
    }

    fun write(path: SchemaPath, value: Any?, immediate: Boolean = false, persist: Boolean = false) {
        checkWritable()
        writePath(path, value, immediate, persist)
    }

    private fun writePath(path: SchemaPath, value: Any?, immediate: Boolean, persist: Boolean) {
        if (instance is Component) {
            check(!persist) { "World state is selected by @Persistent" }
            path.field(instance)?.let { (parent, field) ->
                bindingOf(parent).write(field.index, value, immediate, false)
                return
            }
        }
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
        path.replace(checkNotNull(savedInput()) { "Temporary component $id" }, detached(value))

    private fun isolate(value: Any?): Any? =
        if (instance is Component && (value is Collection<*> || value is Map<*, *>)) value else owned(value)

    private fun assign(binding: LiveBinding, index: Int, value: Any?, saved: Any?, immediate: Boolean) {
        val before = binding.source.heRead(index)
        val changed = before != value
        val replacement = if (changed) isolate(value) else before
        val path = binding.children[index]
        if (!changed && saved == null) {
            if (immediate) snap(before, binding, index)
            return
        }
        store.mutateBound(this, saved, path.change(), changed) {
            if (changed) {
                val write = FieldWrite(binding, index, replacement)
                apply(write, if (immediate) mapOf(path to replacement) else emptyMap())
            } else if (immediate) snap(before, binding, index)
        }
    }

    fun edit(path: SchemaPath, immediate: Boolean, block: (Any) -> Unit) {
        checkWritable()
        val before = instance
        if (before is Component) {
            val target = path.read(before) as GeneratedAccess
            if (!immediate || immediateWrites) return block(target)
            immediateWrites = true
            try {
                block(target)
            } finally {
                immediateWrites = false
            }
            return
        }
        val draft = ComponentDraft(SnapshotMode.DETACHED.node(path.read(before) as GeneratedAccess), path)
        editing = true
        val result = try {
            draft.run(immediate, block)
        } finally {
            editing = false
        }
        entry.validate()
        check(instance === before) { "Component $id was replaced during edit" }
        replace(path.replace(before, result) as GeneratedAccess, null, draft.writes, draft.snaps)
    }

    fun replaceInput(next: GeneratedAccess, saved: Any?) {
        checkNotEditing()
        replace(next, saved)
    }

    private fun replace(
        next: GeneratedAccess, saved: Any?, replacements: Set<SchemaPath> = emptySet(),
        anchors: Map<SchemaPath, Any?> = emptyMap(),
        changedPath: SchemaPath? = null,
    ) {
        val writes = mutableListOf<FieldWrite>()
        val keepRoot = collect(bindingOf(instance), next, replacements, writes)
        val newRoot = if (keepRoot) null else SnapshotMode.OWNED.node(next)
        val changed = newRoot != null || writes.isNotEmpty()
        if (!changed && saved == null) {
            applySnaps(anchors)
            return
        }
        val paths = buildSet { writes.mapTo(this, FieldWrite::path) }
        val change = when {
            changedPath != null -> changedPath.change()
            paths.isEmpty() -> ComponentChange.Replaced
            else -> ComponentChange.Properties(paths)
        }
        store.mutateBound(this, saved, change, changed) {
            if (newRoot != null) {
                val previous = instance
                attach(newRoot, root, previous, anchors)
                entry.replaceInput(newRoot)
                invalidate(previous)
            } else {
                for (write in writes) apply(write, anchors)
                applySnaps(anchors, paths)
            }
        }
    }

    private fun SchemaPath.change() = if (isRoot) ComponentChange.Replaced else ComponentChange.Properties(setOf(this))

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
            if (old is GeneratedAccess && value is GeneratedAccess && old.javaClass == value.javaClass && replacements.none {
                    it.contains(
                        key
                    )
                } && collect(bindingOf(old), value, replacements, into)) continue
            if (old == value) continue
            if (!field.mutable && instance !is Component) {
                into.subList(start, into.size).clear()
                return false
            }
            into += FieldWrite(binding, field.index, isolate(value))
        }
        return true
    }

    private fun apply(write: FieldWrite, anchors: Map<SchemaPath, Any?>) {
        val (binding, index, value) = write
        val before = binding.source.heRead(index)
        val path = write.path
        if (value is GeneratedAccess) attach(value, path, before as? GeneratedAccess, anchors)
        binding.source.heValue(index).assignExact(binding.manage(index, value))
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
            (anchors.getOrDefault(
                path,
                inheritedAnchor
            ) as? GeneratedAccess)?.takeIf { it.javaClass == value.javaClass }
        } else before
        val binding = LiveBinding(value, schema, path)
        value.heBind(binding)
        for (field in schema.fields) {
            val index = field.index
            val cell = value.heValue(index)
            val initial = cell.exact
            val next = if (value is Component && initial is GeneratedData) owned(initial)
                else binding.manage(index, initial)
            cell.assignExact(next)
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

    fun release() = invalidate(instance)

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
        if (value !is GeneratedData) return value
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

    private inner class LiveBinding(
        val source: GeneratedAccess, val schema: ComponentSchema, val path: SchemaPath,
    ) : SchemaBinding {
        val children = schema.fields.map { path.child(schema, it.index) }
        var valid = true

        override fun checkAccess() {
            validateOwner()
            checkValid()
        }

        private fun checkValid() {
            check(valid) { "Replaced component property in $id" }
        }

        fun manage(index: Int, value: Any?): Any? {
            if (instance !is Component || (value !is Collection<*> && value !is Map<*, *>)) return value
            val cell = source.heValue(index)
            lateinit var container: Any
            val owner = CollectionOwner(
                validate = {
                    checkAccess()
                    check(cell.exact === container) { "Replaced collection" }
                },
                changed = { store.publishFields(entry, children[index].change()) },
            )
            container = checkNotNull(owner.own(value))
            return container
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
            checkWritable()
            checkValid()
            val leaf = children[index]
            if (instance is Component) {
                check(!persist) { "World state is selected by @Persistent" }
                assign(this, index, value, null, immediate || immediateWrites)
                return
            }
            if (!schema.fields[index].mutable) {
                writePath(leaf, value, immediate, persist)
                return
            }
            val saved = if (persist) savedReplacement(leaf, value) else null
            assign(this, index, value, saved, immediate)
        }

        override fun source(index: Int, persisted: Boolean): SourceValue<Any?> {
            checkValid()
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
            checkValid()
            edit(path, immediate, block)
        }
    }
}
