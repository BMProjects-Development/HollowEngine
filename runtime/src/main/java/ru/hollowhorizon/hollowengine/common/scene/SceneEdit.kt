@file:UseSerializers(ForUuid::class, ForCompoundNBT::class)

package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID

/** A reversible change to one target within a scene. The old value is the precondition for the edit. */
@Serializable
sealed interface SceneEdit {
    val target: SceneAddress
    fun inverse(): SceneEdit

    @Serializable
    @SerialName("component")
    data class Component(
        override val target: SceneAddress, val id: UUID, val before: CompoundTag?, val after: CompoundTag?,
    ) : SceneEdit {
        override fun inverse() = copy(before = after, after = before)
    }

    @Serializable
    @SerialName("pose")
    data class Pose(
        override val target: SceneAddress, val before: CompoundTag?, val after: CompoundTag?,
    ) : SceneEdit {
        override fun inverse() = copy(before = after, after = before)
    }

    @Serializable
    @SerialName("rename")
    data class Rename(override val target: SceneAddress, val before: String, val after: String) : SceneEdit {
        override fun inverse() = copy(target = target.withLastSegment(after), before = after, after = before)
    }

    @Serializable
    @SerialName("enable")
    data class Enable(override val target: SceneAddress, val before: Boolean, val after: Boolean) : SceneEdit {
        override fun inverse() = copy(before = after, after = before)
    }

    @Serializable
    @SerialName("move")
    data class Move(override val target: SceneAddress, val before: SceneAddress, val after: SceneAddress) : SceneEdit {
        override fun inverse(): Move {
            val childName = target.path.lastOrNull()
            val movedTarget = if (childName != null) after.child(childName) else target
            return copy(target = movedTarget, before = after, after = before)
        }
    }

    /** [target] is the parent and [name] is the child's name. A null branch means the child is absent. */
    @Serializable
    @SerialName("branch")
    data class Branch(
        override val target: SceneAddress, val name: String, val before: ScenePrefab?, val after: ScenePrefab?,
    ) : SceneEdit {
        override fun inverse() = copy(before = after, after = before)
    }

    @Serializable
    @SerialName("source")
    data class Source(
        override val target: SceneAddress, val before: SceneSource?, val after: SceneSource?,
    ) : SceneEdit {
        override fun inverse() = copy(before = after, after = before)
    }
}

/**
 * Applies an editor operation using an explicit owner or an absolute node address.
 * A network edit can only write components allowed by the registry's sync policy.
 */
fun SceneEdit.applyTo(scene: Scene, syncOnly: Boolean = false): Boolean {
    if (scene.isClosed || target.isExternal) return false
    if (!target.isScene) {
        val root = scene.resolve(target)?.placementRoot() ?: return false
        return applyTo(root, syncOnly)
    }
    return when (this) {
        is SceneEdit.Component -> applyComponent(scene, syncOnly)
        is SceneEdit.Source -> {
            if (syncOnly || scene.sceneSource != before) return false
            scene.setSceneSource(after)
            true
        }
        is SceneEdit.Branch -> {
            if (syncOnly || name.isBlank()) return false
            val existing = scene.children.find { it.name == name }
            if (existing in scene.prefabMount.imported || existing?.editBranchData(false) != before) return false
            if (after == null) {
                existing?.remove() ?: return false
            } else {
                if (existing != null || after.ownerType != PrefabOwner.OBJECT ||
                    after.ops.any { it is PrefabOp.SetComponent && it.isScene || it is PrefabOp.RemoveComponent && it.isScene })
                    return false
                val node = scene.create(name)
                try {
                    after.applyTo(node)
                } catch (failure: Exception) {
                    node.remove()
                    throw failure
                }
            }
            true
        }
        else -> false
    }
}

