package ru.hollowhorizon.hollowengine.common.entities.objects

import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.math.abs

/**
 * Transfers and extracts real authored [SceneObject] branches between independent [WorldObjectEntity] scenes,
 * rejecting virtual/imported nodes (`isImported`) and preserving world placement, components (including server-only
 * ones such as [ru.hollowhorizon.hollowengine.common.scripting.nodes.NodeScriptComponent]), and mounted source overrides.
 */
internal object SceneBranchTransfer {
    const val MIN_SCALE = 0.001f

    data class ExtractedPlacement(
        val position: Vector3d,
        val localTransform: TrsTransformF,
    )

    data class TransferResult(
        val sourceParent: SceneAddress,
        val sourceName: String,
        val sourceLocalPose: TrsTransformF,
        val targetParent: SceneAddress,
        val targetName: String,
        val targetLocalPose: TrsTransformF,
    ) {
        val sourceAddress: SceneAddress get() = sourceParent.child(sourceName)
        val targetAddress: SceneAddress get() = targetParent.child(targetName)
    }

    data class ExtractResult(
        val sourceParent: SceneAddress,
        val sourceName: String,
        val sourceLocalPose: TrsTransformF,
        val extractedPlacement: ExtractedPlacement,
    ) {
        val sourceAddress: SceneAddress get() = sourceParent.child(sourceName)
    }

    /** True only when [address] resolves to a real authored persistent branch (never root, synthetic, or imported). */
    fun isTransferableBranch(root: SceneObject, address: SceneAddress): Boolean {
        val node = root.resolveEditTarget(address) ?: return false
        return node !== root && !node.isImported && node.parent != null && !node.isSynthetic
    }

    fun canExtract(root: SceneObject, address: SceneAddress): Boolean {
        if (!isTransferableBranch(root, address)) return false
        val branch = root.resolveEditTarget(address) ?: return false
        return ComponentHierarchy.placementProblem(branch, null) == null
    }

