package ru.hollowhorizon.hollowengine.common.scene

import java.util.IdentityHashMap
import java.util.UUID
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.api.schema.ComponentSchema
import ru.hollowhorizon.hollowengine.api.schema.CustomPersistence

/** A world record identifies one placement. Only the resource defines its hierarchy. */
internal object SceneWorldData {
    private val sceneKeys = setOf("roots", "linked", "state", "primary", "source", "ownerVariant")
    private val branchKeys = setOf("prefab", "variant", "pose", "enabled", "state")

    fun write(scene: Scene, primary: SceneObject? = null): CompoundTag? {
        val world = scene.extensionOrNull<SceneWorldState>()
        val state = world?.save(scene, scene.extensionOrNull())
        val branches = CompoundTag()
        val linked = world?.linkedOverrides?.copy() ?: CompoundTag()
        for (root in scene.children) {
            val record = write(root)
            if (root in scene.prefabMount.imported) {
                if (record != null || root === primary) linked.put(root.name, record ?: CompoundTag())
            } else if (record != null || root !== primary) branches.put(root.name, record ?: CompoundTag())
        }
        if (branches.isEmpty && (state == null || state.isEmpty) && scene.sceneSource == null && world?.ownerVariant == null) return null
        return CompoundTag().apply {
            if (primary != null) {
                putString("primary", primary.name)
                if (!branches.contains(primary.name) && !linked.contains(primary.name)) branches.put(primary.name, CompoundTag())
            }
            world?.ownerVariant?.let { putString("ownerVariant", it.id) }
            put("roots", branches)
            if (!linked.isEmpty) put("linked", linked)
            if (state != null && !state.isEmpty) put("state", state)
            scene.sceneSource?.let { putString("source", it.location) }
        }
    }

    fun write(root: SceneObject): CompoundTag? {
        val variant = root.worldVariant
        val source = root.sceneSource
        val projection = root.scene.extensionOrNull<SceneProjection>()
        val state = root.scene.extensionOrNull<SceneWorldState>()?.save(root, projection)
        val pose = root.restPose()
        val enabled = projection?.enabled(root) ?: root.enabled
        if (variant == null && source == null && (state == null || state.isEmpty) &&
            pose.hasSamePoseAs(root.baseTransform()) && enabled == root.defaultEnabled) return null
        return CompoundTag().apply {
            if (variant != null) putString("variant", variant.id)
            else if (source != null) putString("prefab", source.location)
            if (!pose.hasIdentityPose()) put("pose", SceneTransformSerializer.writePose(pose))
            if (enabled != root.defaultEnabled) putBoolean("enabled", enabled)
            if (state != null && !state.isEmpty) put("state", state)
        }
    }

    fun validate(tag: CompoundTag) {
        require(tag.contains("roots", Tag.TAG_COMPOUND.toInt())) { "Expected a scene with named roots" }
        require(tag.allKeys.all(sceneKeys::contains)) { "Unexpected scene data" }
        val authored = tag.getCompound("roots")
        if (tag.contains("linked")) require(tag.contains("source") && tag.contains("linked", Tag.TAG_COMPOUND.toInt()))
        val linked = tag.getCompound("linked")
        if (tag.contains("ownerVariant")) require(SceneWorldVariant.valid(tag.getString("ownerVariant")))
        if (tag.contains("primary")) require(authored.contains(tag.getString("primary")) || linked.contains(tag.getString("primary")))
        if (tag.contains("source")) require(ScenePrefabs.parse(tag.getString("source")) != null)
        require(linked.allKeys.none(authored::contains)) { "Duplicate scene root" }
        for (roots in listOf(authored, linked)) for (name in roots.allKeys) {
            require(name.isNotBlank() && roots.contains(name, Tag.TAG_COMPOUND.toInt()))
            validateBranch(roots.getCompound(name))
        }
        validateState(tag, scene = true)
    }

