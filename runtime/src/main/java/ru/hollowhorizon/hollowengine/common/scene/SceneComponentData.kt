package ru.hollowhorizon.hollowengine.common.scene

import java.util.UUID
import kotlinx.coroutines.cancel
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.ComponentCodec
import ru.hollowhorizon.hollowengine.api.schema.SchemaValues
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scripting.nodes.ClientNodeBinding
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeReplicas
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScript
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeTypes
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec

internal fun Scene.canRun(type: ComponentType<*>, local: Boolean = false): Boolean {
    val factory = type.factory ?: return true
    if (!context.runsScripts || !factory.runsOn(context.side)) return false
    return local || context.side != LogicalSide.CLIENT || extensionOrNull<Entity>() == null
}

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

    fun typeOf(tag: CompoundTag): ComponentType<*>? =
        ResourceLocation.tryParse(tag.getString("type"))?.let(ComponentRegistry::ofOrNull)

    fun initial(type: ComponentType<*>, fields: CompoundTag = CompoundTag(), syncOnly: Boolean = false) = CompoundTag().apply {
        putString("type", type.id.toString())
        putBoolean("enabled", true)
        if (syncOnly) type.factory?.let { putString("version", it.version) }
        put("data", fields)
    }

    fun write(owner: ComponentOwner, syncOnly: Boolean = false) = CompoundTag().apply {
        for ((id, value) in owner.components) {
            if (syncOnly && owner.isLocal(id)) continue
            if (owner.isUnchangedDefault(id, value)) continue
            val item = if (syncOnly) {
                network(owner, id)
            } else encode(value, owner.componentEnabled(id), ComponentProjection.snapshot(syncOnly))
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
        if (syncOnly) owner.scene.extensionOrNull<NodeReplicas>()?.reconcile(owner, tag)
        owner.applyRemovedDefaults(removedDefaults) { id ->
            !syncOnly || !owner.isLocal(id) && owner.createDefaultComponent(id)?.data?.let(::synced) != false
        }
        // Remove stale slots first so a new ID can claim a unique component type.
        for ((id, value) in owner.components) {
            if (syncOnly && owner.isLocal(id)) continue
            if (syncOnly && !synced(value)) continue
            if (tag.contains(id.toString())) continue
            if (!owner.hasDefaultComponent(id) || syncOnly && value is NodeScript && value.binding.remoteVersion != null)
                owner.detachInternal(id, recordDefaultRemoval = false)
        }
        for (key in tag.allKeys) {
            val id = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
            if (syncOnly && owner.isLocal(id)) continue
            val item = tag.getCompound(key)
            applyEntry(owner, id, item, syncOnly)
        }
        for ((id, definition) in owner.defaultComponents.orEmpty()) {
            if ((syncOnly && owner.isLocal(id)) || id in owner.removedDefaults.orEmpty() || tag.contains(id.toString())) continue
            val default = definition.create() ?: continue
            val value = default.data
            if (syncOnly && !synced(value)) continue
            val current = owner.component(id)
            if (syncOnly && current is Component && value is Component) {
                val codec = value.schema().syncCodec
                val data = codec.save(value)
                codec.restore(current, data)
                if (owner.componentEnabled(id) != default.enabled) owner.setComponentEnabled(id, default.enabled)
                owner.componentSet.entry(id)?.let {
                    owner.scene.extensionOrNull<SceneProjection>()?.received(it, data.allKeys, structural = true)
                }
            } else if (current == null || !sameComponentConfig(current, value) || owner.componentEnabled(id) != default.enabled) {
                put(owner, id, default)
            }
        }
    }

    fun applyEntry(owner: ComponentOwner, id: UUID, tag: CompoundTag, syncOnly: Boolean) {
        if (!set(owner, id, tag, syncOnly, replace = true) && !syncOnly && owner.component(id) == null) {
            restoreUnknown(owner, id, tag)
        }
    }

    fun setClientNode(owner: ComponentOwner, id: UUID, key: ResourceLocation, data: CompoundTag, enabled: Boolean): Boolean {
        val script = NodeTypes.clientScript(key) ?: return false
        val path = script.qualified
        val binding = ClientNodeBinding(path).also { it.fields = data.copy() }
        val current = owner.component(id)
        if (current is ClientNodeBinding && current.scriptId == script) {
            current.path = path
            current.fields = binding.fields
            owner.setComponentEnabled(id, enabled)
            owner.componentSet.runtimeChanged(id)
        } else {
            if (current != null) return false
            owner.attach(binding, id, enabled)
        }
        return true
    }

    fun set(owner: ComponentOwner, id: UUID, tag: CompoundTag, syncOnly: Boolean, replace: Boolean = false): Boolean {
        if (syncOnly && owner.isLocal(id)) return false
        val key = ResourceLocation.tryParse(tag.getString("type")) ?: return false
        val type = ComponentRegistry.ofOrNull(key)
        if (owner.scene.context.side == LogicalSide.SERVER && NodeTypes.clientPath(key) != null) {
            if (syncOnly && tag.getString("version") != NodeTypes.clientVersion(key)) return false
            return setClientNode(owner, id, key, tag.getCompound("data"), tag.getBoolean("enabled"))
        }
        if (syncOnly && replace && owner.scene.context.side == LogicalSide.CLIENT && tag.contains("version"))
            owner.scene.extension(::NodeReplicas).receive(owner, id, tag)
        if (syncOnly && (tag.contains("version") || type?.factory != null) &&
            (type?.factory == null || !type.synced || tag.getString("version") != type.factory.version)) {
            HollowEngine.LOGGER.warn("Ignoring missing or incompatible local node '{}'", key)
            if (owner.scene.context.side == LogicalSide.CLIENT && owner.component(id)?.let(ComponentRegistry::typeOf)?.factory != null)
                owner.detachInternal(id, recordDefaultRemoval = false)
            return false
        }
        if (type == null) return false
        if (syncOnly && !type.synced) return false
        val data = tag.get("data") as? CompoundTag ?: return false
        val previous = owner.component(id)
        val existing = previous?.takeUnless {
            replace && it is Unresolved || syncOnly && type.factory != null &&
                (it is ComponentConfig || it is NodeScript && it.binding.remoteVersion != type.factory.version)
        }
        if (existing != null && ComponentRegistry.canonicalType(existing.componentClass.kotlin) != type.type) return false
        if (owner.scene.context is ComponentDocument || type.factory != null && (!owner.scene.context.runsScripts ||
            !syncOnly && !owner.scene.canRun(type))) {
            val config = runCatching { ComponentConfig.read(type, tag) }.getOrNull() ?: return false
            if (owner.attachmentProblem(config, local = false, replacing = id) != null) return false
            put(owner, id, Value(config, tag.getBoolean("enabled")))
            return true
        }
        val component = existing as? Component ?: if (type.factory == null) {
            type.create(owner, id)
        } else {
            if (!type.rules.acceptsOwner(owner) || ComponentHierarchy.attachmentProblem(owner, type.type.java, id) != null) return false
            runCatching { type.create(owner, id) }.onFailure {
                HollowEngine.LOGGER.error("Cannot initialize component '{}'", key, it)
            }.getOrNull() ?: return false
        }
        if (component is NodeScript && syncOnly && owner.scene.context.side == LogicalSide.CLIENT)
            component.binding.remoteVersion = type.factory?.version
        if (owner.attachmentProblem(component, false, id) != null) return false
        if (!syncOnly) owner.scene.extensionOrNull<ComponentDefaults>()?.let { defaults ->
            if (existing == null) defaults.capture(component, type)
            else if (replace) defaults.resetMissing(component, type, data)
        }
        val section = if (!syncOnly && tag.contains("state")) tag.getCompound("state") else null
        val codec = if (syncOnly && NodeTypes.clientVersion(key) == null) component.schema().syncCodec else type.codec
        if (component is ComponentValidation && owner.scene.extensionOrNull<ComponentLoad>() == null) {
            val candidate = component.cloneConfig()
            runCatching { codec.restore(candidate, data) }.onFailure { return false }
            if ((candidate as ComponentValidation).configurationProblem(owner) != null) return false
        }
        runCatching { codec.restore(component, data) }.onFailure {
            if (existing == null && component is NodeScript) component.binding.scope.cancel()
            return false
        }
        val enabled = tag.getBoolean("enabled")
        owner.scene.loadComponents {
            if (existing == null) {
                if (previous != null) owner.detach(id)
                owner.attach(component, id, enabled)
            } else if (owner.componentEnabled(id) != enabled) owner.setComponentEnabled(id, enabled)
            if (syncOnly) owner.componentSet.entry(id)?.let {
                owner.scene.extensionOrNull<SceneProjection>()?.received(it, data.allKeys, structural = true)
            }
            if (section != null) owner.scene.extensionOrNull<ComponentLoad>()?.restore(component, section)
        }
        return true
    }

    fun resolveSelf(rawTag: CompoundTag, selfRoot: SceneObject): CompoundTag {
        if (rawTag.get("data") !is CompoundTag) return rawTag
        return rawTag.copy().also { copy ->
            SceneAddressRewriter.remapSelfAddresses(copy.getCompound("data"), selfRoot.address)
        }
    }

    fun absolute(raw: CompoundTag) = raw.copy().also {
        SceneAddressRewriter.remapSelfAddresses(it, SceneAddress())
    }

    fun readSceneComponent(raw: CompoundTag, scene: Scene): Value =
        readPrefab(absolute(raw), copyPayload = false, scene = scene)

    fun readPrefabResolvingSelf(rawTag: CompoundTag, selfRoot: SceneObject): Value? {
        val tag = resolveSelf(rawTag, selfRoot)
        return runCatching {
            readPrefab(tag, copyPayload = tag === rawTag, scene = selfRoot.scene)
        }.getOrNull()
    }

    /** A caller remapping a private copy of the tag may hand that copy off to the component. */
    fun readPrefab(tag: CompoundTag, copyPayload: Boolean = true, scene: Scene? = null, side: LogicalSide? = scene?.context?.side): Value {
        val key = requireNotNull(ResourceLocation.tryParse(tag.getString("type"))) { "Invalid component type" }
        val data = requireNotNull(tag.get("data")) { "Missing data for component '$key'" }
        if (side == LogicalSide.SERVER) NodeTypes.clientScript(key)?.let { script ->
            return Value(ClientNodeBinding(script.qualified).also { it.fields = (data as CompoundTag).copy() }, tag.getBoolean("enabled"))
        }
        val type = ComponentRegistry.ofOrNull(key)
            ?: return Value(Unresolved(if (copyPayload) tag.copy() else tag), false)
        if (scene?.context is ComponentDocument || type.factory != null) return Value(ComponentConfig.read(type, tag), tag.getBoolean("enabled"))
        val payload = (if (copyPayload) data.copy() else data) as CompoundTag
        val instance = type.create(side).also {
            scene?.extensionOrNull<ComponentDefaults>()?.capture(it, type)
            type.codec.restore(it, payload)
        }
        return Value(instance, tag.getBoolean("enabled"))
    }

    fun validatePrefab(owner: ComponentOwner?, id: UUID, value: Value) {
        if (value.data !is Unresolved) {
            val rules = ComponentRules.of(value.data.componentClass)
            require(if (owner is Scene) rules.acceptsOwner(owner) else rules.acceptsType(SceneObject::class)) {
                "Component ${value.data.componentClass.simpleName} cannot be attached to this scene object"
            }
        }
        val current = owner?.component(id) ?: return
        require(typeOf(current) == typeOf(value.data)) { "Prefab component '$id' has a different type on '${owner.ownerAddress}'" }
    }

    private fun typeOf(value: Any): ResourceLocation? =
        if (value is Unresolved) ResourceLocation.tryParse(value.raw.getString("type"))
        else ComponentRegistry.typeOf(value)?.id

    fun put(owner: ComponentOwner, id: UUID, value: Value) {
        val data = value.data
        val current = owner.component(id)
        val sameType = current != null && data !is Unresolved &&
            ComponentRegistry.canonicalType(current.componentClass.kotlin) == ComponentRegistry.canonicalType(data.componentClass.kotlin)
        if (sameType) {
            if (data is ComponentConfig && current is Component) {
                data.type.codec.restore(current, data.encode(value.enabled).getCompound("data"))
            } else if (current !== data) owner.setComponent(id, data)
            if (owner.componentEnabled(id) != value.enabled) owner.setComponentEnabled(id, value.enabled)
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

    fun synced(value: Any): Boolean = value is ClientNodeBinding || ComponentRegistry.typeOf(value)?.synced == true

    /** Unresolved operations may have come from a world save or the resource editor. */
    fun forNetwork(tag: CompoundTag): CompoundTag? {
        val key = ResourceLocation.tryParse(tag.getString("type")) ?: return null
        val type = ComponentRegistry.ofOrNull(key)
        val clientVersion = NodeTypes.clientVersion(key)
        if (clientVersion != null) return initialNetwork(key, tag, clientVersion)
        if (type == null || !type.synced) return null
        val data = tag.getCompound("data")
        val filtered = CompoundTag()
        for (field in type.schema.syncedFields) {
            data.get(field.key)?.let { filtered.put(field.key, it.copy()) }
        }
        return CompoundTag().apply {
            putString("type", key.toString())
            putBoolean("enabled", tag.getBoolean("enabled"))
            type.factory?.let { putString("version", it.version) }
            put("data", filtered)
        }
    }

    private fun initialNetwork(key: ResourceLocation, tag: CompoundTag, version: String) = CompoundTag().apply {
        putString("type", key.toString())
        putString("version", version)
        putBoolean("enabled", tag.getBoolean("enabled"))
        put("data", tag.getCompound("data").copy())
    }

    fun encode(value: Any, enabled: Boolean, syncOnly: Boolean = false): CompoundTag? =
        encode(value, enabled, if (syncOnly) ComponentProjection.NETWORK else ComponentProjection.CONFIGURATION)

    fun network(
        node: ComponentOwner, id: UUID,
        projection: SceneProjection? = node.scene.extensionOrNull(),
    ): CompoundTag? {
        if (node.isLocal(id)) return null
        val entry = node.componentSet.entry(id) ?: return null
        if (projection?.includes(entry) == false) return null
        return encode(entry.data, projection?.enabled(entry) ?: entry.enabled, ComponentProjection.NETWORK, projection?.fields(entry))
    }

    fun encode(value: Any, enabled: Boolean, projection: ComponentProjection, source: SchemaValues? = null): CompoundTag? {
        val syncOnly = projection == ComponentProjection.NETWORK
        if (value is ClientNodeBinding) {
            val key = NodeTypes.key(value.scriptId)
            return CompoundTag().apply {
                putString("type", key.toString())
                putBoolean("enabled", enabled)
                put("data", value.fields.copy())
                if (syncOnly) putString("version", NodeTypes.clientVersion(key) ?: return null)
            }
        }
        if (value is ComponentConfig) return if (syncOnly) forNetwork(value.encode(enabled)) else value.encode(enabled)
        if (value is Unresolved) return if (syncOnly) null else value.raw.copy()
        val type = ComponentRegistry.ofOrNull(value::class) ?: return null
        if (syncOnly && !type.synced) return null
        val component = value as Component
        @Suppress("UNCHECKED_CAST")
        val serializer = type.codec as ComponentCodec<Any>
        val format = if (component is VfxNodeSpec) NBTFormat.omittingDefaults else NBTFormat
        return CompoundTag().apply {
            putString("type", type.id.toString())
            if (syncOnly) type.factory?.let { putString("version", it.version) }
            val data = if (syncOnly) component.schema().syncCodec.save(component, null, source, format)
                else serializer.save(component, null, source, format)
            put("data", data)
            if (projection == ComponentProjection.TRANSFER) put("state", component.saveSection())
            putBoolean("enabled", enabled)
        }
    }
}
