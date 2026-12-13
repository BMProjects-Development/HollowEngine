package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.KSerializer
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.api.schema.ComponentCodec
import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptComponent
import ru.hollowhorizon.hollowengine.common.scripting.nodes.ServerNodeScriptRuntime
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import java.util.UUID

internal enum class ComponentProjection {
    CONFIGURATION, NETWORK, RELOAD, TRANSFER;

    companion object {
        fun snapshot(syncOnly: Boolean) = if (syncOnly) NETWORK else TRANSFER
    }
}

/** The saved and tracked form of an owner's components. */
internal object SceneComponentData {
    private data class Unresolved(val raw: CompoundTag)

    fun isUnknown(value: Any): Boolean = value is Unresolved

    fun unknownTypeId(value: Any): String? =
        (value as? Unresolved)?.raw?.getString("type")?.ifBlank { "<unknown>" }

    fun unknownRawTag(value: Any): CompoundTag? = (value as? Unresolved)?.raw?.copy()

    data class Value(val data: Any, val enabled: Boolean)

    fun scriptSnapshot(owner: ComponentOwner, id: UUID, value: NodeScriptComponent): NodeScriptComponent =
        (owner.componentLifecycle(id) as? ServerNodeScriptRuntime)?.snapshot() ?: value

    fun write(owner: ComponentOwner, syncOnly: Boolean = false) = CompoundTag().apply {
        for ((id, value) in owner.persistedComponents()) {
            val persisted = if (!syncOnly && value is NodeScriptComponent) scriptSnapshot(owner, id, value) else value
            if (persisted !is Component && owner is SceneObject && owner.isUnchangedDefault(id, persisted)) continue
            val enabled = owner.persistedComponentEnabled(id)
            val item = if (!syncOnly && persisted is Component) {
                val type = ComponentDescriptorRegistry.idFor(persisted::class) ?: continue
                CompoundTag().apply {
                    putString("type", type.toString())
                    putBoolean("enabled", enabled)
                    put("data", persisted.schema().stateCodec.save(persisted))
                    put("state", persisted.saveSection())
                }
            } else encode(persisted, enabled, ComponentProjection.snapshot(syncOnly))
            if (item != null) put(id.toString(), item)
        }
    }

    fun restoreUnknown(owner: ComponentOwner, id: UUID, raw: CompoundTag) {
        val unresolved = Unresolved(raw.copy())
        when (owner) {
            is Scene -> owner.restoreUnknown(unresolved, id)
            is SceneObject -> owner.restoreUnknown(unresolved, id)
        }
    }

    fun apply(
        owner: ComponentOwner,
        tag: CompoundTag,
        syncOnly: Boolean,
        removedDefaults: Set<UUID> = emptySet(),
    ) = owner.scene.loadComponents {
        if (owner is SceneObject) {
            owner.applyRemovedDefaults(removedDefaults) { id ->
                !syncOnly || owner.defaultComponents?.get(id)?.value?.let(::synced) != false
            }
        }
        for (key in tag.allKeys) {
            val id = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
            val item = tag.getCompound(key)
            if (!set(owner, id, item, syncOnly, replace = true) && !syncOnly && owner.component(id) == null) {
                restoreUnknown(owner, id, item)
            }
        }
        if (owner is SceneObject) {
            val removed = owner.removedDefaults.orEmpty()
            for ((id, defaultEntry) in owner.defaultComponents.orEmpty()) {
                if (id !in removed && !tag.contains(id.toString()) && (!syncOnly || synced(defaultEntry.value))) {
                    put(owner, id, Value(defaultEntry.value, defaultEntry.enabled))
                }
            }
        }
        for ((id, value) in owner.persistedComponents()) {
            if (!tag.contains(id.toString()) && (!syncOnly || synced(value)) &&
                (owner !is SceneObject || !owner.isUnchangedDefault(id, value))
            ) {
                if (owner is SceneObject) owner.detachInternal(id, recordDefaultRemoval = false)
                else owner.detach(id)
            }
        }
    }

    fun set(owner: ComponentOwner, id: UUID, tag: CompoundTag, syncOnly: Boolean, replace: Boolean = false): Boolean {
        val key = ResourceLocation.tryParse(tag.getString("type")) ?: return false
        val type = ComponentDescriptorRegistry.descriptorOrNull(key) ?: return false
        if (syncOnly && type.syncPolicy != ComponentSyncPolicy.SYNC) return false
        val data = tag.get("data") ?: return false
        if (type.serializer is ComponentCodec<*>) {
            if (data !is CompoundTag) return false
            val previous = owner.component(id)
            val existing = previous?.takeUnless { replace && it is Unresolved }
            if (existing != null && existing::class != type.value) return false
            val component = (existing ?: type.create()) as Component
            if (!owner.accepts(component)) return false
            val schema = component.schema()
            val section = if (!syncOnly && tag.contains("state")) tag.getCompound("state") else null
            val codec = if (syncOnly) schema.syncCodec else type.serializer
            codec.restore(component, data)
            val enabled = tag.getBoolean("enabled")
            owner.scene.loadComponents {
                if (existing == null) {
                    if (previous != null) owner.detach(id)
                    owner.attach(component, id, enabled)
                } else if (owner.componentEnabled(id) != enabled) owner.setComponentEnabled(id, enabled)
                if (section != null) owner.scene.extensionOrNull<ComponentLoad>()?.restore(component, section)
            }
            return true
        }
        val value = runCatching { NBTFormat.deserialize(type.serializer, data) }.getOrNull() ?: return false
        if (!owner.accepts(value)) return false
        val current = owner.persistedComponent(id)
        if (current == null && ComponentRules.of(value.javaClass).isUnique &&
            owner.components.values.any { it::class == value::class }
        ) {
            return false
        }
        if (syncOnly && current != null && !synced(current)) return false
        val enabled = tag.getBoolean("enabled")
        if (!replace && current != null && current::class != value::class) return false
        put(owner, id, Value(value, enabled))
        return true
    }

