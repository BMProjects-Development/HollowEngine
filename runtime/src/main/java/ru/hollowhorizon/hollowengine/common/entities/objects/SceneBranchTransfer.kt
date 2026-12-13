package ru.hollowhorizon.hollowengine.common.entities.objects

import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.*
import kotlin.math.abs

/**
 * Transfers and extracts real authored [SceneObject] branches between independent [WorldObjectEntity] scenes,
 * rejecting virtual/imported nodes (`createdId == null`) and preserving world placement, `createdId`s,
 * components (including server-only ones such as [ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptComponent]),
 * and mounted source overrides.
 */
internal object SceneBranchTransfer {
    const val MIN_SCALE = 0.001f

    data class ExtractedPlacement(
        val position: Vector3d,
        val localTransform: TrsTransformF,
    )

    data class TransferResult(
        val branchId: UUID,
        val sourceParent: SceneAddress,
        val sourceName: String,
        val sourceLocalPose: TrsTransformF,
        val targetParent: SceneAddress,
        val targetName: String,
        val targetLocalPose: TrsTransformF,
    )

    data class ExtractResult(
        val branchId: UUID,
        val sourceParent: SceneAddress,
        val sourceName: String,
        val sourceLocalPose: TrsTransformF,
        val extractedPlacement: ExtractedPlacement,
    )

    /** True only when [address] resolves to a real authored persistent branch (never root, synthetic, or imported). */
    fun isTransferableBranch(root: SceneObject, address: SceneAddress): Boolean {
        val node = root.resolveEditTarget(address) ?: return false
        return node !== root && node.createdId != null && node.parent != null && !node.isSynthetic && node.isPersistent
    }

    /** True when [destination] can accept an authored branch as a child. */
    fun isValidDestination(targetRoot: SceneObject, destination: SceneAddress): Boolean {
        val parent = targetRoot.resolveEditTarget(destination) ?: return false
        return !parent.isSynthetic && parent.isPersistent
    }

    fun hasAnyCreatedIdConflict(branch: SceneObject, targetScene: Scene): Boolean {
        branch.createdId?.let { id ->
            if (targetScene.resolve(SceneAddress(id)) != null) return true
        }
        return branch.children.any { it.isPersistent && hasAnyCreatedIdConflict(it, targetScene) }
    }

    fun uniqueSiblingName(parent: SceneObject, preferred: String): String {
        val existing = parent.children.filter { it.isPersistent }.mapTo(HashSet()) { it.name }
        if (preferred !in existing) return preferred
        var index = 2
        while ("$preferred ($index)" in existing) index++
        return "$preferred ($index)"
    }

    /**
     * Local TRS transform inside [targetParentWorldTransform] (on an entity at [targetPosition]) that puts
     * the branch at the exact same world pose as [branchWorldTransform] on an entity at [sourcePosition].
     */
    fun computeLocalPoseInTarget(
        sourcePosition: Vector3d,
        branchWorldTransform: Mat4f,
        targetPosition: Vector3d,
        targetParentWorldTransform: Mat4f,
    ): TrsTransformF {
        val delta = Vector3d(sourcePosition).sub(targetPosition)
        val relMat = MutableMat4f().translate(delta.x.toFloat(), delta.y.toFloat(), delta.z.toFloat())
        val invTargetParent = MutableMat4f()
        if (!targetParentWorldTransform.invert(invTargetParent)) invTargetParent.setIdentity()
        val localMat = invTargetParent.mul(relMat, MutableMat4f()).mul(branchWorldTransform, MutableMat4f())
        val translation = MutableVec3f()
        val rotation = MutableQuatF()
        val scale = MutableVec3f()
        localMat.decompose(translation, rotation, scale)
        val normalizedScale = Vec3f(sanitizeScale(scale.x), sanitizeScale(scale.y), sanitizeScale(scale.z))
        val validatedRotation = normalizedQuat(rotation.x, rotation.y, rotation.z, rotation.w)
        return TrsTransformF().setCompositionOf(translation, validatedRotation, normalizedScale)
            .copyValidatedPoseTo(TrsTransformF()) ?: TrsTransformF()
    }

    /** Entity position + root [SceneObject] transform for a standalone entity replacing a branch at [branchWorldTransform]. */
    fun computeExtractedPlacement(sourcePosition: Vector3d, branchWorldTransform: Mat4f): ExtractedPlacement {
        val translation = MutableVec3f()
        val rotation = MutableQuatF()
        val scale = MutableVec3f()
        branchWorldTransform.decompose(translation, rotation, scale)
        val validatedRotation = normalizedQuat(rotation.x, rotation.y, rotation.z, rotation.w)
        val safeScale = Vec3f(sanitizeScale(scale.x), sanitizeScale(scale.y), sanitizeScale(scale.z))
        val localTransform = TrsTransformF().setCompositionOf(Vec3f.ZERO, validatedRotation, safeScale)
            .copyValidatedPoseTo(TrsTransformF()) ?: TrsTransformF()
        return ExtractedPlacement(
            position = Vector3d(sourcePosition).add(
                translation.x.toDouble(),
                translation.y.toDouble(),
                translation.z.toDouble()
            ),
            localTransform = localTransform,
        )
    }

