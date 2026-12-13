package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptComponent
import java.util.UUID

/** A world record identifies one placement. Only the resource defines its hierarchy. */
internal object SceneWorldData {
    private val keys = setOf("id", "prefab", "variant", "pose", "enabled", "state")

    fun write(root: SceneObject): CompoundTag? {
        val variant = root.worldVariant
        val source = root.sceneSource
        if (variant == null && source == null) return null
        val id = requireNotNull(root.createdId)
        val state = root.scene.extensionOrNull<SceneWorldState>()?.save(root)
        return CompoundTag().apply {
            putUUID("id", id)
            if (variant != null) putString("variant", variant.id)
            else putString("prefab", requireNotNull(source).location)
            root.localTransform.takeUnless { it.hasIdentityPose() }?.let { put("pose", SceneTreeData.writePose(it)) }
            if (!root.enabled) putBoolean("enabled", false)
            if (state != null && !state.isEmpty) put("state", state)
        }
    }

    fun validate(tag: CompoundTag) {
        val validSource = if (tag.contains("variant")) {
            !tag.contains("prefab") && SceneWorldVariant.valid(tag.getString("variant"))
        } else ScenePrefabs.parse(tag.getString("prefab")) != null
        require(tag.allKeys.all(keys::contains) && tag.hasUUID("id") && validSource) {
            "Unsupported scene placement. Expected a placement ID and prefab reference."
        }
        if (tag.contains("enabled")) require(tag.contains("enabled", Tag.TAG_BYTE.toInt()))
        if (tag.contains("pose")) require(tag.contains("pose", Tag.TAG_COMPOUND.toInt()))
        if (tag.contains("state")) {
            require(tag.contains("state", Tag.TAG_COMPOUND.toInt()))
            val state = tag.getCompound("state")
            for (key in state.allKeys) {
                val parts = key.split('/')
                require(parts.isNotEmpty() && parts.all { UUID.fromString(it).toString() == it })
                val data = state.getCompound(key)
                require(data.getString("type").isNotBlank()) { "Missing component type at $key" }
                for (field in listOf("fields", "section")) {
                    if (data.contains(field)) require(data.contains(field, Tag.TAG_COMPOUND.toInt()))
                }
            }
        }
    }

    fun apply(root: SceneObject, tag: CompoundTag) {
        validate(tag)
        val id = tag.getUUID("id")
        require(root.createdId == id) { "Saved placement $id does not match ${root.createdId}" }
        val variant = if (tag.contains("variant")) SceneWorldVariant.read(tag.getString("variant")) else null
        val pose = if (tag.contains("pose")) requireNotNull(SceneTreeData.readPose(tag.getCompound("pose"))) else null
        val state = root.scene.extension(::SceneWorldState)
        root.scene.loadComponents {
            state.load(id, tag.getCompound("state"))
            if (pose == null) root.localTransform.setIdentity() else root.localTransform.set(pose)
            root.enabled = !tag.contains("enabled") || tag.getBoolean("enabled")
            root.worldVariant = variant
            if (variant == null) root.setSceneSource(SceneSource(tag.getString("prefab")))
            else variant.mount(root)
            state.restoreExisting(root)
        }
    }

    fun duplicate(tag: CompoundTag, id: UUID) {
        validate(tag)
        tag.putUUID("id", id)
        tag.remove("state")
    }
}

/** Only attachments capable of saving data are indexed. A save never walks a model rig. */
internal class SceneWorldState {
    private val entries = linkedSetOf<ComponentEntry>()
    private val pending = mutableMapOf<UUID, CompoundTag>()
    val variants = mutableMapOf<UUID, SceneWorldVariant>()

    fun forget(id: UUID) {
        pending.remove(id)
        variants.remove(id)
    }

    fun track(entry: ComponentEntry) {
        entries.add(entry)
    }

    fun untrack(entry: ComponentEntry) {
        entries.remove(entry)
    }

    fun load(id: UUID, state: CompoundTag) {
        if (state.isEmpty) pending.remove(id) else pending[id] = state.copy()
    }

    fun unresolved(root: SceneObject): CompoundTag? = pending[root.createdId]?.copy()