    /** A caller remapping a private copy of the tag may hand that copy off to the component. */
    fun readPrefab(tag: CompoundTag, copyPayload: Boolean = true): Value {
        val key = requireNotNull(ResourceLocation.tryParse(tag.getString("type"))) { "Invalid component type" }
        val data = requireNotNull(tag.get("data")) { "Missing data for component '$key'" }
        val type = ComponentDescriptorRegistry.descriptorOrNull(key)
            ?: return Value(Unresolved(if (copyPayload) tag.copy() else tag), false)
        val payload = if (copyPayload) data.copy() else data
        return Value(NBTFormat.deserialize(type.serializer, payload), tag.getBoolean("enabled"))
    }

    fun validatePrefab(owner: SceneObject?, id: UUID, value: Value) {
        if (value.data !is Unresolved) {
            require(ComponentRules.of(value.data.javaClass).acceptsPrefabOwner(owner)) {
                "Component ${value.data::class.simpleName} cannot be attached to this scene object"
            }
        }
        val current = owner?.persistedComponent(id) ?: return
        require(typeOf(current) == typeOf(value.data)) { "Prefab component '$id' has a different type on '${owner.name}'" }
    }

    private fun typeOf(value: Any): ResourceLocation? =
        if (value is Unresolved) ResourceLocation.tryParse(value.raw.getString("type"))
        else ComponentDescriptorRegistry.idFor(value::class)

    fun put(owner: ComponentOwner, id: UUID, value: Value) {
        val data = value.data
        val current = owner.persistedComponent(id)
        if (current != null && current::class == data::class && data !is Unresolved) {
            if (current != data) owner.setComponent(id, data)
            if (owner.persistedComponentEnabled(id) != value.enabled) owner.setComponentEnabled(id, value.enabled)
        } else {
            if (current == data && data is Unresolved) return
            if (current != null) owner.detach(id)
            if (data is Unresolved) {
                when (owner) {
                    is Scene -> owner.restoreUnknown(data, id)
                    is SceneObject -> owner.restoreUnknown(data, id)
                }
            } else owner.attach(data, id, value.enabled)
        }
    }

    fun synced(value: Any): Boolean =
        ComponentDescriptorRegistry.descriptorOrNull(value::class)?.syncPolicy == ComponentSyncPolicy.SYNC

    /** Unresolved operations may have come from a world save or the resource editor. */
    fun forNetwork(tag: CompoundTag): CompoundTag? {
        val key = ResourceLocation.tryParse(tag.getString("type")) ?: return null
        val type = ComponentDescriptorRegistry.descriptorOrNull(key) ?: return null
        if (type.syncPolicy != ComponentSyncPolicy.SYNC) return null
        if (type.serializer !is ComponentCodec<*>) return tag
        val data = tag.getCompound("data")
        val filtered = CompoundTag()
        for (field in ComponentSchema.forClass(type.value.java).synced) {
            data.get(field.key)?.let { filtered.put(field.key, it.copy()) }
        }
        return CompoundTag().apply {
            putString("type", key.toString())
            putBoolean("enabled", tag.getBoolean("enabled"))
            put("data", filtered)
        }
    }

    fun encode(value: Any, enabled: Boolean, syncOnly: Boolean = false): CompoundTag? =
        encode(value, enabled, if (syncOnly) ComponentProjection.NETWORK else ComponentProjection.CONFIGURATION)

    fun encode(value: Any, enabled: Boolean, projection: ComponentProjection): CompoundTag? {
        val syncOnly = projection == ComponentProjection.NETWORK
        if (value is Unresolved) return if (syncOnly) null else value.raw.copy()
        val type = ComponentDescriptorRegistry.descriptorOrNull(value::class) ?: return null
        if (syncOnly && type.syncPolicy != ComponentSyncPolicy.SYNC) return null
        val payload = if (projection == ComponentProjection.CONFIGURATION && value is NodeScriptComponent) {
            NodeScriptComponent(value.path)
        } else value
        @Suppress("UNCHECKED_CAST")
        val serializer = type.serializer as KSerializer<Any>
        val format = if (value is VfxNodeSpec) {
            NBTFormat.omittingDefaults
        } else NBTFormat
        return CompoundTag().apply {
            putString("type", type.id.toString())
            val data = if (syncOnly && value is Component) value.schema().syncCodec.save(value)
                else format.serialize(serializer, payload)
            put("data", data)
            if (value is Component && projection == ComponentProjection.TRANSFER) put("state", value.saveSection())
            putBoolean("enabled", enabled)
        }
    }
}