    /** Moves authored branch [branchId] from [sourceRoot] under [targetParentAddress] of [targetRoot]. */
    fun transferBranch(
        sourceRoot: SceneObject,
        sourcePosition: Vector3d,
        branchId: UUID,
        targetRoot: SceneObject,
        targetPosition: Vector3d,
        targetParentAddress: SceneAddress,
        preferredName: String? = null,
        explicitLocalPose: TrsTransformF? = null,
    ): TransferResult? {
        if (sourceRoot.scene === targetRoot.scene) return null
        val branchAddress = SceneAddress(branchId)
        if (!isTransferableBranch(sourceRoot, branchAddress)) return null
        val branch = sourceRoot.resolveEditTarget(branchAddress) ?: return null
        val sourceParent = branch.parent ?: return null
        val targetParent = targetRoot.resolveEditTarget(targetParentAddress) ?: return null
        if (targetParent.isSynthetic || !targetParent.isPersistent) return null
        if (hasAnyCreatedIdConflict(branch, targetRoot.scene)) return null

        val sourceParentAddress = sourceParent.address
        val sourceName = branch.name
        val sourceLocalPose = TrsTransformF().set(branch.persistedTransformOrNull ?: branch.localTransform)
        val targetLocalPose = explicitLocalPose?.let { TrsTransformF().set(it) } ?: computeLocalPoseInTarget(
            sourcePosition,
            branch.worldTransform,
            targetPosition,
            targetParent.worldTransform,
        )
        val targetName = uniqueSiblingName(targetParent, preferredName ?: sourceName)
        val full = SceneTreeData.writeNode(branch, ComponentProjection.TRANSFER).apply {
            putString("name", targetName)
            put("pose", SceneTreeData.writePose(targetLocalPose))
        }

        val authored = SceneWorldVariant.branch(sourceRoot, branch)
        val sourceVersion = if (authored != null) SceneWorldVariant.without(sourceRoot, branch) else sourceRoot.worldVariant
        val targetVersion = if (authored == null) targetRoot.worldVariant else {
            insertion(targetRoot, targetParent, branchId, targetName, targetLocalPose, branch.persistedEnabled, authored)
        }
        if (!removeBranch(branch, branchId)) return null
        return runCatching {
            ScenePrefab.insert(targetParent, branchId, full, syncOnly = false)
            sourceRoot.worldVariant = sourceVersion
            targetRoot.worldVariant = targetVersion
            TransferResult(
                branchId = branchId,
                sourceParent = sourceParentAddress,
                sourceName = sourceName,
                sourceLocalPose = sourceLocalPose,
                targetParent = targetParentAddress,
                targetName = targetName,
                targetLocalPose = targetLocalPose,
            )
        }.getOrElse { error ->
            HollowEngine.LOGGER.error("Failed to insert transferred branch {}", branchId, error)
            val rollbackPayload = full.copy().apply {
                putString("name", uniqueSiblingName(sourceParent, sourceName))
                put("pose", SceneTreeData.writePose(sourceLocalPose))
            }
            runCatching { ScenePrefab.insert(sourceParent, branchId, rollbackPayload, syncOnly = false) }
            null
        }
    }