fun SceneEdit.applyTo(root: SceneObject, syncOnly: Boolean = false): Boolean {
    if (root.isRemoved || root.scene.isClosed) return false
    if (target.isScene) return this is SceneEdit.Component && applyComponent(root.resolveEditOwner(target) ?: return false, syncOnly)
    val node = root.resolveEditTarget(target) ?: return false
    return when (this) {
        is SceneEdit.Component -> applyComponent(node, syncOnly)
        is SceneEdit.Pose -> applyPose(node)
        is SceneEdit.Rename -> if (node.isImported || node in node.scene.prefabMount.imported || node.name != before) false else {
            node.rename(after)
            true
        }
        is SceneEdit.Enable -> if (node.enabled != before) false else {
            node.enabled = after
            node.hierarchyChanged(true)
            true
        }
        is SceneEdit.Move -> {
            val parent = root.resolveEditTarget(after)
            if (node === root || parent == null || node.parent?.address != before ||
                ComponentHierarchy.placementProblem(node, parent) != null
            ) false else {
                node.reparent(parent)
                true
            }
        }
        is SceneEdit.Branch -> applyBranch(node, syncOnly)
        is SceneEdit.Source -> if (node.isSynthetic || node.sceneSource != before ||
            (after != null && node.hasSourceCycle(after)) ||
            (after?.isModelAsset == true && !ComponentHierarchy.allowsModelSource(node))
        ) false else {
            if (after != null && node.sourceProblem(after) != null) return false
            node.setSceneSource(after)
            true
        }
    }
}

internal fun SceneObject.resolveEditOwner(target: SceneAddress): ComponentOwner? =
    if (target.isScene) scene.takeIf { parent == null && !target.isExternal && !isRemoved && !scene.isClosed }
    else resolveEditTarget(target)

internal fun SceneObject.resolveEditTarget(target: SceneAddress): SceneObject? {
    if (target.isScene || target.isExternal) return null
    val node = if (target.relative) resolveRelative(target.path) else scene.resolve(target)
    if (node == null) return null
    for (ancestor in generateSequence(node) { it.parent }) {
        if (ancestor === this) return node
    }
    return null
}

internal fun ComponentOwner.editComponentData(id: UUID, syncOnly: Boolean): CompoundTag? =
    if (syncOnly) SceneComponentData.network(this, id)
    else component(id)?.let { SceneComponentData.encode(it, componentEnabled(id)) }

internal fun SceneObject.editPoseData(): CompoundTag? =
    poseOverride()?.let(SceneTransformSerializer::writePose)

internal fun SceneObject.editBranchData(syncOnly: Boolean): ScenePrefab =
    ScenePrefab.branch(this, if (syncOnly) ComponentProjection.NETWORK else ComponentProjection.CONFIGURATION)

/** Captures the canonical result after validation, including any defaults filled in on insert. */
internal fun SceneEdit.withResult(root: SceneObject, syncOnly: Boolean): SceneEdit = when (this) {
    is SceneEdit.Component -> copy(after = root.resolveEditOwner(target)?.editComponentData(id, syncOnly))
    is SceneEdit.Pose -> copy(after = root.resolveEditTarget(target)?.editPoseData())
    is SceneEdit.Branch -> copy(after = root.resolveEditTarget(target)?.child(name)?.editBranchData(syncOnly))
    else -> this
}

private fun SceneEdit.Component.applyComponent(node: ComponentOwner, syncOnly: Boolean): Boolean {
    val current = node.component(id)
    if (syncOnly && current != null && (node.isLocal(id) || !SceneComponentData.synced(current))) return false
    if (node.editComponentData(id, syncOnly) != before) return false
    val data = after
    if (data == null) {
        return node.detach(id)
    }
    if (data.contains("state")) return false
    if (!syncOnly && node.scene.context is ComponentDocument && current == null && SceneComponentData.typeOf(data) == null) {
        SceneComponentData.restoreUnknown(node, id, data)
        return true
    }
    if (node.scene.context is ComponentDocument || node !is SceneObject || current is Component ||
        syncOnly || node.scene.context.enforcesExtensions) {
        return SceneComponentData.set(node, id, data, syncOnly = syncOnly)
    }
    val value = SceneComponentData.readPrefab(data, side = node.scene.context.side)
    if (ComponentHierarchy.attachmentProblem(node, value.data.componentClass, id, value.data as? SceneScope) != null) return false
    SceneComponentData.validatePrefab(node, id, value)
    SceneComponentData.put(node, id, value)
    return true
}

private fun SceneEdit.Pose.applyPose(node: SceneObject): Boolean {
    if (node.editPoseData() != before) return false
    val pose = after?.let { SceneTransformSerializer.readPose(it) ?: return false }
    node.applyAuthoredPose(pose ?: node.baseTransform())
    return true
}

private fun SceneEdit.Branch.applyBranch(parent: SceneObject, syncOnly: Boolean): Boolean {
    val child = parent.child(name)?.takeUnless { it.isImported }
    if (child?.editBranchData(syncOnly) != before) return false
    if (after == null) {
        child?.remove()
        return true
    }
    if (child != null) return false
    if (after.childProblem(parent) != null) return false
    ScenePrefab.insert(parent, name, after, syncOnly)
    return true
}