    fun uniqueSiblingName(parent: SceneObject, preferred: String): String {
        val existing = parent.children.mapTo(HashSet()) { it.name }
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

    private fun SceneObject.orientedTransform(): Mat4f =
        MutableMat4f().rotate(scene.context.worldSpace().rotation).mul(worldTransform, MutableMat4f())

    /** Moves authored branch [branchAddress] from [sourceRoot] under [targetParentAddress] of [targetRoot]. */
    fun transferBranch(
        sourceRoot: SceneObject,
        sourcePosition: Vector3d,
        branchAddress: SceneAddress,
        targetRoot: SceneObject,
        targetPosition: Vector3d,
        targetParentAddress: SceneAddress,
        preferredName: String? = null,
        explicitLocalPose: TrsTransformF? = null,
    ): TransferResult? {
        if (sourceRoot.scene === targetRoot.scene) return null
        if (!isTransferableBranch(sourceRoot, branchAddress)) return null
        val branch = sourceRoot.resolveEditTarget(branchAddress) ?: return null
        val sourceParent = branch.parent ?: return null
        val targetParent = targetRoot.resolveEditTarget(targetParentAddress) ?: return null
        if (targetParent.isSynthetic || ComponentHierarchy.placementProblem(branch, targetParent) != null) return null

        val sourceParentAddress = sourceParent.address
        val sourceName = branch.name
        val sourcePath = branch.address.path
        val sourceLocalPose = TrsTransformF().set(branch.localTransform)
        val targetLocalPose = explicitLocalPose?.let { TrsTransformF().set(it) } ?: computeLocalPoseInTarget(
            sourcePosition,
            branch.orientedTransform(),
            targetPosition,
            targetParent.orientedTransform(),
        )
        val targetName = uniqueSiblingName(targetParent, preferredName ?: sourceName)
        val targetPath = targetParent.address.path + targetName
        val full = ScenePrefab.branch(branch, ComponentProjection.TRANSFER)
        val moved = full.placed(targetLocalPose, branch.enabled).remap(sourcePath, targetPath)

        val authored = SceneWorldVariant.branch(sourceRoot, branch)
        val sourceVersion = if (authored != null) SceneWorldVariant.without(sourceRoot, branch) else sourceRoot.worldVariant
        val targetVersion = if (authored == null) targetRoot.worldVariant else {
            insertion(targetRoot, targetParent, targetName, targetLocalPose, branch.enabled, authored.remap(sourcePath, targetPath))
        }
        return moveBranch(branch, sourceParent, full) {
            ScenePrefab.insert(targetParent, targetName, moved, syncOnly = false)
            sourceRoot.worldVariant = sourceVersion
            targetRoot.worldVariant = targetVersion
            TransferResult(
                sourceParent = sourceParentAddress,
                sourceName = sourceName,
                sourceLocalPose = sourceLocalPose,
                targetParent = targetParentAddress,
                targetName = targetName,
                targetLocalPose = targetLocalPose,
            )
        }
    }

    /** Copies authored branch [branchAddress] into [extractedRoot] and removes it from [sourceRoot]. */
    fun extractBranch(
        sourceRoot: SceneObject,
        sourcePosition: Vector3d,
        branchAddress: SceneAddress,
        extractedRoot: SceneObject,
    ): ExtractResult? {
        if (sourceRoot.scene === extractedRoot.scene) return null
        if (!canExtract(sourceRoot, branchAddress)) return null
        val branch = sourceRoot.resolveEditTarget(branchAddress) ?: return null
        val sourceParent = branch.parent ?: return null
        val sourceParentAddress = sourceParent.address
        val sourceName = branch.name
        val sourcePath = branch.address.path
        val extractedPath = extractedRoot.address.path
        val sourceLocalPose = TrsTransformF().set(branch.localTransform)
        val extractedPlacement = computeExtractedPlacement(sourcePosition, branch.orientedTransform())
        val full = ScenePrefab.branch(branch, ComponentProjection.TRANSFER)
        val rootPayload = full.placed(extractedPlacement.localTransform, branch.enabled).remap(sourcePath, extractedPath)

        val authored = SceneWorldVariant.branch(sourceRoot, branch)
        val sourceVersion = if (authored != null) SceneWorldVariant.without(sourceRoot, branch) else sourceRoot.worldVariant
        val extractedVersion = authored?.let { SceneWorldVariant.publish(it.remap(sourcePath, extractedPath)) }
        return moveBranch(branch, sourceParent, full) {
            PrefabOverrides.replace(extractedRoot, rootPayload)
            sourceRoot.worldVariant = sourceVersion
            extractedRoot.worldVariant = extractedVersion
            ExtractResult(
                sourceParent = sourceParentAddress,
                sourceName = sourceName,
                sourceLocalPose = sourceLocalPose,
                extractedPlacement = extractedPlacement,
            )
        }
    }

    /** Re-attaches an extracted [WorldObjectEntity]'s root scene back under [sourceParentAddress]. */
    fun restoreExtractedBranch(
        extractedRoot: SceneObject,
        sourceRoot: SceneObject,
        sourceParentAddress: SceneAddress,
        originalName: String,
        originalLocalPose: TrsTransformF,
    ): String? {
        if (sourceRoot.scene === extractedRoot.scene) return null
        val parent = sourceRoot.resolveEditTarget(sourceParentAddress) ?: return null
        if (parent.isSynthetic || ComponentHierarchy.placementProblem(extractedRoot, parent) != null) return null

        val restoredName = uniqueSiblingName(parent, originalName)
        val fromPath = extractedRoot.address.path
        val toPath = parent.address.path + restoredName
        val payload = ScenePrefab.branch(extractedRoot, ComponentProjection.TRANSFER)
            .placed(originalLocalPose, extractedRoot.enabled).remap(fromPath, toPath)
        val version = if (extractedRoot.worldVariant == null && sourceRoot.worldVariant == null && sourceRoot.sceneSource == null) {
            null
        } else {
            val prefab = SceneWorldVariant.authored(extractedRoot).remap(fromPath, toPath)
            insertion(sourceRoot, parent, restoredName, originalLocalPose, extractedRoot.enabled, prefab)
        }
        ScenePrefab.insert(parent, restoredName, payload, syncOnly = false)
        sourceRoot.worldVariant = version
        return restoredName
    }

    private fun ScenePrefab.remap(fromPrefix: List<String>, toPrefix: List<String>): ScenePrefab = withOps(ops.map { op ->
        if (op !is PrefabOp.SetComponent) op
        else op.copy(component = op.component.copy().also { SceneAddressRewriter.remapAddressPrefix(it, fromPrefix, toPrefix) })
    })

    private fun insertion(
        root: SceneObject, parent: SceneObject, name: String, pose: TrsTransformF, enabled: Boolean, prefab: ScenePrefab,
    ): SceneWorldVariant? {
        val payload = prefab.placed(pose, enabled)
        val edit = SceneEdit.Branch(parent.address, name, null, payload)
        return SceneWorldVariant.publish(PrefabOpEditor.applySceneEdit(SceneWorldVariant.authored(root), root, edit))
    }

    private inline fun <T> moveBranch(
        branch: SceneObject, parent: SceneObject, payload: ScenePrefab, insert: () -> T,
    ): T? {
        val address = branch.address
        val name = branch.name
        try {
            branch.remove()
        } catch (failure: Exception) {
            if (!branch.isRemoved) throw failure
            HollowEngine.LOGGER.error("Scene branch {} was removed with lifecycle errors", address, failure)
        }
        return try {
            insert()
        } catch (failure: Exception) {
            try {
                val restored = uniqueSiblingName(parent, name)
                val original = payload.remap(address.path, parent.address.path + restored)
                ScenePrefab.insert(parent, restored, original, syncOnly = false)
            } catch (rollback: Exception) {
                failure.addSuppressed(rollback)
            }
            HollowEngine.LOGGER.error("Failed to move branch {}", address, failure)
            null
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
