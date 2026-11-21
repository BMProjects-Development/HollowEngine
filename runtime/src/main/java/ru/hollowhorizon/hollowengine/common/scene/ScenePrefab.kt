package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.SnbtPrinterTagVisitor
import net.minecraft.nbt.Tag
import net.minecraft.nbt.TagParser
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

/** Reusable authored contents of a scene object. The target keeps its own placement. */
@Serializable
class ScenePrefab private constructor(
    @Serializable(with = ForCompoundNBT::class)
    private val contents: CompoundTag,
) {
    fun write(output: OutputStream) {
        val tag = NBTFormat.serialize(serializer(), this)
        val text = SnbtPrinterTagVisitor("  ", 0, ArrayList()).visit(tag) + "\n"
        output.write(text.toByteArray(Charsets.UTF_8))
    }

    fun applyTo(owner: SceneObject) = applyTo(owner, syncOnly = false)

    /** Mounts this prefab's contents into [owner] as imported children and default components. */
    internal fun mountInto(owner: SceneObject) {
        mountNode(owner, contents, applyPlacement = false)
        owner.sourceReady = true
        SceneTreeData.applyDeferredOverrides(owner, syncOnly = false)
    }

    private fun mountNode(target: SceneObject, data: CompoundTag, applyPlacement: Boolean) {
        if (applyPlacement) {
            if (target.importedRestTransform == null) {
                data.compound("pose")?.let { poseTag ->
                    SceneTreeData.readPose(poseTag)?.let(target.localTransform::set)
                }
            }
            if (data.contains("enabled")) target.setEnabled(data.getBoolean("enabled"))
        }
        val retainedDefaults = LinkedHashSet<UUID>()
        data.compound("components")?.let { stored ->
            for (key in stored.allKeys) {
                val componentId = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
                val value = runCatching { SceneComponentData.readPrefab(requireNotNull(stored.compound(key))) }.getOrNull()
                    ?: continue
                if (!target.accepts(value.data)) continue
                val hadBefore = target.component(componentId) != null
                target.setDefaultComponent(componentId, value.data)
                if (!hadBefore && !value.enabled && target.component(componentId) != null) {
                    target.setComponentEnabled(componentId, false)
                }
                retainedDefaults += componentId
            }
        }
        target.sourceDefaultComponents?.forEach { oldId ->
            if (oldId !in retainedDefaults) target.removeDefaultComponent(oldId)
        }
        target.sourceDefaultComponents = retainedDefaults.takeIf { it.isNotEmpty() }

        val nestedSource = data.get("source")?.let {
            runCatching { NBTFormat.deserialize(SceneSource.serializer(), it) }.getOrNull()
        }
        if (nestedSource != null && target.sceneSource != nestedSource) {
            target.setSceneSource(nestedSource)
        }

        val retainedChildren = LinkedHashSet<SceneObject>()
        val nameCounts = HashMap<String, Int>()
        for (childTag in data.entries("children")) {
            val childName = childTag.getString("name")
            if (childName.isBlank()) continue
            val occurrence = (nameCounts[childName] ?: 0) + 1
            nameCounts[childName] = occurrence
            val segment = ScenePathSegment(childName, occurrence)
            val child = target.importedChild(segment) ?: target.importChild(childName)
            mountNode(child, childTag, applyPlacement = true)
            retainedChildren += child
        }
        target.sourceImportedChildren?.toList()?.forEach { oldChild ->
            if (oldChild !in retainedChildren && !oldChild.isRemoved) oldChild.remove()
        }
        target.sourceImportedChildren = retainedChildren.takeIf { it.isNotEmpty() }
    }

    internal fun insertion(owner: SceneObject, preferredName: String): SceneEdit.Branch {
        val id = UUID.randomUUID()
        var name = preferredName
        var suffix = 2
        while (owner.children.any { it.name == name }) name = "$preferredName (${suffix++})"
        val branch = Scene(SceneContext.data(owner.scene.context.side)).use { scene ->
            val root = scene.create(name, id)
            applyTo(root)
            SceneTreeData.writeNode(root, syncOnly = false)
        }
        return SceneEdit.Branch(owner.address, id, null, branch)
    }

    internal fun applyTo(owner: SceneObject, syncOnly: Boolean, preserveIds: Boolean = false) {
        val application = Application(owner.address, owner.scene, syncOnly, preserveIds)
        application.apply(application.prepare(owner, contents, place = false))
    }

    companion object {
        const val EXTENSION = ".prefab"

        fun empty(): ScenePrefab = ScenePrefab(CompoundTag())

        internal fun isBinaryNbt(bytes: ByteArray): Boolean =
            bytes.firstOrNull() == Tag.TAG_COMPOUND && bytes.getOrNull(1) == 0.toByte()

        fun read(input: InputStream): ScenePrefab {
            val bytes = input.readBytes()
            val tag = if (isBinaryNbt(bytes)) {
                DataInputStream(bytes.inputStream()).use(NbtIo::read)
            } else {
                TagParser.parseTag(bytes.decodeToString().removePrefix("\uFEFF"))
            }
            return NBTFormat.deserialize(serializer(), tag)
        }

        fun capture(owner: SceneObject): ScenePrefab {
            check(!owner.isRemoved && !owner.scene.isClosed) { "Cannot capture a removed scene object" }
            return ScenePrefab(SceneTreeData.write(owner, syncOnly = false))
        }

        internal fun insert(parent: SceneObject, id: UUID, data: CompoundTag, syncOnly: Boolean) {
            val name = data.getString("name")
            requireUniqueName(parent.children, name)
            require(parent.scene.resolve(SceneAddress(id)) == null) { "Duplicate scene object ID $id" }
            val application = Application(parent.address, parent.scene, syncOnly, preserveIds = true, branchId = id)
            application.apply(application.prepare(null, data, id, name), parent)
        }
    }

    private class Application(
        anchor: SceneAddress, private val scene: Scene, private val syncOnly: Boolean,
        private val preserveIds: Boolean = false, branchId: UUID? = null,
    ) {
        private val prefix = buildString {
            append(anchor.instanceId)
            for ((name, occurrence) in anchor.importedPath) append('/').append(name.length).append(':').append(name)
                .append(':').append(occurrence)
        }
        private val ids = HashSet<UUID>().apply { branchId?.let(::add) }
        private val targets = HashSet<SceneObject>()

        fun prepare(
            owner: SceneObject?, data: CompoundTag, id: UUID? = null, name: String? = null, place: Boolean = true,
        ): Edit {
            if (owner != null) require(targets.add(owner)) { "Duplicate prefab target ${owner.address}" }
            val components = data.compound("components")?.let { stored ->
                buildMap {
                    for (key in stored.allKeys) {
                        val componentId = UUID.fromString(key)
                        require(componentId !in this) { "Duplicate prefab component ID $componentId" }
                        val value = SceneComponentData.readPrefab(requireNotNull(stored.compound(key)))
                        SceneComponentData.validatePrefab(owner, componentId, value)
                        if (syncOnly) require(SceneComponentData.synced(value.data)) { "Component cannot be edited over the network" }
                        put(componentId, value)
                    }
                }
            }.orEmpty()
            val names = HashSet<String>()
            val children = data.entries("children").map { child ->
                require(child.hasUUID("id")) { "Missing prefab object ID" }
                val sourceId = child.getUUID("id")
                require(ids.add(sourceId)) { "Duplicate prefab object ID $sourceId" }
                val childName = child.getString("name")
                require(childName.isNotBlank() && names.add(childName)) { "Invalid or duplicate prefab name '$childName'" }
                val existing = scene.resolve(SceneAddress(sourceId))?.takeIf { owner != null && it.parent === owner }
                val instanceId = if (preserveIds) sourceId else
                    existing?.createdId ?: instanceId(sourceId)
                val target = existing ?: scene.resolve(SceneAddress(instanceId))
                require(target == null || owner != null && target.parent === owner) { "Prefab object $instanceId has another parent" }
                require(owner?.children?.none { it !== target && !it.isModelMount && it.name == childName } != false) {
                    "Prefab name '$childName' conflicts with an existing child"
                }
                prepare(target, child, instanceId, childName)
            }
            val overrides = data.entries("overrides").map { override ->
                val path = NBTFormat.deserialize(SceneTreeData.importedPathSerializer, requireNotNull(override.get("path")))
                require(path.isNotEmpty()) { "Prefab override has an empty imported path" }
                val node = path.fold(owner) { target, segment -> target?.importedChild(segment) }
                requireNotNull(node) { "Cannot resolve prefab override $path under ${owner?.address}" }
                prepare(node, override)
            }
            val pose = if (place) data.compound("pose")?.let {
                requireNotNull(SceneTreeData.readPose(it)) { "Invalid prefab pose" }
            } else null
            val enabled = if (place && data.contains("enabled")) data.getBoolean("enabled") else null
            val mounts = data.compound("mounts")
            if (syncOnly && mounts != null) require(SceneTreeData.syncedMounts(mounts) == mounts) {
                "Model overrides contain components that cannot be edited over the network"
            }
            return Edit(owner, id, name, pose, enabled, components, children, overrides, mounts?.let { prepareMounts(owner, it) })
        }

        private fun instanceId(sourceId: UUID): UUID =
            UUID.nameUUIDFromBytes("$prefix/$sourceId".encodeToByteArray())

        private fun prepareMounts(owner: SceneObject?, mounts: CompoundTag): CompoundTag {
            if (preserveIds) return mounts
            return mounts.copy().apply {
                for (key in allKeys) {
                    val mountKey = UUID.fromString(key)
                    val loaded = owner?.children?.firstOrNull { it.modelMountKey == mountKey }
                    fun remap(node: CompoundTag) {
                        if (node.hasUUID("id")) {
                            val id = node.getUUID("id")
                            require(ids.add(id)) { "Duplicate prefab object ID $id" }
                            val existing = scene.resolve(SceneAddress(id))
                            val inMount = loaded != null && generateSequence(existing) { it.parent }.any { it === loaded }
                            val deferred = owner != null && SceneTreeData.hasMountTarget(owner, mountKey, id)
                            if (!inMount && !deferred) node.putUUID("id", instanceId(id))
                        }
                        for (child in node.entries("children")) remap(child)
                        for (override in node.entries("overrides")) remap(override)
                        node.compound("mounts")?.let { nested ->
                            for (entry in nested.allKeys) remap(requireNotNull(nested.compound(entry)))
                        }
                    }
                    remap(requireNotNull(compound(key)))
                }
            }
        }

        fun apply(root: Edit, parent: SceneObject? = null) {
            val rollback = ArrayDeque<() -> Unit>()
            val ready = ArrayList<Pair<SceneObject, Map<UUID, SceneComponentData.Value>>>()
            val activate = ArrayList<SceneObject>()
            fun prepareNodes(edit: Edit, parent: SceneObject?) {
                val node = edit.owner ?: checkNotNull(parent).create(checkNotNull(edit.name), checkNotNull(edit.id))
                    .also { created -> rollback.addFirst(created::remove) }
                edit.name?.takeIf { it != node.name }?.let {
                    val previous = node.name
                    rollback.addFirst { node.rename(previous) }
                    node.rename(it)
                }
                edit.pose?.let { pose ->
                    val previous = TrsTransformF().set(node.localTransform)
                    val rest = node.importedRestTransform
                    rollback.addFirst {
                        if (node.createdId == null) node.setImportedRestTransform(rest)
                        node.localTransform.set(previous)
                    }
                    if (node.createdId == null) node.setImportedRestTransform(pose) else node.localTransform.set(pose)
                }
                edit.enabled?.takeIf { it != node.enabled }?.let {
                    if (it) activate.add(node)
                    else {
                        rollback.addFirst { node.setEnabled(true) }
                        node.setEnabled(false)
                    }
                }
                if (edit.components.isNotEmpty()) ready.add(node to edit.components)
                edit.mounts?.let { mounts ->
                    val previous = SceneTreeData.write(node, syncOnly = false).getCompound("mounts")
                    val next = overlayMounts(previous, mounts)
                    rollback.addFirst {
                        SceneTreeData.updateMounts(node, previous, syncOnly = false)
                    }
                    SceneTreeData.updateMounts(node, next, syncOnly)
                }
                for (child in edit.children) prepareNodes(child, node)
                for (override in edit.overrides) prepareNodes(override, null)
            }

            try {
                prepareNodes(root, parent)
                for ((owner, components) in ready) {
                    for ((id, value) in components) {
                        val previous = owner.component(id)?.let { SceneComponentData.Value(it, owner.componentEnabled(id)) }
                        rollback.addFirst {
                            if (previous == null) owner.detach(id) else SceneComponentData.put(owner, id, previous)
                        }
                        SceneComponentData.put(owner, id, value)
                    }
                }
                for (node in activate) {
                    rollback.addFirst { node.setEnabled(false) }
                    node.setEnabled(true)
                }
            } catch (failure: Exception) {
                for (undo in rollback) {
                    try {
                        undo()
                    } catch (cleanup: Exception) {
                        if (cleanup !== failure) failure.addSuppressed(cleanup)
                    }
                }
                throw failure
            }
        }
    }

    private data class Edit(
        val owner: SceneObject?,
        val id: UUID?,
        val name: String?,
        val pose: TrsTransformF?,
        val enabled: Boolean?,
        val components: Map<UUID, SceneComponentData.Value>,
        val children: List<Edit>,
        val overrides: List<Edit>,
        val mounts: CompoundTag?,
    )
}

