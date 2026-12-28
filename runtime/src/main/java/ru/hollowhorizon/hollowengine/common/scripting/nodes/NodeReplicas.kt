package ru.hollowhorizon.hollowengine.common.scripting.nodes

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.scene.*
import java.util.UUID

/** Client-only. Retain the latest authoritative fields across a local resource reload. */
internal class NodeReplicas {
    private val entries = mutableMapOf<SceneComponentRef<ComponentOwner>, CompoundTag>()

    fun receive(owner: ComponentOwner, id: UUID, tag: CompoundTag) {
        entries[SceneComponentRef(owner, id)] = tag.copy()
    }

    fun remove(owner: ComponentOwner, id: UUID) {
        entries.remove(SceneComponentRef(owner, id))
    }

    fun reconcile(owner: ComponentOwner, incoming: CompoundTag) {
        entries.keys.removeAll { it.owner.isRemoved || it.owner === owner && !incoming.contains(it.id.toString()) }
    }

    fun update(owner: ComponentOwner, id: UUID, type: String, version: String, fields: CompoundTag) {
        val tag = entries[SceneComponentRef(owner, id)] ?: return
        if (tag.getString("type") != type || tag.getString("version") != version) return
        val data = tag.getCompound("data")
        for (key in fields.allKeys) data.put(key, fields.get(key)!!.copy())
    }

    fun restore(scene: Scene) {
        entries.keys.removeAll { it.owner.isRemoved }
        scene.loadComponents {
            for ((ref, tag) in entries.toMap()) {
                val (owner, id) = ref
                if (owner.isRemoved || owner.isLocal(id)) continue
                val factory = SceneComponentData.typeOf(tag)?.factory ?: continue
                if (factory.version != tag.getString("version")) continue
                val current = owner.component(id) as? NodeScript
                if (current?.binding?.remoteVersion == factory.version) continue
                SceneComponentData.set(owner, id, tag, syncOnly = true, replace = true)
            }
        }
    }
}
