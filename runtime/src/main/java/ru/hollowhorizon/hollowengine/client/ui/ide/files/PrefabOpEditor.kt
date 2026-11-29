package ru.hollowhorizon.hollowengine.client.ui.ide.files

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*

/** Editor-side manipulation helpers for explicit [PrefabOp] lists on open prefab documents. */
internal object PrefabOpEditor {
    fun relativePath(root: SceneObject, node: SceneObject): List<ScenePathSegment> =
        SceneAddressRewriter.relativePath(root, node)

    fun applySceneEdit(prefab: ScenePrefab, root: SceneObject, edit: SceneEdit): ScenePrefab {
        val targetNode = root.resolveEditTarget(edit.target) ?: return prefab
        val path = relativePath(root, targetNode)
        return when (edit) {
            is SceneEdit.Source -> if (targetNode === root) {
                prefab.withBase(edit.after?.location)
            } else {
                setSource(prefab, targetNode, path, edit.after?.location)
            }

            is SceneEdit.Pose -> {
                val after = edit.after ?: return resetPose(prefab, path)
                setPoseTag(prefab, path, after)
            }

            is SceneEdit.Enable -> setEnabled(prefab, path, edit.after)

            is SceneEdit.Component -> {
                val after = edit.after
                if (after != null) setComponent(prefab, path, edit.id, after)
                else removeComponent(prefab, targetNode, path, edit.id)
            }

            is SceneEdit.Branch -> {
                if (edit.after == null) {
                    val childNode = targetNode.scene.resolve(SceneAddress(edit.id))
                    val childPath = childNode?.let { relativePath(root, it) }
                    removeNode(prefab, edit.id, childPath)
                } else {
                    val payload = SceneTreeData.readPayload(edit.after)
                    val childName = payload.name.orEmpty()
                    val nestedSource = payload.base
                    val pose = payload.pose?.let(SceneTreeData::writePose)
                    val enabled = payload.enabled ?: true
                    val createdOp: PrefabOp = if (nestedSource != null) {
                        PrefabOp.MountPrefab(path, childName, nestedSource.location, pose, enabled, edit.id)
                    } else {
                        PrefabOp.AddNode(path, childName, pose, enabled, edit.id)
                    }
                    val childFullPath = path + ScenePathSegment(childName, 1)
                    val collected = ArrayList<PrefabOp>(1 + payload.ops.size)
                    collected += createdOp
                    payload.ops.mapTo(collected) { it.replacePathPrefix(emptyList(), childFullPath) }
                    prefab.withOps(prefab.ops + collected)
                }
            }

            is SceneEdit.Rename -> {
                val id = targetNode.createdId ?: return prefab
                if (targetNode === root) return prefab
                renameNode(prefab, path, id, edit.after)
            }

            is SceneEdit.Move -> {
                val id = targetNode.createdId ?: return prefab
                if (targetNode === root) return prefab
                val newParent = root.resolveEditTarget(edit.after) ?: return prefab
                moveNode(prefab, path, relativePath(root, newParent), id, targetNode.name)
            }
        }
    }

    fun setPose(prefab: ScenePrefab, path: List<ScenePathSegment>, pose: TrsTransformF): ScenePrefab =
        setPoseTag(prefab, path, SceneTreeData.writePose(pose))

    private fun setPoseTag(prefab: ScenePrefab, path: List<ScenePathSegment>, poseTag: CompoundTag): ScenePrefab =
        setOp(prefab, PrefabOp.SetPose(path, poseTag)) { it is PrefabOp.SetPose && it.path == path }

    fun setEnabled(prefab: ScenePrefab, path: List<ScenePathSegment>, enabled: Boolean): ScenePrefab =
        setOp(prefab, PrefabOp.SetEnabled(path, enabled)) { it is PrefabOp.SetEnabled && it.path == path }

    fun setSource(
        prefab: ScenePrefab,
        targetNode: SceneObject,
        path: List<ScenePathSegment>,
        source: String?,
    ): ScenePrefab {
        val normalized = source?.takeIf(String::isNotBlank)
        val createdId = targetNode.createdId
        val hasCreationOp = createdId != null && prefab.ops.any {
            (it is PrefabOp.AddNode && it.id == createdId) || (it is PrefabOp.MountPrefab && it.id == createdId)
        }
        if (hasCreationOp) {
            val updated = prefab.ops.mapNotNull { op ->
                when {
                    op is PrefabOp.SetSource && op.path == path -> null
                    op is PrefabOp.AddNode && op.id == createdId && normalized != null -> PrefabOp.MountPrefab(
                        op.parent,
                        op.name,
                        normalized,
                        op.pose,
                        op.enabled,
                        op.id
                    )

                    op is PrefabOp.MountPrefab && op.id == createdId && normalized != null -> op.copy(prefab = normalized)
                    op is PrefabOp.MountPrefab && op.id == createdId -> PrefabOp.AddNode(
                        op.parent,
                        op.name,
                        op.pose,
                        op.enabled,
                        op.id
                    )

                    else -> op
                }
            }
            return prefab.withOps(updated)
        }
        return setOp(prefab, PrefabOp.SetSource(path, normalized)) {
            it is PrefabOp.SetSource && it.path == path
        }
    }

