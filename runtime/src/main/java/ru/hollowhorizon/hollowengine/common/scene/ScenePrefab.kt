@file:UseSerializers(ForCompoundNBT::class)

package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.UseSerializers
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.SnbtPrinterTagVisitor
import net.minecraft.nbt.Tag
import net.minecraft.nbt.TagParser
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.Collections
import java.util.IdentityHashMap
import java.util.UUID

/**
 * Reusable scene asset described by an optional single inherited [base] prefab and an ordered list of explicit [ops].
 * Resetting an override simply deletes its entry from [ops] without diffing snapshots at save time.
 */
@Serializable
@ConsistentCopyVisibility
data class ScenePrefab private constructor(
    val base: String? = null,
    val ops: List<PrefabOp> = emptyList(),
    @Transient
    internal val pending: Boolean = false,
) {
    internal val placements by lazy { PrefabPlacementIndex(ops) }

    fun withBase(base: String?): ScenePrefab =
        ScenePrefab(base?.takeIf(String::isNotBlank), ops, pending)

    fun withOps(ops: List<PrefabOp>): ScenePrefab =
        ScenePrefab(base, ops.toList(), pending)

    fun withOp(op: PrefabOp): ScenePrefab =
        ScenePrefab(base, ops + op, pending)

    fun withoutOp(index: Int): ScenePrefab =
        if (index !in ops.indices) this
        else ScenePrefab(base, ops.filterIndexed { i, _ -> i != index }, pending)

    fun write(output: OutputStream) {
        val text = SnbtPrinterTagVisitor("  ", 0, ArrayList()).visit(writeTag()) + "\n"
        output.write(text.toByteArray(Charsets.UTF_8))
    }

    internal fun writeBinary(output: OutputStream) {
        NbtIo.write(writeTag(), DataOutputStream(output))
    }

    private fun writeTag(): CompoundTag = NBTFormat.omittingDefaults.serialize(serializer(), this) as CompoundTag

    fun applyTo(owner: SceneObject) = applyTo(owner, syncOnly = false)

    internal fun independentCopy(side: LogicalSide): ScenePrefab {
        if (base == null) return this
        val evaluated = ScenePrefabs.evaluate(this, side = side)
        require(!evaluated.pending) { "Prefab '$base' is still loading" }
        require(evaluated.diagnostics.isEmpty()) { evaluated.diagnostics.joinToString { it.message } }
        return Scene(SceneContext.data(side)).use { scene ->
            val root = scene.create("copy")
            root.setMountSource(SceneSource(base))
            PrefabEvaluator.mount(root, evaluated)
            root.unpackSceneSource()
            val placement = buildList {
                evaluated.root.pose?.let { add(PrefabOp.SetPose(emptyList(), it)) }
                evaluated.root.enabled?.let { add(PrefabOp.SetEnabled(emptyList(), it)) }
            }
            val contents = capture(root)
            contents.withOps(placement + contents.ops)
        }
    }

    private fun PrefabOp.isPlacement() =
        (this is PrefabOp.SetPose || this is PrefabOp.SetEnabled) && targetPath.isEmpty()

    internal fun placed(pose: TrsTransformF?, enabled: Boolean): ScenePrefab = withOps(buildList {
        pose?.takeUnless { it.hasIdentityPose() }?.let { add(PrefabOp.SetPose(emptyList(), SceneTransformSerializer.writePose(it))) }
        if (!enabled) add(PrefabOp.SetEnabled(emptyList(), false))
        ops.filterNotTo(this) { it.isPlacement() }
    })

    internal fun insertOps(parent: List<String>, name: String): List<PrefabOp> = buildList {
        val pose = placements.poses[emptyList()]?.let(SceneTransformSerializer::writePose)
        add(PrefabOp.AddNode(parent, name, pose, placements.switches[emptyList()] ?: true, base))
        val prefix = parent + name
        for (op in ops) if (!op.isPlacement()) add(op.replacePathPrefix(emptyList(), prefix))
    }

    internal fun insertion(owner: SceneObject, preferredName: String): SceneEdit.Branch {
        var name = preferredName
        var suffix = 2
        while (owner.children.any { it.name == name }) name = "$preferredName (${suffix++})"
        val branch = Scene(SceneContext.data(owner.scene.context.side)).use { scene ->
            val root = scene.create(name)
            applyTo(root)
            branch(root)
        }
        return SceneEdit.Branch(owner.address, name, null, branch)
    }

    internal fun applyTo(owner: SceneObject, syncOnly: Boolean, preserveIds: Boolean = false) =
        applyResource(owner, syncOnly, preserveIds)

    private fun applyResource(owner: SceneObject, syncOnly: Boolean, forEditor: Boolean) {
        if (forEditor && base != null) {
            PrefabEvaluator.mountForEditing(owner, this)
            return
        }
        val previousSource = owner.sceneSource
        val previousSourceOverride = owner.isSceneSourceOverridden
        val previousSyncOnly = owner.deferredSyncOnly
        val previousDeferredOps = owner.unresolvedOps?.toList()
        if (base != null && owner.sceneSource?.location != base) {
            owner.deferredSyncOnly = syncOnly
            owner.setSceneSource(SceneSource(base))
        }
        if (ops.isEmpty()) return
        try {
            val shouldRemapSelf = !forEditor && base == null
            Application(
                anchor = owner.address,
                scene = owner.scene,
                syncOnly = syncOnly,
                remapSelf = shouldRemapSelf,
            ).applyOps(owner, ops)
        } catch (failure: Exception) {
            if (base != null && owner.sceneSource != previousSource) {
                owner.unresolvedOps = previousDeferredOps
                owner.deferredSyncOnly = previousSyncOnly
                owner.setSceneSourceState(previousSource, overridden = previousSourceOverride)
            }
            throw failure
        }
    }

    companion object {
        const val EXTENSION = ".prefab"

        fun empty(): ScenePrefab = ScenePrefab()

        fun of(base: String? = null, ops: List<PrefabOp> = emptyList()): ScenePrefab =
            ScenePrefab(base?.takeIf(String::isNotBlank), ops.toList())

        internal fun pendingModel(ops: List<PrefabOp>): ScenePrefab =
            ScenePrefab(base = null, ops = ops, pending = true)

        internal fun isBinaryNbt(bytes: ByteArray): Boolean =
            bytes.firstOrNull() == Tag.TAG_COMPOUND && bytes.getOrNull(1) == 0.toByte()

        fun read(input: InputStream): ScenePrefab = read(input.readBytes())

        internal fun read(bytes: ByteArray): ScenePrefab {
            if (bytes.isEmpty()) return empty()
            val tag = if (isBinaryNbt(bytes)) {
                DataInputStream(bytes.inputStream()).use(NbtIo::read)
            } else {
                TagParser.parseTag(bytes.decodeToString().removePrefix("\uFEFF"))
            }
            return readTag(tag)
        }

        internal fun readTag(tag: CompoundTag): ScenePrefab {
            require(tag.allKeys.all { it == "base" || it == "ops" }) { "Unsupported prefab format" }
            return NBTFormat.deserialize(serializer(), tag)
        }

        fun capture(owner: SceneObject): ScenePrefab {
            check(!owner.isRemoved && !owner.scene.isClosed) { "Cannot capture a removed scene object" }
            val baseLocation = owner.sceneSource?.location
            val ops = PrefabOverrides.captureOps(owner)
            return ScenePrefab(baseLocation, SceneAddressRewriter.normalizeInternalAddresses(owner, ops))
        }

        internal fun branch(root: SceneObject, projection: ComponentProjection = ComponentProjection.CONFIGURATION): ScenePrefab =
            of(root.sceneSource?.location, PrefabOverrides.captureOps(root, projection))
                .placed(root.localTransform, root.enabled)

        internal fun insert(parent: SceneObject, name: String, prefab: ScenePrefab, syncOnly: Boolean) = parent.scene.loadComponents {
            requireUniqueName(parent.children, name)
            val ops = prefab.insertOps(emptyList(), name)
            Application(
                anchor = parent.address.child(name),
                scene = parent.scene,
                syncOnly = syncOnly,
                remapSelf = prefab.base == null,
            ).applyOps(parent, ops, createdRootPath = listOf(name))
        }
    }

    private class Application(
        private val anchor: SceneAddress,
        private val scene: Scene,
        private val syncOnly: Boolean,
        private val remapSelf: Boolean = false,
    ) {
        fun applyOps(
            owner: SceneObject,
            ops: List<PrefabOp>,
            createdRootPath: List<String>? = null,
        ) {
            val nodesByPath = HashMap<List<String>, SceneObject>().apply {
                put(emptyList(), owner)
            }

            val rollback = ArrayDeque<() -> Unit>()
            data class Write(val node: SceneObject, val id: UUID, val value: SceneComponentData.Value, val section: CompoundTag?)
            val pendingComponentWrites = ArrayList<Write>()
            val pendingActivations = ArrayList<SceneObject>()
            val attemptedSourceMounts = Collections.newSetFromMap(IdentityHashMap<SceneObject, Boolean>())

            fun resolveAndMount(start: SceneObject, rel: List<String>): SceneObject? {
                var current = start
                for (segment in rel) {
                    if (current.sceneSource != null && !current.sourceReady && attemptedSourceMounts.add(current)) {
                        current.mountSceneSource()
                    }
                    current = current.child(segment) ?: return null
                }
                return current
            }

            fun lookupTarget(path: List<String>): SceneObject? {
                nodesByPath[path]?.let { return it }
                if (createdRootPath != null) {
                    if (path.size < createdRootPath.size) return null
                    val branchRoot = nodesByPath[createdRootPath] ?: return null
                    val rel = path.subList(createdRootPath.size, path.size)
                    return resolveAndMount(branchRoot, rel)?.also { nodesByPath[path] = it }
                }
                return resolveAndMount(owner, path)?.also { nodesByPath[path] = it }
            }

            fun lookupOverrideTarget(path: List<String>, operation: String): SceneObject? {
                lookupTarget(path)?.let { return it }
                require(owner.sceneSource != null) { "Cannot resolve prefab override $path under ${owner.address}" }
                if (owner.sourceReady) {
                    HollowEngine.LOGGER.warn("Dropping {} for missing node {} under '{}'", operation, path, owner.name)
                }
                return null
            }

            fun updateSource(node: SceneObject, source: SceneSource?, explicit: Boolean = false) {
                if (node.sceneSource == source && (!explicit || !node.isImported || node.isSceneSourceOverridden)) return
                val previous = node.sceneSource
                val wasOverridden = node.isSceneSourceOverridden
                val previousSyncOnly = node.deferredSyncOnly
                rollback.addFirst {
                    node.deferredSyncOnly = previousSyncOnly
                    node.setSceneSourceState(previous, overridden = wasOverridden)
                }
                node.deferredSyncOnly = syncOnly
                if (explicit) node.setSceneSourceOverride(source)
                else node.setSceneSource(source)
            }

            try {
                scene.loadComponents {
                    for (op in ops) {
                        when (op) {
                            is PrefabOp.AddNode -> {
                                val parentPath = op.parent
                                val name = op.name
                                require(name.isNotBlank()) { "Invalid or blank prefab node name '$name'" }
                                val parentNode = requireNotNull(lookupTarget(parentPath)) {
                                    "Cannot resolve parent $parentPath for prefab node '$name'"
                                }
                                val fullPath = parentPath + name
                                val existing = parentNode.child(name)
                                require(existing == null || !existing.isImported) {
                                    "Prefab name '$name' conflicts with an imported child"
                                }
                                val node = existing ?: parentNode.create(name).also { created ->
                                    rollback.addFirst(created::remove)
                                }
                                op.pose?.let { raw ->
                                    val pose = requireNotNull(SceneTransformSerializer.readPose(raw)) { "Invalid prefab pose" }
                                    val previousPose = TrsTransformF().set(node.localTransform)
                                    rollback.addFirst {
                                        node.localTransform.set(previousPose)
                                    }
                                    node.localTransform.set(pose)
                                }
                                if (node.enabled != op.enabled) {
                                    if (op.enabled) pendingActivations += node
                                    else {
                                        val previous = node.enabled
                                        rollback.addFirst { node.enabled = previous }
                                        node.enabled = false
                                    }
                                }
                                op.source?.let { updateSource(node, SceneSource(it)) }
                                nodesByPath[fullPath] = node
                            }

                            is PrefabOp.SetPose -> {
                                val node = lookupOverrideTarget(op.path, "SetPose") ?: continue
                                val pose = requireNotNull(SceneTransformSerializer.readPose(op.pose)) { "Invalid prefab pose" }
                                val previousPose = TrsTransformF().set(node.localTransform)
                                rollback.addFirst {
                                    node.localTransform.set(previousPose)
                                }
                                node.localTransform.set(pose)
                            }

                            is PrefabOp.SetEnabled -> {
                                val node = lookupOverrideTarget(op.path, "SetEnabled") ?: continue
                                if (node.enabled != op.enabled) {
                                    if (op.enabled) pendingActivations += node
                                    else {
                                        val previous = node.enabled
                                        rollback.addFirst { node.enabled = previous }
                                        node.enabled = false
                                    }
                                }
                            }

                            is PrefabOp.SetComponent -> {
                                val node = lookupOverrideTarget(op.path, "SetComponent") ?: continue
                                val entryTag = if (remapSelf) {
                                    op.component.copy().also { copy ->
                                        SceneAddressRewriter.remapSelfAddresses(copy, anchor)
                                    }
                                } else {
                                    op.component
                                }
                                val value = SceneComponentData.readPrefab(entryTag, copyPayload = !remapSelf, side = node.scene.context.side)
                                SceneComponentData.validatePrefab(node, op.id, value)
                                if (syncOnly) require(SceneComponentData.synced(value.data)) {
                                    "Component cannot be edited over the network"
                                }
                                val section = if (syncOnly) null else entryTag.get("state") as? CompoundTag
                                pendingComponentWrites += Write(node, op.id, value, section)
                            }

                            is PrefabOp.RemoveComponent -> {
                                val node = lookupTarget(op.path) ?: continue
                                val prev = node.component(op.id)?.let { SceneComponentData.Value(it, node.componentEnabled(op.id)) }
                                val wasRemovedDefault = node.removedDefaults?.contains(op.id) == true
                                rollback.addFirst {
                                    if (prev != null) SceneComponentData.put(node, op.id, prev)
                                    if (!wasRemovedDefault) {
                                        node.removedDefaults?.let { set ->
                                            if (set.remove(op.id) && set.isEmpty()) node.removedDefaults = null
                                        }
                                    }
                                }
                                node.detach(op.id)
                            }

                            is PrefabOp.SetSource -> {
                                val node = lookupOverrideTarget(op.path, "SetSource") ?: continue
                                if (!node.isSynthetic) {
                                    val nextSource = op.source?.takeIf(String::isNotBlank)?.let(::SceneSource)
                                    if (nextSource != null && nextSource != node.sceneSource && node.hasSourceCycle(nextSource)) continue
                                    updateSource(node, nextSource, explicit = true)
                                }
                            }
                        }
                    }

                    for ((node, id, value, section) in pendingComponentWrites) {
                        val previous = node.component(id)?.let { SceneComponentData.Value(it, node.componentEnabled(id)) }
                        rollback.addFirst {
                            if (previous == null) node.detach(id) else SceneComponentData.put(node, id, previous)
                        }
                        SceneComponentData.put(node, id, value)
                        if (section != null) {
                            val component = node.component(id) as? Component ?: continue
                            scene.extensionOrNull<ComponentLoad>()?.restore(component, section)
                        }
                    }
                    for (node in pendingActivations) {
                        val previous = node.enabled
                        rollback.addFirst { node.enabled = previous }
                        node.enabled = true
                    }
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
}