    /** Copies authored branch [branchId] into [extractedRoot] and removes it from [sourceRoot]. */
    fun extractBranch(
        sourceRoot: SceneObject,
        sourcePosition: Vector3d,
        branchId: UUID,
        extractedRoot: SceneObject,
        extractedUuid: UUID,
    ): ExtractResult? {
        if (sourceRoot.scene === extractedRoot.scene) return null
        val branchAddress = SceneAddress(branchId)
        if (!isTransferableBranch(sourceRoot, branchAddress)) return null
        val branch = sourceRoot.resolveEditTarget(branchAddress) ?: return null
        val sourceParent = branch.parent ?: return null
        val sourceParentAddress = sourceParent.address
        val sourceName = branch.name
        val sourceLocalPose = TrsTransformF().set(branch.persistedTransformOrNull ?: branch.localTransform)
        val extractedPlacement = computeExtractedPlacement(sourcePosition, branch.worldTransform)
        val full = SceneTreeData.writeNode(branch, ComponentProjection.TRANSFER)

        val rootPayload = full.copy().apply {
            putString("name", extractedRoot.name)
            put("pose", SceneTreeData.writePose(extractedPlacement.localTransform))
        }
        SceneAddressRewriter.remapAddressInstance(rootPayload, branchId, extractedUuid)

        val authored = SceneWorldVariant.branch(sourceRoot, branch)
        val sourceVersion = if (authored != null) SceneWorldVariant.without(sourceRoot, branch) else sourceRoot.worldVariant
        val extractedVersion = authored?.let { SceneWorldVariant.publish(it.remap(branchId, extractedUuid)) }
        if (!removeBranch(branch, branchId)) return null
        return runCatching {
            SceneTreeData.apply(extractedRoot, rootPayload, syncOnly = false)
            sourceRoot.worldVariant = sourceVersion
            extractedRoot.worldVariant = extractedVersion
            ExtractResult(
                branchId = branchId,
                sourceParent = sourceParentAddress,
                sourceName = sourceName,
                sourceLocalPose = sourceLocalPose,
                extractedPlacement = extractedPlacement,
            )
        }.getOrElse { error ->
            HollowEngine.LOGGER.error("Failed to apply extracted branch {}", branchId, error)
            val rollbackPayload = full.copy().apply {
                putString("name", uniqueSiblingName(sourceParent, sourceName))
                put("pose", SceneTreeData.writePose(sourceLocalPose))
            }
            runCatching { ScenePrefab.insert(sourceParent, branchId, rollbackPayload, syncOnly = false) }
            null
        }
    }

    /** Re-attaches an extracted [WorldObjectEntity]'s root scene back under [sourceParentAddress] as [branchId]. */
    fun restoreExtractedBranch(
        extractedRoot: SceneObject,
        extractedUuid: UUID,
        sourceRoot: SceneObject,
        sourceParentAddress: SceneAddress,
        branchId: UUID,
        originalName: String,
        originalLocalPose: TrsTransformF,
    ): Boolean {
        if (sourceRoot.scene === extractedRoot.scene) return false
        val parent = sourceRoot.resolveEditTarget(sourceParentAddress) ?: return false
        if (parent.isSynthetic || !parent.isPersistent) return false
        if (sourceRoot.scene.resolve(SceneAddress(branchId)) != null) return false
        if (extractedRoot.children.any { it.isPersistent && hasAnyCreatedIdConflict(it, sourceRoot.scene) }) {
            return false
        }

        val restoredName = uniqueSiblingName(parent, originalName)
        val payload = SceneTreeData.writeNode(extractedRoot, ComponentProjection.TRANSFER).apply {
            putString("name", restoredName)
            put("pose", SceneTreeData.writePose(originalLocalPose))
        }
        SceneAddressRewriter.remapAddressInstance(payload, extractedUuid, branchId)
        val version = if (extractedRoot.worldVariant == null && sourceRoot.worldVariant == null && sourceRoot.sceneSource == null) {
            null
        } else {
            val prefab = SceneWorldVariant.authored(extractedRoot).remap(extractedUuid, branchId)
            insertion(sourceRoot, parent, branchId, restoredName, originalLocalPose, extractedRoot.persistedEnabled, prefab)
        }
        ScenePrefab.insert(parent, branchId, payload, syncOnly = false)
        sourceRoot.worldVariant = version
        return true
    }

    private fun ScenePrefab.remap(from: UUID, to: UUID): ScenePrefab = withOps(ops.map { op ->
        if (op !is PrefabOp.SetComponent) op
        else op.copy(component = op.component.copy().also { SceneAddressRewriter.remapAddressInstance(it, from, to) })
    })

    private fun insertion(
        root: SceneObject, parent: SceneObject, id: UUID, name: String, pose: TrsTransformF, enabled: Boolean, prefab: ScenePrefab,
    ): SceneWorldVariant? {
        val payload = SceneTreeData.branchTag(name, prefab.base, enabled, pose, prefab.ops)
        val edit = SceneEdit.Branch(parent.address, id, null, payload)
        return SceneWorldVariant.publish(PrefabOpEditor.applySceneEdit(SceneWorldVariant.authored(root), root, edit))
    }

    private fun removeBranch(branch: SceneObject, branchId: UUID): Boolean {
        try {
            branch.remove()
            return true
        } catch (failure: Exception) {
            if (!branch.isRemoved) throw failure
            HollowEngine.LOGGER.error("Scene branch {} was removed with lifecycle errors", branchId, failure)
            return true
        }
    }

    private fun normalizedQuat(x: Float, y: Float, z: Float, w: Float): QuatF {
        val lenSq = x * x + y * y + z * z + w * w
        if (!lenSq.isFinite() || lenSq <= 1.0e-12f) return QuatF.IDENTITY
        return QuatF(x, y, z, w).normed()
    }

    private fun sanitizeScale(value: Float): Float =
        if (!value.isFinite() || abs(value) < MIN_SCALE) MIN_SCALE else value
}
