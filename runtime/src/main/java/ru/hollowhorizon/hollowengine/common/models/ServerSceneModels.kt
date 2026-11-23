package ru.hollowhorizon.hollowengine.common.models

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderAssets
import ru.hollowhorizon.hollowengine.common.scene.*
import java.nio.charset.StandardCharsets
import java.util.*

internal fun rigComponentId(rigId: String): UUID =
    UUID.nameUUIDFromBytes(rigId.toByteArray(StandardCharsets.UTF_8))

internal fun assetMeshComponentId(primitiveIndex: Int): UUID =
    UUID.nameUUIDFromBytes("hollowengine:asset_mesh:$primitiveIndex".toByteArray(StandardCharsets.UTF_8))

internal fun defaultItemSlotsFor(boneName: String): List<Any> = when (boneName) {
    "RightHandItem" -> listOf(ItemSlot(slot = RigItemSlot.MAINHAND))
    "LeftHandItem" -> listOf(ItemSlot(slot = RigItemSlot.OFFHAND))
    else -> emptyList()
}

internal fun collectModelDefaultComponents(
    root: SceneObject,
    instance: ModelSceneInstance,
    assetId: String,
    rig: ModelRig,
): Sequence<Pair<SceneObject, List<Pair<UUID, Any>>>> =
    sequenceOf(root to rig.attachments.map { rigComponentId(it.rigId) to it }) +
        instance.poseNodesByIndex.values.asSequence().map { node ->
            val list = ArrayList<Pair<UUID, Any>>()
            val definition = node.source as NodeDefinition
            val bone = rig.bone(node.poseName)
            definition.mesh?.primitives?.forEachIndexed { index, primitive ->
                val materialName = bone?.material ?: primitive.material.name
                val material = if (materialName.isNotEmpty()) MaterialRef.Model(materialName) else MaterialRef.Default
                list += assetMeshComponentId(index) to Mesh(
                    source = MeshSource.Asset(assetId, node.poseName, index),
                    material = material,
                )
            }
            val specs = bone?.attachments ?: defaultItemSlotsFor(node.poseName)
            for (spec in specs) list += rigComponentId(spec.rigId) to spec
            node to list
        }

/**
 * Server-side lifecycle for [ModelArmature]: binds prefab-imported bone nodes to the shared binary [Model] asset
 * and legacy `.rig` bones without overwriting prefab-owned nodes or default components.
 */
internal class ServerModelArmature(
    private val owner: SceneObject,
    private var spec: ModelArmature,
) : ComponentLifecycle, ArmatureLifecycle {
    private var active = false
    private var removed = false
    private var instance: ModelSceneInstance? = null

    override fun activate() {
        active = true
        if (!removed && !owner.isRemoved && !owner.scene.isClosed) {
            owner.scene.defer(::mount)
        }
    }

    override fun change(value: Any) {
        val next = value as? ModelArmature ?: return
        if (next.model == spec.model) return
        spec = next
        if (active && !removed && !owner.isRemoved && !owner.scene.isClosed) {
            owner.scene.defer(::mount)
        }
    }

    override fun suspend() {
        active = false
    }

    override fun remove() {
        active = false
        removed = true
        instance = null
        owner.hasMountedModel = false
    }

    override fun syncArmatureAfterPrefabReload() {
        if (!active || removed || owner.isRemoved || owner.scene.isClosed) return
        mount()
    }

    private fun mount() {
        if (!active || removed || owner.isRemoved || owner.scene.isClosed) return
        if (spec.model.isNotBlank() && owner.physicalParent?.hasSourceCycle(SceneSource(spec.model)) == true) {
            HollowEngine.LOGGER.warn("Skipping recursive model armature '{}' under '{}'", spec.model, owner.name)
            return
        }
        val asset = ServerSceneModels.resolveModel(spec.model)
        if (asset == null) {
            HollowEngine.LOGGER.warn("Could not load model '{}' for server scene node '{}'", spec.model, owner.name)
            return
        }
        val existing = instance?.takeUnless { it.root.isRemoved }
        val mounted = if (existing != null) {
            existing.reload(asset)
            existing
        } else {
            ModelSceneInstance.mount(owner, asset).also { instance = it }
        }
        val rig = if (spec.model.isBlank()) ModelRig.EMPTY else ServerColliderAssets.of(spec.model).rig
        mounted.setRigBones(rig)
        owner.hasMountedModel = true
    }
}