    fun save(root: SceneObject): CompoundTag {
        val state = unresolved(root) ?: CompoundTag()
        val written = hashSetOf<String>()
        for (entry in entries.toList()) {
            if (!entry.store.contains(entry)) continue
            val address = address(entry) ?: continue
            if (address.first !== root) continue
            val key = address.second
            require(written.add(key)) { "Duplicate component address $key in ${root.sceneSource}" }
            val value = entry.data
            val data = CompoundTag()
            when (value) {
                is Component -> {
                    val codec = value.schema().stateCodec
                    if (codec.fields.isNotEmpty()) data.put("fields", codec.save(value))
                    val section = value.saveSection()
                    if (!section.isEmpty) data.put("section", section.copy())
                }
                is NodeScriptComponent -> {
                    val script = SceneComponentData.scriptSnapshot(entry.owner, entry.id, value)
                    val section = script.state
                    if (section.allKeys.any { section.get(it) !is CompoundTag || !section.getCompound(it).isEmpty }) {
                        data.put("section", section.copy())
                    }
                    if (!data.isEmpty) data.putString("script", script.path)
                }
                else -> continue
            }
            if (data.isEmpty) continue
            data.putString("type", requireNotNull(ComponentDescriptorRegistry.idFor(value::class)).toString())
            state.put(key, data)
        }
        return state
    }

    fun restoreExisting(root: SceneObject) {
        if (root.createdId !in pending) return
        val batch = root.scene.extensionOrNull<ComponentLoad>() ?: return
        for (entry in entries.toList()) {
            if (!entry.waitingForLoad) restore(entry, batch)
        }
    }

    fun restore(entry: ComponentEntry, batch: ComponentLoad) {
        if (pending.isEmpty() || entry !in entries) return
        val (root, key) = address(entry) ?: return
        val state = pending[root.createdId] ?: return
        if (!state.contains(key)) return
        val data = state.getCompound(key)
        val value = entry.data
        if (ComponentDescriptorRegistry.idFor(value::class)?.toString() != data.getString("type") ||
            value is NodeScriptComponent && value.path != data.getString("script")) {
            HollowEngine.LOGGER.warn("Ignoring incompatible component state at {} in {}", key, root.sceneSource)
        } else when (value) {
            is Component -> {
                if (data.contains("fields")) value.schema().stateCodec.restore(value, data.getCompound("fields"))
                if (data.contains("section")) batch.restore(value, data.getCompound("section"))
            }
            is NodeScriptComponent -> entry.owner.setComponent(entry.id, value.copy(state = data.getCompound("section")))
        }
        state.remove(key)
        if (state.isEmpty) pending.remove(root.createdId)
    }

    fun resolve(root: SceneObject, id: UUID, address: String): SceneObject? =
        entries.firstNotNullOfOrNull { entry ->
            if (entry.id != id) return@firstNotNullOfOrNull null
            val node = entry.owner as SceneObject
            node.takeIf { it.componentAddress(id) == (root to address) }
        }

    private fun address(entry: ComponentEntry): Pair<SceneObject, String>? {
        val node = entry.owner as SceneObject
        val address = node.componentAddress(entry.id) ?: return null
        val root = address.first
        val variant = root.worldVariant
        var current = node
        while (current !== root) {
            val id = current.createdId
            if (id != null && (variant == null || id !in variant.nodes)) return null
            current = current.physicalParent ?: return null
        }
        if (node.defaultComponentEntry(entry.id) == null) {
            val doc = variant?.document ?: return null
            if (doc.ops.none { it is PrefabOp.SetComponent && it.id == entry.id && root.resolveRelative(it.path) === node }) return null
        }
        return address
    }
}

/** Each nested mount opens its own ID space. Grouping nodes and names do not affect the address. */
internal fun SceneObject.componentAddress(id: UUID): Pair<SceneObject, String>? {
    val path = ArrayDeque<UUID>()
    path.addFirst(id)
    var current = this
    while (true) {
        val parent = current.physicalParent?.takeUnless { it.isSynthetic } ?: break
        if (current === this || current.sceneSource != null) path.addFirst(current.authoredId ?: current.createdId ?: return null)
        current = parent
    }
    return current to path.joinToString("/")
}
