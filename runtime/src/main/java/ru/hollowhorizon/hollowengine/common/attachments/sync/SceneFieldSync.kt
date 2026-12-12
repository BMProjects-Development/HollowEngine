@file:UseSerializers(ForUuid::class, ForCompoundNBT::class)

package ru.hollowhorizon.hollowengine.common.attachments.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NODE_SCRIPT_ID
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptComponent
import ru.hollowhorizon.hollowengine.common.scripting.nodes.ServerNodeScriptRuntime
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID

@Serializable
data class SceneFieldDelta(
    val target: SceneAddress,
    val id: UUID,
    val type: String,
    val fields: CompoundTag,
)

/** A tree replaces the previous baseline. Subsequent batches contain only changed public fields. */
@Serializable
data class SceneSyncUpdate(val tree: CompoundTag? = null, val fields: List<SceneFieldDelta> = emptyList()) {
    internal fun applyFields(root: SceneObject) {
        if (tree != null) root.scene.extensionOrNull<ScriptFields>()?.values?.clear()
        for (delta in fields) {
            if (delta.target.isExternal) continue
            val node = root.scene.resolve(delta.target) ?: continue
            if (delta.type == NODE_SCRIPT_ID) {
                val values = root.scene.extension(::ScriptFields).values
                val target = values.getOrPut(SceneComponentRef(node, delta.id)) { CompoundTag() }
                for (key in delta.fields.allKeys) target.put(key, delta.fields.get(key)!!.copy())
                continue
            }
            val component = node.component(delta.id) as? Component ?: continue
            if (ComponentDescriptorRegistry.idFor(component::class)?.toString() != delta.type) continue
            component.schema().syncCodec.restore(component, delta.fields, immediate = tree != null)
        }
    }
}

private class ScriptFields {
    val values = mutableMapOf<SceneComponentRef, CompoundTag>()
}

/** Public fields of a server script. The script and its save sections stay on the server. */
fun SceneObject.syncedScriptFields(id: UUID): CompoundTag? =
    scene.extensionOrNull<ScriptFields>()?.values?.get(SceneComponentRef(this, id))?.copy()

/** Confined to the owning server scene. Structural changes supersede pending field writes. */
internal class SceneFieldSync {
    private var structural = false
    private val dirty = linkedMapOf<SceneComponentRef, MutableSet<String>>()
    private val scripts = mutableSetOf<SceneComponentRef>()
    val pending get() = structural || dirty.isNotEmpty()

    fun record(event: SceneChangedEvent): Boolean {
        if (!event.persistent) return false
        val node = event.owner as? SceneObject ?: return false
        if (!node.isPersistent) return false
        if (event is SceneChangedEvent.Component) {
            val ref = SceneComponentRef(node, event.id)
            val value = node.component(event.id)
            val change = event.change
            if (change == ComponentChange.Removed) scripts.remove(ref)
            if (value is NodeScriptComponent && change !is ComponentChange.Properties) {
                if (node.script(event.id) == null) scripts.remove(ref) else scripts.add(ref)
            }
            if (change is ComponentChange.Properties && (value is Component || value is NodeScriptComponent)) {
                var selected = false
                for (path in change.paths) {
                    val field = path.rootField ?: continue
                    if (!field.synced) continue
                    selected = true
                    if (!structural) dirty.getOrPut(ref) { linkedSetOf() }.add(field.key)
                }
                return selected
            }
        }
        structural = true
        dirty.clear()
        return true
    }

    private fun SceneObject.script(id: UUID) = (componentLifecycle(id) as? ServerNodeScriptRuntime)?.component

    private fun encode(ref: SceneComponentRef, keys: Set<String>?): SceneFieldDelta? {
        val owner = ref.owner as SceneObject
        if (owner.isRemoved) return null
        val value = owner.component(ref.id) ?: return null
        val component = value as? Component ?: owner.script(ref.id) ?: return null
        val type = ComponentDescriptorRegistry.idFor(value::class) ?: return null
        val codec = component.schema().syncCodec
        if (codec.fields.isEmpty()) return null
        val data = if (keys == null) codec.save(component) else codec.save(component, keys)
        return SceneFieldDelta(owner.address, ref.id, type.toString(), data)
    }

    fun baseline(root: SceneObject): SceneSyncUpdate {
        scripts.removeAll { it.owner.isRemoved }
        return SceneSyncUpdate(
            SceneTreeData.writeNode(root, syncOnly = true),
            scripts.mapNotNull { encode(it, null) },
        )
    }

    fun drain(root: SceneObject): SceneSyncUpdate? {
        if (!pending) return null
        val update = if (structural) baseline(root) else SceneSyncUpdate(
            fields = dirty.mapNotNull { (ref, keys) -> encode(ref, keys) }
        )
        structural = false
        dirty.clear()
        return update
    }
}
