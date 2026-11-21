package ru.hollowhorizon.hollowengine.common.models

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.common.attachments.binding.ModelNodeEntry
import ru.hollowhorizon.hollowengine.common.attachments.binding.ROOT_COMPONENT_ID
import ru.hollowhorizon.hollowengine.common.attachments.binding.modelMountId
import ru.hollowhorizon.hollowengine.common.attachments.binding.modelNodes
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderAssets
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.scene.SceneTreeData
import ru.hollowhorizon.hollowengine.common.scene.accepts
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import java.util.*

/** Resolves an authored bone target without allocating client render resources. */
internal object ServerSceneModels {
    fun prepare(entity: Entity, root: SceneObject, target: SceneAddress) {
        val attempted = HashSet<UUID>()
        while (true) {
            val existing = root.scene.resolve(target)
            val currentMount =
                existing?.let { generateSequence(it) { node -> node.parent }.firstOrNull(SceneObject::isModelMount) }
            if (existing != null && currentMount == null) return
            val entries = entity.modelNodes(includeDisabled = true)
            val entry = entries.firstOrNull {
                val mountId = modelMountId(it.nodeId, it.model.model)
                mountId == (currentMount?.createdId ?: target.instanceId) || SceneTreeData.hasMountTarget(
                    it.owner ?: root, modelMountId(it.binding ?: ROOT_COMPONENT_ID, it.model.model), target.instanceId,
                )
            }
            if (entry != null) {
                if (existing != null) return
                val mountId = modelMountId(entry.nodeId, entry.model.model)
                if (!attempted.add(mountId) || !mountEntry(root, entry)) return
                if (root.scene.resolve(target) != null || mountId == target.instanceId) return
                continue
            }
            if (currentMount != null) {
                currentMount.remove()
                return
            }
            val nextParent = entries.firstOrNull { candidate ->
                val owner = candidate.owner ?: root
                val id = modelMountId(candidate.nodeId, candidate.model.model)
                val mountKey = modelMountId(candidate.binding ?: ROOT_COMPONENT_ID, candidate.model.model).toString()
                id !in attempted && owner.scene.resolve(SceneAddress(id)) == null && owner.mounts?.contains(mountKey) == true
            } ?: return
            if (!attempted.add(modelMountId(nextParent.nodeId, nextParent.model.model)) || !mountEntry(root, nextParent)) return
        }
    }

    fun pruneStaleMounts(entity: Entity, root: SceneObject) {
        val valid = entity.modelNodes(includeDisabled = true).mapTo(HashSet()) { entry ->
            (entry.owner ?: root) to modelMountId(entry.binding ?: ROOT_COMPONENT_ID, entry.model.model)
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

    private fun mountEntry(root: SceneObject, entry: ModelNodeEntry): Boolean {
        val owner = entry.owner ?: root
        val spec = entry.model
        if (owner.hasSourceCycle(SceneSource.Model(spec.model))) {
            HollowEngine.LOGGER.warn("Skipping recursive model mount '{}' under '{}'", spec.model, owner.name)
            return false
        }
        val id = modelMountId(entry.nodeId, spec.model)
        owner.scene.resolve(SceneAddress(id))?.let { stale ->
            SceneTreeData.retainMountForReload(stale)
            stale.remove()
        }
        val asset = if (spec.isEmpty) Model.EMPTY else ServerModelAnimationMetadata.model(spec.model) ?: return false
        val mount = owner.createModelMount("geometry", id, modelMountId(entry.binding ?: ROOT_COMPONENT_ID, spec.model), asset = spec.model)
        try {
            val instance = ModelSceneInstance.mount(mount, asset)
            val rig = ServerColliderAssets.of(spec.model).rig.overlay(spec.rig)
            instance.setRigBones(rig)
            bind(mount, rig.attachments)
            for (bone in instance.poseNodes) {
                if (!bone.isSynthetic) bind(bone, rig.bone(bone.poseName)?.attachments.orEmpty())
            }
            SceneTreeData.activateMount(mount, syncOnly = false)
            return true
        } catch (failure: Exception) {
            if (!mount.isRemoved) mount.remove()
            throw failure
        }
    }

    private fun bind(owner: SceneObject, specs: List<Any>) {
        for (spec in specs) {
            if (spec !is Sound && spec !is Decal && spec !is VfxComponent) continue
            if (!owner.accepts(spec)) continue
            val id = UUID.nameUUIDFromBytes(spec.rigId.encodeToByteArray())
            owner.setDefaultComponent(id, spec)
        }
    }
}