    fun setComponent(prefab: ScenePrefab, path: List<ScenePathSegment>, id: UUID, encoded: CompoundTag): ScenePrefab {
        val cleaned = prefab.ops.filterNot {
            (it is PrefabOp.SetComponent && it.path == path && it.id == id) || (it is PrefabOp.RemoveComponent && it.path == path && it.id == id)
        }
        return prefab.withOps(cleaned + PrefabOp.SetComponent(path, id, encoded.copy()))
    }

    fun removeComponent(
        prefab: ScenePrefab,
        targetNode: SceneObject,
        path: List<ScenePathSegment>,
        id: UUID,
    ): ScenePrefab {
        val hadOwnAdd = prefab.ops.any { it is PrefabOp.SetComponent && it.path == path && it.id == id }
        val hadInherited = targetNode.defaultComponentEntry(id) != null
        val withoutSet = prefab.ops.filterNot { it is PrefabOp.SetComponent && it.path == path && it.id == id }
        val nextOps = if (hadInherited || !hadOwnAdd) {
            withoutSet + PrefabOp.RemoveComponent(path, id)
        } else {
            withoutSet
        }
        return prefab.withOps(nextOps)
    }

    fun addNode(
        prefab: ScenePrefab,
        parentPath: List<ScenePathSegment>,
        id: UUID,
        name: String,
        pose: TrsTransformF? = null,
        enabled: Boolean = true,
    ): ScenePrefab = prefab.withOp(
        PrefabOp.AddNode(parentPath, name, pose?.let(SceneTreeData::writePose), enabled, id),
    )

    fun renameNode(
        prefab: ScenePrefab,
        oldPath: List<ScenePathSegment>,
        id: UUID,
        newName: String,
    ): ScenePrefab {
        val newPrefix = oldPath.dropLast(1) + ScenePathSegment(newName, 1)
        val updated = prefab.ops.map { op ->
            when {
                op is PrefabOp.AddNode && op.id == id -> op.copy(name = newName)
                op is PrefabOp.MountPrefab && op.id == id -> op.copy(name = newName)
                else -> op.replacePathPrefix(oldPath, newPrefix)
            }
        }
        return prefab.withOps(updated)
    }

    fun moveNode(
        prefab: ScenePrefab,
        oldPath: List<ScenePathSegment>,
        newParentPath: List<ScenePathSegment>,
        id: UUID,
        name: String,
    ): ScenePrefab {
        val newPrefix = newParentPath + ScenePathSegment(name, 1)
        val updated = prefab.ops.map { op ->
            when {
                op is PrefabOp.AddNode && op.id == id -> op.copy(parent = newParentPath)
                op is PrefabOp.MountPrefab && op.id == id -> op.copy(parent = newParentPath)
                else -> op.replacePathPrefix(oldPath, newPrefix)
            }
        }
        return prefab.withOps(updated)
    }

    fun removeNode(prefab: ScenePrefab, id: UUID, path: List<ScenePathSegment>?): ScenePrefab = prefab.withOps(
        prefab.ops.filterNot { op ->
            (op is PrefabOp.AddNode && op.id == id) || (op is PrefabOp.MountPrefab && op.id == id) || (path != null && op.affectsSubtree(
                path
            ))
        },
    )

    fun resetPose(prefab: ScenePrefab, path: List<ScenePathSegment>): ScenePrefab =
        prefab.withOps(prefab.ops.filterNot { it is PrefabOp.SetPose && it.path == path })

    fun resetEnabled(prefab: ScenePrefab, path: List<ScenePathSegment>): ScenePrefab =
        prefab.withOps(prefab.ops.filterNot { it is PrefabOp.SetEnabled && it.path == path })

    fun resetComponent(prefab: ScenePrefab, path: List<ScenePathSegment>, id: UUID): ScenePrefab = prefab.withOps(
        prefab.ops.filterNot {
            (it is PrefabOp.SetComponent && it.path == path && it.id == id) || (it is PrefabOp.RemoveComponent && it.path == path && it.id == id)
        },
    )

    fun removeOp(prefab: ScenePrefab, index: Int): ScenePrefab {
        if (index !in prefab.ops.indices) return prefab
        return prefab.withOps(prefab.ops.filterIndexed { i, _ -> i != index })
    }

    fun rebindOp(prefab: ScenePrefab, index: Int, newPath: List<ScenePathSegment>): ScenePrefab {
        val op = prefab.ops.getOrNull(index) ?: return prefab
        val rebound = op.reroot(newPath)
        return prefab.withOps(prefab.ops.mapIndexed { i, existing -> if (i == index) rebound else existing })
    }

    private inline fun setOp(prefab: ScenePrefab, next: PrefabOp, match: (PrefabOp) -> Boolean): ScenePrefab =
        prefab.withOps(prefab.ops.filterNot(match) + next)
}