/** Resolves authored bone targets and mounts server-side model sources without client render allocations. */
internal object ServerSceneModels {
    fun prepare(root: SceneObject, target: SceneAddress) {
        val attempted = HashSet<UUID>()
        while (true) {
            val existing = root.scene.resolve(target)
            val currentMount =
                existing?.let { generateSequence(it) { node -> node.parent }.firstOrNull(SceneObject::isModelMount) }
            if (existing != null && currentMount == null) return
            val entries = root.sceneModels(includeDisabled = true)
            val entry = entries.firstOrNull { candidate ->
                val binding = candidate.binding
                if (binding == null) {
                    candidate.owner.createdId == target.instanceId && !candidate.owner.sourceReady
                } else {
                    val mountId = modelMountId(candidate.id, candidate.model)
                    mountId == (currentMount?.createdId ?: target.instanceId) || SceneTreeData.hasMountTarget(
                        candidate.owner, modelMountId(binding, candidate.model), target.instanceId,
                    )
                }
            }
            if (entry != null) {
                if (existing != null && entry.binding != null) return
                val attemptKey = if (entry.binding != null) modelMountId(entry.id, entry.model) else entry.id
                if (!attempted.add(attemptKey) || !mountEntry(entry)) return
                if (root.scene.resolve(target) != null || attemptKey == target.instanceId) return
                continue
            }
            if (currentMount != null) {
                currentMount.remove()
                return
            }
            val nextParent = entries.firstOrNull { candidate ->
                val binding = candidate.binding ?: return@firstOrNull false
                val owner = candidate.owner
                val id = modelMountId(candidate.id, candidate.model)
                val mountKey = modelMountId(binding, candidate.model).toString()
                id !in attempted && owner.scene.resolve(SceneAddress(id)) == null && owner.mounts?.contains(mountKey) == true
            } ?: return
            if (!attempted.add(modelMountId(nextParent.id, nextParent.model)) || !mountEntry(nextParent)) return
        }
    }

    fun pruneStaleMounts(entity: Entity, root: SceneObject) {
        val valid = root.sceneModels(includeDisabled = true).mapNotNullTo(HashSet()) { entry ->
            val binding = entry.binding ?: return@mapNotNullTo null
            entry.owner to modelMountId(binding, entry.model)
        }

        fun walk(node: SceneObject) {
            for (child in node.children.toList()) {
                val key = child.modelMountKey
                if (key != null) {
                    if (node to key !in valid) child.remove() else walk(child)
                } else {
                    walk(child)
                }
            }
            val pending = node.mounts ?: return
            val keepKeys = valid.filter { it.first === node }.map { it.second.toString() }.toSet()
            var changed = false
            for (key in pending.allKeys.toList()) {
                if (key !in keepKeys) {
                    pending.remove(key)
                    changed = true
                }
            }
            if (pending.isEmpty) node.mounts = null
            if (changed) node.markBranchChanged()
        }
        walk(root)
    }

    internal fun resolveModel(location: String): Model? =
        if (location.isBlank()) Model.EMPTY
        else ModelPrefabImporter.testModelResolver?.invoke(location) ?: ServerModelAnimationMetadata.model(location)

    private fun mountEntry(entry: SceneModelRef): Boolean {
        val owner = entry.owner
        val binding = entry.binding
        if (binding == null) {
            if (!owner.sourceReady && owner.sceneSource != null) {
                owner.reloadSceneSource()
            }
            return owner.sourceReady
        }

        if (owner.hasSourceCycle(SceneSource(entry.model))) {
            HollowEngine.LOGGER.warn("Skipping recursive model mount '{}' under '{}'", entry.model, owner.name)
            return false
        }
        val id = modelMountId(entry.id, entry.model)
        owner.scene.resolve(SceneAddress(id))?.let { stale ->
            SceneTreeData.retainMountForReload(stale)
            stale.remove()
        }
        val asset = resolveModel(entry.model) ?: return false
        val mount = owner.createModelMount("geometry", id, modelMountId(binding, entry.model), asset = entry.model)
        try {
            val instance = ModelSceneInstance.mount(mount, asset)
            val rig = ServerColliderAssets.of(entry.model).rig.overlay(entry.rig)
            instance.setRigBones(rig)
            rebindDefaults(mount, instance, entry.model, rig, emptyMap())
            SceneTreeData.activateMount(mount, syncOnly = false)
            return true
        } catch (failure: Exception) {
            if (!mount.isRemoved) mount.remove()
            throw failure
        }
    }

    private fun rebindDefaults(
        root: SceneObject,
        instance: ModelSceneInstance,
        assetId: String,
        rig: ModelRig,
        previous: Map<SceneObject, Set<UUID>>,
    ): Map<SceneObject, Set<UUID>> {
        val retained = LinkedHashMap<SceneObject, Set<UUID>>()
        for ((node, entries) in collectModelDefaultComponents(root, instance, assetId, rig)) {
            if (entries.isEmpty() || node.isRemoved) continue
            val ids = LinkedHashSet<UUID>()
            for ((id, component) in entries) {
                if (!node.accepts(component)) continue
                node.setDefaultComponent(id, component)
                ids += id
            }
            if (ids.isNotEmpty()) retained[node] = ids
        }
        for ((node, ids) in previous) {
            if (!node.isRemoved) {
                val keep = retained[node].orEmpty()
                for (id in ids) if (id !in keep) node.removeDefaultComponent(id)
            }
        }
        return retained
    }
}