    private fun validateBranch(tag: CompoundTag) {
        require(tag.allKeys.all(branchKeys::contains)) { "Unexpected scene branch data" }
        if (tag.contains("variant")) require(!tag.contains("prefab") && SceneWorldVariant.valid(tag.getString("variant")))
        if (tag.contains("prefab")) require(ScenePrefabs.parse(tag.getString("prefab")) != null)
        if (tag.contains("enabled")) require(tag.contains("enabled", Tag.TAG_BYTE.toInt())) { "Expected a byte for scene enabled" }
        if (tag.contains("pose")) require(tag.contains("pose", Tag.TAG_COMPOUND.toInt())) { "Expected a scene pose compound" }
        validateState(tag, scene = false)
    }

    private fun validateState(tag: CompoundTag, scene: Boolean) {
        if (!tag.contains("state")) return
        require(tag.contains("state", Tag.TAG_COMPOUND.toInt())) { "Expected a scene state compound" }
        val state = tag.getCompound("state")
        for (key in state.allKeys) {
            val sep = key.lastIndexOf('#')
            require(if (scene) sep < 0 else sep >= 0) { "Invalid component state key '$key'" }
            if (!scene) require(encodePath(parsePath(key)) == key.substring(0, sep)) { "Invalid component path '$key'" }
            val compId = key.substring(sep + 1)
            require(UUID.fromString(compId).toString() == compId) { "Invalid component ID in state key '$key'" }
            val data = state.getCompound(key)
            val type = data.getString("type")
            require(type.isNotBlank() && ResourceLocation.tryParse(type) != null) { "Invalid component type at $key" }
            for (flag in listOf("added", "removed", "local", "enabled")) {
                if (data.contains(flag)) require(data.contains(flag, Tag.TAG_BYTE.toInt())) { "Expected a byte for $key.$flag" }
            }
            if (data.getBoolean("removed")) require(data.allKeys.all { it == "type" || it == "removed" }) { "Unexpected data for removed component $key" }
            if (!data.getBoolean("added")) require(!data.contains("local") && !data.contains("enabled")) { "Unexpected creation flags for $key" }
            for (field in listOf("fields", "section")) {
                if (data.contains(field)) require(data.contains(field, Tag.TAG_COMPOUND.toInt())) { "Expected a compound for $key.$field" }
            }
        }
    }

    fun apply(scene: Scene, tag: CompoundTag) {
        validate(tag)
        val roots = tag.getCompound("roots")
        scene.loadComponents {
            val source = tag.getString("source").takeIf(String::isNotEmpty)?.let(::SceneSource)
            if (source == null) scene.setSceneSource(null)
            else {
                scene.prefabMount.source = source
                scene.reloadSceneSource()
            }
            val state = scene.extension(::SceneWorldState)
            state.linkedOverrides = tag.getCompound("linked").copy()
            state.restoreLinked(scene)
            state.ownerVariant = tag.getString("ownerVariant").takeIf(String::isNotEmpty)?.let(SceneWorldVariant::read)
            state.ownerVariant?.mountOwner(scene)
            state.load(scene, tag.getCompound("state"))
            scene.extensionOrNull<ComponentLoad>()?.restoreWorld(scene)
            for (name in roots.allKeys) {
                val node = scene.children.find { it.name == name } ?: scene.create(name)
                val data = roots.getCompound(name)
                if (!data.isEmpty) apply(node, data)
            }
        }
    }

    fun apply(root: SceneObject, tag: CompoundTag) {
        validateBranch(tag)
        val variant = if (tag.contains("variant")) SceneWorldVariant.read(tag.getString("variant")) else null
        val pose = if (tag.contains("pose")) requireNotNull(SceneTransformSerializer.readPose(tag.getCompound("pose"))) else null
        val state = root.scene.extension(::SceneWorldState)
        root.scene.loadComponents {
            state.load(root, tag.getCompound("state"))
            SceneConstraintSolver.restore(root)
            root.applyAuthoredPose(pose ?: root.baseTransform(), replicate = false)
            root.enabled = if (tag.contains("enabled")) tag.getBoolean("enabled") else root.defaultEnabled
            root.worldVariant = variant
            if (variant == null) root.setSceneSource(tag.getString("prefab").takeIf { it.isNotEmpty() }?.let(::SceneSource))
            else variant.mount(root)
            state.requestRestore(root)
        }
    }

