package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.CustomPersistence
import ru.hollowhorizon.hollowengine.common.scene.pose.poseDriverOrNull
import java.util.IdentityHashMap
import java.util.UUID

/** A world record identifies one placement. Only the resource defines its hierarchy. */
internal object SceneWorldData {
    private val keys = setOf("prefab", "variant", "pose", "enabled", "state")

    fun write(root: SceneObject): CompoundTag? {
        val variant = root.worldVariant
        val source = root.sceneSource
        val projection = root.scene.extensionOrNull<SceneProjection>()
        if (projection?.includes(root) == false) return null
        val state = root.scene.extensionOrNull<SceneWorldState>()?.save(root, projection)
        if (variant == null && source == null && (state == null || state.isEmpty)) return null
        return CompoundTag().apply {
            if (variant != null) putString("variant", variant.id)
            else if (source != null) putString("prefab", source.location)
            val pose = root.poseDriverOrNull()?.activeTarget?.animatedRestPose(root)
                ?: projection?.pose(root) ?: SceneConstraintSolver.unconstrainedPose(root)
            if (!pose.hasIdentityPose()) put("pose", SceneTransformSerializer.writePose(pose))
            if (!(projection?.enabled(root) ?: root.enabled)) putBoolean("enabled", false)
            if (state != null && !state.isEmpty) put("state", state)
        }
    }

    fun validate(tag: CompoundTag) {
        val validSource = if (tag.contains("variant")) {
            !tag.contains("prefab") && SceneWorldVariant.valid(tag.getString("variant"))
        } else if (tag.contains("prefab")) ScenePrefabs.parse(tag.getString("prefab")) != null
        else tag.contains("state")
        require(tag.allKeys.all(keys::contains) && validSource) {
            "Unsupported scene placement. Expected a prefab, variant or component state."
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
                val type = data.getString("type")
                require(type.isNotBlank() && ResourceLocation.tryParse(type) != null) { "Invalid component type at $key" }
                for (flag in listOf("added", "removed", "local", "enabled")) {
                    if (data.contains(flag)) require(data.contains(flag, Tag.TAG_BYTE.toInt()))
                }
                if (data.getBoolean("removed")) require(data.allKeys.all { it == "type" || it == "removed" })
                if (!data.getBoolean("added")) require(!data.contains("local") && !data.contains("enabled"))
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
            SceneConstraintSolver.restore(root)
            if (pose == null) root.localTransform.setIdentity() else root.localTransform.set(pose)
            root.enabled = !tag.contains("enabled") || tag.getBoolean("enabled")
            root.worldVariant = variant
            if (variant == null) root.setSceneSource(tag.getString("prefab").takeIf { it.isNotEmpty() }?.let(::SceneSource))
            else variant.mount(root)
            state.requestRestore(root)
        }
    }

    fun duplicate(tag: CompoundTag) {
        validate(tag)
        if (tag.contains("prefab") || tag.contains("variant")) tag.remove("state")
        else tag.put("state", CompoundTag())
    }
}

/** Indexed by placement. Prefab entries without state never enter the save loop. */
internal class SceneWorldState {
    private class Index {
        val entries = linkedSetOf<ComponentEntry>()
        val removed = linkedMapOf<Pair<SceneObject, UUID>, String>()
    }

    private val roots = IdentityHashMap<SceneObject, Index>()
    private val pending = IdentityHashMap<SceneObject, CompoundTag>()
    val variants = IdentityHashMap<SceneObject, SceneWorldVariant>()

    fun forget(node: SceneObject) {
        roots.remove(node)
        pending.remove(node)
        variants.remove(node)
        if (node.parent != null) roots[node.placementRoot()]?.removed?.keys?.removeAll { it.first === node }
    }

    fun track(entry: ComponentEntry) {
        val node = entry.owner as SceneObject
        val value = entry.data as Component
        val type = ComponentRegistry.ofOrNull(value::class) ?: return
        val root = node.placementRoot()
        if (!entry.store.isLocal(entry.id)) roots[root]?.removed?.remove(node to entry.id)
        if (value !is CustomPersistence && type.schema.persistent.isEmpty()) {
            val authored = root.worldVariant?.componentPresence(SceneAddressRewriter.relativePath(root, node), entry.id)
                ?: (node.defaultComponentEntry(entry.id) != null)
            if (authored) return
        }
        roots.getOrPut(root, ::Index).entries.add(entry)
    }

    fun untrack(entry: ComponentEntry) {
        val node = entry.owner as? SceneObject ?: return
        roots[node.placementRoot()]?.entries?.remove(entry)
    }

    fun removed(node: SceneObject, id: UUID, type: String) {
        val root = node.placementRoot()
        if (node.defaultComponentEntry(id) == null && root.worldVariant == null) return
        roots.getOrPut(root, ::Index).removed[node to id] = type
    }

    fun moved(branch: SceneObject, previous: SceneObject) {
        val next = branch.placementRoot()
        if (previous === next) return
        val old = roots[previous] ?: return
        val target = roots.getOrPut(next, ::Index)
        old.entries.removeAll { entry ->
            (entry.owner as SceneObject).isInBranch(branch) && target.entries.add(entry)
        }
        old.removed.entries.removeAll { (key, type) ->
            if (!key.first.isInBranch(branch)) false else {
                target.removed[key] = type
                true
            }
        }
    }