private fun overlayMounts(previous: CompoundTag, incoming: CompoundTag): CompoundTag = previous.copy().apply {
    for (key in incoming.allKeys) {
        val data = requireNotNull(incoming.compound(key))
        put(key, overlayMountNode(getCompound(key), data))
    }
}

private fun overlayMountNode(previous: CompoundTag, incoming: CompoundTag): CompoundTag = previous.copy().apply {
    for (key in incoming.allKeys) {
        when (key) {
            "children", "overrides" -> {
                val identity = if (key == "children") "id" else "path"
                val merged = entries(key).associateByTo(LinkedHashMap()) { it.get(identity) }
                for (entry in incoming.entries(key)) {
                    val id = requireNotNull(entry.get(identity))
                    merged[id] = merged[id]?.let { overlayMountNode(it, entry) } ?: entry.copy()
                }
                if (key == "children") {
                    val names = HashSet<String>()
                    require(merged.values.all { names.add(it.getString("name")) }) {
                        "Conflicting prefab names in model mount"
                    }
                }
                put(key, ListTag().apply { addAll(merged.values) })
            }
            "components" -> {
                val components = getCompound(key)
                val next = requireNotNull(incoming.compound(key))
                for (binding in next.allKeys) components.put(binding, requireNotNull(next.get(binding)).copy())
                put(key, components)
            }
            "mounts" -> put(key, overlayMounts(getCompound(key), requireNotNull(incoming.compound(key))))
            else -> put(key, requireNotNull(incoming.get(key)).copy())
        }
    }
}

private fun CompoundTag.compound(key: String): CompoundTag? =
    get(key)?.let { requireNotNull(it as? CompoundTag) { "Expected compound '$key'" } }

private fun CompoundTag.entries(key: String): List<CompoundTag> {
    val stored = get(key) ?: return emptyList()
    require(stored is ListTag) { "Expected list '$key'" }
    return stored.map { requireNotNull(it as? CompoundTag) { "Expected compound in '$key'" } }
}