    fun duplicate(tag: CompoundTag) {
        validate(tag)
        tag.remove("state")
        for (roots in listOf(tag.getCompound("roots"), tag.getCompound("linked"))) {
            for (name in roots.allKeys) roots.getCompound(name).remove("state")
        }
    }
}

private fun encodePath(path: List<String>): String =
    path.joinToString("/") { it.replace("%", "%25").replace("/", "%2F") }

private fun parsePath(key: String): List<String> {
    val prefix = key.substringBeforeLast('#')
    return if (prefix.isEmpty()) emptyList()
    else prefix.split('/').map { it.replace("%2F", "/").replace("%25", "%") }
}

/** Indexed by placement. Prefab entries without state never enter the save loop. */
internal class SceneWorldState {
    private class Index {
        val entries = linkedSetOf<ComponentEntry>()
        val removed = linkedMapOf<Pair<ComponentOwner, UUID>, String>()
    }

    private val roots = IdentityHashMap<ComponentOwner, Index>()
    private fun ComponentOwner.indexOwner() = if (this is SceneObject) placementRoot() else this
    private val pending = IdentityHashMap<ComponentOwner, CompoundTag>()
    var ownerVariant: SceneWorldVariant? = null
    var linkedOverrides = CompoundTag()

    /** Unavailable source branches have no local substitute. Retain their records until the asset returns. */
    fun restoreLinked(scene: Scene) {
        if (linkedOverrides.isEmpty) return
        for (root in scene.children) {
            if (root !in scene.prefabMount.imported || !linkedOverrides.contains(root.name)) continue
            val record = linkedOverrides.getCompound(root.name)
            if (!record.isEmpty) SceneWorldData.apply(root, record)
            linkedOverrides.remove(root.name)
        }
    }

    val variants = IdentityHashMap<SceneObject, SceneWorldVariant>()

    fun forget(node: SceneObject) {
        roots.remove(node)
        pending.remove(node)
        variants.remove(node)
        if (node.parent != null) roots[node.indexOwner()]?.removed?.keys?.removeAll { it.first === node }
    }

    fun track(entry: ComponentEntry) {
        val node = entry.owner
        val root = node.indexOwner()
        if (!entry.store.isLocal(entry.id)) roots[root]?.removed?.remove(node to entry.id)
        if (ComponentSchema.of(entry.data)?.persistent != true) return
        roots.getOrPut(root, ::Index).entries.add(entry)
    }

    fun untrack(entry: ComponentEntry) {
        val node = entry.owner
        roots[node.indexOwner()]?.entries?.remove(entry)
    }