    fun load(root: SceneObject, state: CompoundTag) {
        if (state.isEmpty) pending.remove(root) else pending[root] = state.copy()
    }

    fun unresolved(root: SceneObject): CompoundTag? = pending[root]?.copy()

    fun save(root: SceneObject, projection: SceneProjection?): CompoundTag {
        val state = unresolved(root) ?: CompoundTag()
        val index = roots[root] ?: return state
        for ((address, type) in index.removed) {
            val (node, id) = address
            val path = path(root, node, projection) ?: continue
            val current = node.componentState?.entry(id)
            if (current != null && projection?.includes(current) != false) continue
            if (!authored(root, node, path, id)) continue
            state.put(key(path, id), CompoundTag().apply {
                putString("type", type)
                putBoolean("removed", true)
            })
        }
        for (entry in index.entries.toList()) {
            if (!entry.store.contains(entry) || projection?.includes(entry) == false) continue
            val node = entry.owner as SceneObject
            val path = path(root, node, projection) ?: continue
            val value = entry.data as Component
            val type = ComponentRegistry.ofOrNull(value::class) ?: continue
            val data = CompoundTag()
            if (!authored(root, node, path, entry.id)) {
                data.putBoolean("added", true)
                if (entry.store.isLocal(entry.id)) data.putBoolean("local", true)
                if (!(projection?.enabled(entry) ?: entry.enabled)) data.putBoolean("enabled", false)
            }
            if (type.schema.persistent.isNotEmpty()) {
                data.put("fields", type.schema.stateCodec.save(value, null, projection?.fields(entry)))
            }
            if (value is CustomPersistence) {
                val section = value.saveSection()
                if (!section.isEmpty) data.put("section", section)
            }
            if (data.isEmpty) continue
            data.putString("type", type.id.toString())
            state.put(key(path, entry.id), data)
        }
        return state
    }

    private fun path(root: SceneObject, node: SceneObject, projection: SceneProjection?): List<String>? {
        var current = node
        while (current !== root) {
            if (projection?.includes(current) == false) return null
            if (!current.isImported) {
                val variant = root.worldVariant ?: return null
                if (SceneAddressRewriter.relativePath(root, current) !in variant.nodes) return null
            }
            current = current.physicalParent ?: return null
        }
        return SceneAddressRewriter.relativePath(root, node)
    }

    private fun authored(root: SceneObject, node: SceneObject, path: List<String>, id: UUID): Boolean {
        return root.worldVariant?.componentPresence(path, id) ?: (node.defaultComponentEntry(id) != null)
    }

    private fun key(path: List<String>, id: UUID): String {
        val prefix = path.joinToString("/") { it.replace("%", "%25").replace("/", "%2F") }
        return "$prefix#$id"
    }

    private fun parsePath(key: String): List<String> {
        val prefix = key.substringBeforeLast('#')
        return if (prefix.isEmpty()) emptyList()
        else prefix.split('/').map { it.replace("%2F", "/").replace("%25", "%") }
    }

    fun requestRestore(node: SceneObject) {
        if (pending.isEmpty()) return
        val root = node.placementRoot()
        if (root in pending) node.scene.extensionOrNull<ComponentLoad>()?.restoreWorld(root)
    }

    /** Apply removals before additions so a unique component can be replaced in the same load. */
    fun restore(root: SceneObject, batch: ComponentLoad) {
        val state = pending[root] ?: return
        val (removals, updates) = state.allKeys.partition { state.getCompound(it).getBoolean("removed") }
        for (key in removals + updates) {
            val data = state.getCompound(key)
            val node = root.resolveRelative(parsePath(key)) ?: continue
            val id = UUID.fromString(key.substringAfterLast('#'))
            val typeId = ResourceLocation.tryParse(data.getString("type")) ?: continue
            val type = ComponentRegistry.ofOrNull(typeId) ?: continue
            var value = node.component(id)
            if (value != null && SceneComponentData.isUnknown(value)) continue
            if (value != null && ComponentRegistry.ofOrNull(value::class) != type) {
                HollowEngine.LOGGER.warn("Ignoring incompatible component state at {} in {}", key, root.sceneSource)
                state.remove(key)
                continue
            }
            if (data.getBoolean("removed")) {
                if (value == null) continue
                node.detach(id)
            } else {
                if (value == null) {
                    if (!data.getBoolean("added")) continue
                    if (!type.rules.acceptsOwner(node)) continue
                    if (type.rules.isUnique && node.components.values.any { ComponentRegistry.ofOrNull(it::class) == type }) continue
                    value = type.create(root.scene.context.side)
                    val enabled = !data.contains("enabled") || data.getBoolean("enabled")
                    if (data.getBoolean("local")) node.attachLocal(value, id, enabled)
                    else node.attach(value, id, enabled)
                }
                val component = value as Component
                if (data.contains("fields")) type.schema.stateCodec.restore(component, data.getCompound("fields"))
                if (data.contains("section")) batch.restore(component, data.getCompound("section"))
            }
            state.remove(key)
        }
        if (state.isEmpty) pending.remove(root)
    }
}

internal fun SceneObject.placementRoot(): SceneObject {
    var current = this
    while (true) current = current.physicalParent ?: return current
}
