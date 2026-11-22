package ru.hollowhorizon.hollowengine.common.models

import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.common.colliders.ServerColliderAssets
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import java.util.*

/** Resolves an authored bone target without allocating client render resources. */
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

    private fun mountEntry(entry: SceneModelRef): Boolean {
        val owner = entry.owner
        val binding = entry.binding
        if (binding == null) {
            if (owner.physicalParent?.hasSourceCycle(SceneSource.Model(entry.model)) == true) {
                HollowEngine.LOGGER.warn("Skipping recursive model source '{}' under '{}'", entry.model, owner.name)
                return false
            }
            val asset =
                if (entry.isEmpty) Model.EMPTY else ServerModelAnimationMetadata.model(entry.model) ?: return false
            val instance = ModelSceneInstance.mount(owner, asset)
            val rig = ServerColliderAssets.of(entry.model).rig
            instance.setRigBones(rig)
            bind(owner, rig.attachments)
            for (bone in instance.poseNodes) {
                if (!bone.isSynthetic) bind(bone, rig.bone(bone.poseName)?.attachments.orEmpty())
            }
            owner.sourceReady = true
            SceneTreeData.applyDeferredOverrides(owner, syncOnly = false)
            return true
        }

        if (owner.hasSourceCycle(SceneSource.Model(entry.model))) {
            HollowEngine.LOGGER.warn("Skipping recursive model mount '{}' under '{}'", entry.model, owner.name)
            return false
        }
        val id = modelMountId(entry.id, entry.model)
        owner.scene.resolve(SceneAddress(id))?.let { stale ->
            SceneTreeData.retainMountForReload(stale)
            stale.remove()
        }
        val asset = if (entry.isEmpty) Model.EMPTY else ServerModelAnimationMetadata.model(entry.model) ?: return false
        val mount = owner.createModelMount("geometry", id, modelMountId(binding, entry.model), asset = entry.model)
        try {
            val instance = ModelSceneInstance.mount(mount, asset)
            val rig = ServerColliderAssets.of(entry.model).rig.overlay(entry.rig)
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