    fun removed(node: ComponentOwner, id: UUID, type: String) {
        val root = node.indexOwner()
        val variant = if (root is SceneObject) root.worldVariant else ownerVariant
        if (!node.hasDefaultComponent(id) && variant == null) return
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
            if ((key.first as? SceneObject)?.isInBranch(branch) != true) false else {
                target.removed[key] = type
                true
            }
        }
    }

    fun load(root: ComponentOwner, state: CompoundTag) {
        if (state.isEmpty) pending.remove(root) else pending[root] = state.copy()
    }

    fun unresolved(root: ComponentOwner): CompoundTag? = pending[root]?.copy()

    /** Borrowed only for a synchronous SceneSourceMountedEvent before restore. */
    fun pendingState(root: ComponentOwner): CompoundTag? = pending[root]

    fun save(root: ComponentOwner, projection: SceneProjection?): CompoundTag {
        val state = unresolved(root) ?: CompoundTag()
        roots[root]?.let { saveIndex(root, projection, it, state) }
        return state
    }

    private fun saveIndex(root: ComponentOwner, projection: SceneProjection?, index: Index, state: CompoundTag) {
        for ((address, type) in index.removed) {
            val (node, id) = address
            val path = path(root, node) ?: continue
            val current = node.storeOrNull?.entry(id)
            if (current != null && projection?.includes(current) != false) continue
            if (!authored(root, node, path, id)) continue
            state.put(key(node, path, id), CompoundTag().apply {
                putString("type", type)
                putBoolean("removed", true)
            })
        }
        for (entry in index.entries.toList()) {
            if (!entry.store.contains(entry) || projection?.includes(entry) == false) continue
            val node = entry.owner
            val path = path(root, node) ?: continue
            val value = entry.data as Component
            val type = ComponentRegistry.ofOrNull(value::class) ?: continue
            val data = CompoundTag()
            if (!authored(root, node, path, entry.id)) {
                data.putBoolean("added", true)
                if (entry.store.isLocal(entry.id)) data.putBoolean("local", true)
                if (!(projection?.enabled(entry) ?: entry.enabled)) data.putBoolean("enabled", false)
            }
            if (type.schema.persistentFields.isNotEmpty()) {
                data.put("fields", type.schema.stateCodec.save(value, null, projection?.fields(entry)))
            }
            if (value is CustomPersistence) {
                val section = value.saveSection()
                if (!section.isEmpty) data.put("section", section)
            }
            if (data.isEmpty) continue
            data.putString("type", type.id.toString())
            state.put(key(node, path, entry.id), data)
        }
    }

    private fun path(root: ComponentOwner, node: ComponentOwner): List<String>? {
        if (node !is SceneObject) return emptyList()
        if (root !is SceneObject) return null
        var current: SceneObject = node
        while (current !== root) {
            if (!current.isImported) {
                val variant = root.worldVariant ?: return null
                if (SceneAddressRewriter.relativePath(root, current) !in variant.nodes) return null
            }
            current = current.physicalParent ?: return null
        }
        return SceneAddressRewriter.relativePath(root, node)
    }

    private fun authored(root: ComponentOwner, node: ComponentOwner, path: List<String>, id: UUID): Boolean {
        val variant = if (root is SceneObject) root.worldVariant else ownerVariant
        return variant?.componentPresence(path, id, node is Scene) ?: node.hasDefaultComponent(id)
    }

    private fun key(owner: ComponentOwner, path: List<String>, id: UUID): String =
        if (owner is Scene) id.toString() else "${encodePath(path)}#$id"

    fun requestRestore(node: SceneObject) {
        if (pending.isEmpty()) return
        val root = node.placementRoot()
        if (root in pending) node.scene.extensionOrNull<ComponentLoad>()?.restoreWorld(root)
    }

    /** Apply removals before additions so a unique component can be replaced in the same load. */
    fun restore(root: ComponentOwner, batch: ComponentLoad) {
        val state = pending[root] ?: return
        val (removals, updates) = state.allKeys.partition { state.getCompound(it).getBoolean("removed") }
        for (key in removals + updates) {
            val data = state.getCompound(key)
            val node = when (root) {
                is SceneObject -> root.resolveRelative(parsePath(key)) ?: continue
                else -> root
            }
            val id = UUID.fromString(key.substringAfterLast('#'))
            val typeId = ResourceLocation.tryParse(data.getString("type")) ?: continue
            val type = ComponentRegistry.ofOrNull(typeId) ?: continue
            if (type.factory?.runsOn(node.scene.context.side) == false) continue
            var value = node.component(id)
            if (value != null && SceneComponentData.isUnknown(value)) continue
            if (value != null && ComponentRegistry.ofOrNull(value::class) != type) {
                HollowEngine.LOGGER.warn("Ignoring incompatible component state at {} in {}", key, root.ownerAddress)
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
                    value = type.create(node, id)
                    if (ComponentSchema.of(value)?.persistent != true) {
                        state.remove(key)
                        continue
                    }
                    val enabled = !data.contains("enabled") || data.getBoolean("enabled")
                    if (data.getBoolean("local")) node.attachLocal(value, id, enabled)
                    else node.attach(value, id, enabled)
                }
                val component = value as Component
                if (data.contains("fields")) type.schema.stateCodec.restore(component, data.getCompound("fields"))
                if (component is CustomPersistence) batch.restore(component, data.getCompound("section"))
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
