package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.api.schema.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngineOrNull

/** Players sharing a target release its original value only after the last influence ends. */
internal class AnimationRestState : SceneProjection {
    class Values<K, T>(private val read: (K) -> T, private val restore: (K, T) -> Unit) {
        private class Slot<T>(var value: T, var users: Int = 0)
        private val values = mutableMapOf<K, Slot<T>>()

        operator fun get(key: K): T? = values[key]?.value
        fun retain(key: K) { values.getOrPut(key) { Slot(read(key)) }.users++ }
        fun refresh(key: K) { values[key]?.let { it.value = read(key) } }

        fun release(key: K) {
            val slot = values.getValue(key)
            if (--slot.users > 0) return
            values.remove(key)
            restore(key, slot.value)
        }
    }

    val attached = mutableSetOf<ComponentEntry>()
    val switches = Values<SceneObject, Boolean>({ it.enabled }) { node, initial ->
        if (!node.isRemoved && !node.scene.isClosed) node.enabled = initial
    }
    val components = Values<ComponentEntry, Boolean>({ it.enabled }) { entry, saved ->
        if (entry.attached()) entry.store.setEnabled(entry.id, saved, entry.replicateRestore)
    }

    private class Original(var value: Any?) {
        val paths = mutableMapOf<String, Int>()

        fun project(current: Any?, selected: Collection<String> = paths.keys): Any? {
            val initial = value
            if ("" in selected || initial == null || current == null) return initial
            return ComponentFields.restoreNested(initial, current, selected)
        }
    }

    private val originals = mutableMapOf<ComponentEntry, MutableMap<Int, Original>>()

    override fun includes(entry: ComponentEntry) = entry !in attached
    override fun enabled(node: SceneObject) = switches[node] ?: node.enabled
    override fun enabled(entry: ComponentEntry) = components[entry] ?: entry.enabled

    override fun projects(entry: ComponentEntry, index: Int) = originals[entry]?.containsKey(index) == true

    override fun fields(entry: ComponentEntry): SchemaValues? {
        val fields = originals[entry] ?: return null
        val access = entry.data as GeneratedAccess
        return SchemaValues { index ->
            val saved = fields[index]
            val current = access.heRead(index)
            if (saved == null) current else saved.project(current)
        }
    }

    override fun received(node: SceneObject) {
        switches.refresh(node)
    }

    override fun authored(entry: ComponentEntry, path: SchemaPath, before: Any?, after: Any?) {
        val index = path.rootField?.index ?: return
        val saved = originals[entry]?.get(index) ?: return
        val drivers = entry.owner.scene.poseEngineOrNull?.propertyDrivers ?: return
        val driven = saved.paths.filter { (name, users) ->
            drivers.channels(Field(entry, index, name)).countOneBits() == users
        }.keys
        if (driven.isEmpty()) return
        val access = entry.data as GeneratedAccess
        val initial = access.heCopyField(index, saved.value)
        val next = ComponentFields.rebase(initial, path.keys.drop(1), before, after, driven)
        saved.value = access.heCopyField(index, saved.project(next, saved.paths.keys - driven))
    }

    override fun received(entry: ComponentEntry, keys: Set<String>, structural: Boolean) {
        if (structural) components.refresh(entry)
        val fields = originals[entry] ?: return
        val access = entry.data as GeneratedAccess
        val schema = checkNotNull(ComponentSchema.of(access))
        for (key in keys) {
            val index = schema[key]?.index ?: continue
            fields[index]?.let { it.value = access.heCopyField(index, access.heRead(index)) }
        }
    }

    data class Field(val entry: ComponentEntry, val index: Int, val path: String = "")

    fun retain(field: Field) {
        val (entry, index) = field
        val fields = originals.getOrPut(entry) { mutableMapOf() }
        val original = fields.getOrPut(index) {
            val access = entry.data as GeneratedAccess
            Original(access.heCopyField(index, access.heRead(index)))
        }
        original.paths.merge(field.path, 1, Int::plus)
    }

    fun initial(field: Field): Any? = originals[field.entry]?.get(field.index)?.value

    fun release(field: Field) {
        val (entry, index) = field
        val fields = originals.getValue(entry)
        val slot = fields.getValue(index)
        val count = slot.paths.getValue(field.path)
        if (count > 1) {
            slot.paths[field.path] = count - 1
            if (entry.attached()) entry.owner.scene.poseEngineOrNull?.propertyDrivers
                ?.restoreIfOnlyDrivers(field, count - 1, slot.value)
            return
        }
        slot.paths.remove(field.path)
        if (slot.paths.isEmpty()) fields.remove(index)
        if (fields.isEmpty()) originals.remove(entry)
        if (!entry.attached() || "" in slot.paths) return
        val access = entry.data as GeneratedAccess
        val current = access.heRead(index)
        val restored = slot.project(current, listOf(field.path))
        if (entry.replicateRestore) access.heAssign(index, restored) else access.setLocal(index, restored)
    }
}

private fun ComponentEntry.attached() = !owner.isRemoved && !owner.scene.isClosed && store.contains(this)
private val ComponentEntry.replicateRestore get() = owner.scene.context.side == LogicalSide.SERVER
internal val Scene.animationRest get() = extension(::AnimationRestState)
