package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.schema
import java.util.IdentityHashMap
import java.util.UUID

/** A world record identifies one placement. Only the resource defines its hierarchy. */
internal object SceneWorldData {
    private val keys = setOf("prefab", "variant", "pose", "enabled", "state")

    fun write(root: SceneObject): CompoundTag? {
        val variant = root.worldVariant
        val source = root.sceneSource
        if (variant == null && source == null) return null
        val state = root.scene.extensionOrNull<SceneWorldState>()?.save(root)
        return CompoundTag().apply {
            if (variant != null) putString("variant", variant.id)
            else putString("prefab", requireNotNull(source).location)
            root.localTransform.takeUnless { it.hasIdentityPose() }?.let { put("pose", SceneTransformSerializer.writePose(it)) }
            if (!root.enabled) putBoolean("enabled", false)
            if (state != null && !state.isEmpty) put("state", state)
        }
    }

    fun validate(tag: CompoundTag) {
        val validSource = if (tag.contains("variant")) {
            !tag.contains("prefab") && SceneWorldVariant.valid(tag.getString("variant"))
        } else ScenePrefabs.parse(tag.getString("prefab")) != null
        require(tag.allKeys.all(keys::contains) && validSource) {
            "Unsupported scene placement. Expected a prefab or variant reference."
        }
        if (tag.contains("enabled")) require(tag.contains("enabled", Tag.TAG_BYTE.toInt()))
        if (tag.contains("pose")) require(tag.contains("pose", Tag.TAG_COMPOUND.toInt()))
        if (tag.contains("state")) {
            require(tag.contains("state", Tag.TAG_COMPOUND.toInt()))
            val state = tag.getCompound("state")
            for (key in state.allKeys) {
                val sep = key.lastIndexOf('#')
                require(sep >= 0) { "Invalid component state key '$key'" }
                val compId = key.substring(sep + 1)
                require(UUID.fromString(compId).toString() == compId) { "Invalid component ID in state key '$key'" }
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
        val variant = if (tag.contains("variant")) SceneWorldVariant.read(tag.getString("variant")) else null
        val pose = if (tag.contains("pose")) requireNotNull(SceneTransformSerializer.readPose(tag.getCompound("pose"))) else null
        val state = root.scene.extension(::SceneWorldState)
        root.scene.loadComponents {
            state.load(root, tag.getCompound("state"))
            if (pose == null) root.localTransform.setIdentity() else root.localTransform.set(pose)
            root.enabled = !tag.contains("enabled") || tag.getBoolean("enabled")
            root.worldVariant = variant
            if (variant == null) root.setSceneSource(SceneSource(tag.getString("prefab")))
            else variant.mount(root)
            state.restoreExisting(root)
        }
    }

    fun duplicate(tag: CompoundTag) {
        validate(tag)
        tag.remove("state")
    }
}

/** Only attachments capable of saving data are indexed. A save never walks a model rig. */
internal class SceneWorldState {
    private val entries = linkedSetOf<ComponentEntry>()
    private val pending = IdentityHashMap<SceneObject, CompoundTag>()
    val variants = IdentityHashMap<SceneObject, SceneWorldVariant>()

    fun forget(root: SceneObject) {
        pending.remove(root)
        variants.remove(root)
    }

    fun track(entry: ComponentEntry) {
        entries.add(entry)
    }

    fun untrack(entry: ComponentEntry) {
        entries.remove(entry)
    }

    fun load(root: SceneObject, state: CompoundTag) {
        if (state.isEmpty) pending.remove(root) else pending[root] = state.copy()
    }

    fun unresolved(root: SceneObject): CompoundTag? = pending[root]?.copy()

    fun save(root: SceneObject): CompoundTag {
        val state = unresolved(root) ?: CompoundTag()
        val written = hashSetOf<String>()
        for (entry in entries.toList()) {
            if (!entry.store.contains(entry)) continue
            val address = address(entry) ?: continue
            if (address.first !== root) continue
            val key = address.second
            require(written.add(key)) { "Duplicate component address $key in ${root.sceneSource}" }
            val value = entry.data as? Component ?: continue
            val data = CompoundTag()
            val codec = value.schema().stateCodec
            if (codec.fields.isNotEmpty()) data.put("fields", codec.save(value))
            val section = value.saveSection()
            if (!section.isEmpty) data.put("section", section.copy())
            if (data.isEmpty) continue
            data.putString("type", requireNotNull(ComponentRegistry.idFor(value::class)).toString())
            state.put(key, data)
        }
        return state
    }

    fun restoreExisting(root: SceneObject) {
        if (root !in pending) return
        val batch = root.scene.extensionOrNull<ComponentLoad>() ?: return
        for (entry in entries.toList()) {
            if (!entry.waitingForLoad) restore(entry, batch)
        }
    }

    fun restore(entry: ComponentEntry, batch: ComponentLoad) {
        if (pending.isEmpty() || entry !in entries) return
        val (root, key) = address(entry) ?: return
        val state = pending[root] ?: return
        if (!state.contains(key)) return
        val data = state.getCompound(key)
        val value = entry.data as? Component ?: return
        if (ComponentRegistry.idFor(value::class)?.toString() != data.getString("type")) {
            HollowEngine.LOGGER.warn("Ignoring incompatible component state at {} in {}", key, root.sceneSource)
        } else {
            if (data.contains("fields")) value.schema().stateCodec.restore(value, data.getCompound("fields"))
            if (data.contains("section")) batch.restore(value, data.getCompound("section"))
        }
        state.remove(key)
        if (state.isEmpty) pending.remove(root)
    }

    private fun address(entry: ComponentEntry): Pair<SceneObject, String>? {
        val node = entry.owner as SceneObject
        val (root, key) = node.componentAddress(entry.id)
        val variant = root.worldVariant
        var current = node
        while (current !== root) {
            if (!current.isImported) {
                val rel = SceneAddressRewriter.relativePath(root, current)
                if (variant == null || rel !in variant.nodes) return null
            }
            current = current.physicalParent ?: return null
        }
        if (node.defaultComponentEntry(entry.id) == null) {
            val doc = variant?.document ?: return null
            if (doc.ops.none { it is PrefabOp.SetComponent && it.id == entry.id && root.resolveRelative(it.path) === node }) return null
        }
        return root to key
    }
}

/** Addressed by `<relativeNodePath>#<componentId>` from the scene root. */
internal fun SceneObject.componentAddress(id: UUID): Pair<SceneObject, String> {
    val segments = ArrayDeque<String>()
    var current = this
    while (true) {
        val parent = current.physicalParent ?: break
        if (!current.isSynthetic) segments.addFirst(current.name)
        current = parent
    }
    return current to "${segments.joinToString("/")}#$id"
}
