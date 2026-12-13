package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import java.util.*

internal object PrefabOpEditor {
    fun relativePath(root: SceneObject, node: SceneObject): List<String> =
        SceneAddressRewriter.relativePath(root, node)

    fun applySceneEdit(prefab: ScenePrefab, root: SceneObject, edit: SceneEdit): ScenePrefab {
        val targetNode = root.resolveEditTarget(edit.target) ?: return prefab
        val path = relativePath(root, targetNode)
        return when (edit) {
            is SceneEdit.Source -> if (targetNode === root) {
                prefab.withBase(edit.after?.location)
            } else {
                setSource(prefab, path, edit.after?.location)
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
                    removeNode(prefab, path + edit.name)
                } else {
                    val payload = SceneTreeData.readPayload(edit.after)
                    val childName = payload.name.orEmpty().ifBlank { edit.name }
                    val pose = payload.pose?.let(SceneTreeData::writePose)
                    val enabled = payload.enabled ?: true
                    val childFullPath = path + childName
                    val collected = ArrayList<PrefabOp>(1 + payload.ops.size)
                    collected += PrefabOp.AddNode(path, childName, pose, enabled, payload.base?.location)
                    payload.ops.mapTo(collected) { it.replacePathPrefix(emptyList(), childFullPath) }
                    prefab.withOps(prefab.ops + collected)
                }
            }

            is SceneEdit.Rename -> {
                if (targetNode.isImported || targetNode === root) return prefab
                renameNode(prefab, path, edit.after)
            }

            is SceneEdit.Move -> {
                if (targetNode.isImported || targetNode === root) return prefab
                val newParent = root.resolveEditTarget(edit.after) ?: return prefab
                moveNode(prefab, path, relativePath(root, newParent), targetNode.name)
            }
        }
    }

    fun setPose(prefab: ScenePrefab, path: List<String>, pose: TrsTransformF): ScenePrefab =
        setPoseTag(prefab, path, SceneTreeData.writePose(pose))

    private fun setPoseTag(prefab: ScenePrefab, path: List<String>, poseTag: CompoundTag): ScenePrefab =
        setOp(prefab, PrefabOp.SetPose(path, poseTag)) { it is PrefabOp.SetPose && it.path == path }

    fun setEnabled(prefab: ScenePrefab, path: List<String>, enabled: Boolean): ScenePrefab =
        setOp(prefab, PrefabOp.SetEnabled(path, enabled)) { it is PrefabOp.SetEnabled && it.path == path }

    fun setSource(
        prefab: ScenePrefab,
        path: List<String>,
        source: String?,
    ): ScenePrefab {
        val normalized = source?.takeIf(String::isNotBlank)
        val hasCreationOp = path.isNotEmpty() && prefab.ops.any {
            it is PrefabOp.AddNode && it.parent + it.name == path
        }
        if (hasCreationOp) {
            val updated = prefab.ops.mapNotNull { op ->
                when {
                    op is PrefabOp.SetSource && op.path == path -> null
                    op is PrefabOp.AddNode && op.parent + op.name == path -> op.copy(source = normalized)
                    else -> op
                }
            }
            return prefab.withOps(updated)
        }
        return setOp(prefab, PrefabOp.SetSource(path, normalized)) {
            it is PrefabOp.SetSource && it.path == path
        }
    }

    fun setComponent(prefab: ScenePrefab, path: List<String>, id: UUID, encoded: CompoundTag): ScenePrefab {
        val cleaned = prefab.ops.filterNot {
            (it is PrefabOp.SetComponent && it.path == path && it.id == id) || (it is PrefabOp.RemoveComponent && it.path == path && it.id == id)
        }
        return prefab.withOps(cleaned + PrefabOp.SetComponent(path, id, encoded.copy()))
    }

    fun removeComponent(
        prefab: ScenePrefab,
        targetNode: SceneObject,
        path: List<String>,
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
        parentPath: List<String>,
        name: String,
        pose: TrsTransformF? = null,
        enabled: Boolean = true,
    ): ScenePrefab = prefab.withOp(
        PrefabOp.AddNode(parentPath, name, pose?.let(SceneTreeData::writePose), enabled),
    )

    fun renameNode(
        prefab: ScenePrefab,
        oldPath: List<String>,
        newName: String,
    ): ScenePrefab {
        val newPrefix = oldPath.dropLast(1) + newName
        return prefab.withOps(prefab.ops.map { op ->
            if (op is PrefabOp.AddNode && op.parent + op.name == oldPath) op.copy(name = newName)
            else op.replacePathPrefix(oldPath, newPrefix)
        })
    }

    fun moveNode(
        prefab: ScenePrefab,
        oldPath: List<String>,
        newParentPath: List<String>,
        name: String,
    ): ScenePrefab {
        val newPrefix = newParentPath + name
        val remaining = ArrayList<PrefabOp>(prefab.ops.size)
        val moved = ArrayList<PrefabOp>()
        for (op in prefab.ops) {
            when {
                op is PrefabOp.AddNode && op.parent + op.name == oldPath -> moved += op.copy(parent = newParentPath)
                op.affectsSubtree(oldPath) -> moved += op.replacePathPrefix(oldPath, newPrefix)
                else -> remaining += op
            }
        }
        remaining.addAll(moved)
        return prefab.withOps(remaining)
    }

    fun removeNode(prefab: ScenePrefab, path: List<String>): ScenePrefab = prefab.withOps(
        prefab.ops.filterNot { op ->
            (op is PrefabOp.AddNode && op.parent + op.name == path) || op.affectsSubtree(path)
        },
    )

    fun resetPose(prefab: ScenePrefab, path: List<String>): ScenePrefab =
        prefab.withOps(prefab.ops.filterNot { it is PrefabOp.SetPose && it.path == path })

    fun resetEnabled(prefab: ScenePrefab, path: List<String>): ScenePrefab =
        prefab.withOps(prefab.ops.filterNot { it is PrefabOp.SetEnabled && it.path == path })

    fun resetComponent(prefab: ScenePrefab, path: List<String>, id: UUID): ScenePrefab = prefab.withOps(
        prefab.ops.filterNot {
            (it is PrefabOp.SetComponent && it.path == path && it.id == id) || (it is PrefabOp.RemoveComponent && it.path == path && it.id == id)
        },
    )

    fun removeOp(prefab: ScenePrefab, index: Int): ScenePrefab {
        if (index !in prefab.ops.indices) return prefab
        return prefab.withOps(prefab.ops.filterIndexed { i, _ -> i != index })
    }

    fun rebindOp(prefab: ScenePrefab, index: Int, newPath: List<String>): ScenePrefab {
        val op = prefab.ops.getOrNull(index) ?: return prefab
        val rebound = op.reroot(newPath)
        return prefab.withOps(prefab.ops.mapIndexed { i, existing -> if (i == index) rebound else existing })
    }

    private inline fun setOp(prefab: ScenePrefab, next: PrefabOp, match: (PrefabOp) -> Boolean): ScenePrefab =
        prefab.withOps(prefab.ops.filterNot(match) + next)
}
