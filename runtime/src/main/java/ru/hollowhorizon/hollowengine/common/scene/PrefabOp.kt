@file:UseSerializers(ForPrefabOpUuid::class, ForCompoundNBT::class)

package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import java.util.*

/** Explicit layered operation recorded in a [ScenePrefab] or scene instance without snapshot diffing. */
@Serializable
sealed interface PrefabOp {
    @Serializable
    @SerialName("add_node")
    data class AddNode(
        val parent: List<String> = emptyList(),
        val name: String,
        val pose: CompoundTag? = null,
        val enabled: Boolean = true,
        val source: String? = null,
    ) : PrefabOp

    @Serializable
    @SerialName("set_pose")
    data class SetPose(
        val path: List<String> = emptyList(),
        val pose: CompoundTag,
    ) : PrefabOp

    @Serializable
    @SerialName("set_enabled")
    data class SetEnabled(
        val path: List<String> = emptyList(),
        val enabled: Boolean,
    ) : PrefabOp

    @Serializable
    @SerialName("set_component")
    data class SetComponent(
        val path: List<String> = emptyList(),
        val id: UUID,
        val component: CompoundTag,
        val isScene: Boolean = false,
    ) : PrefabOp

    @Serializable
    @SerialName("remove_component")
    data class RemoveComponent(
        val path: List<String> = emptyList(),
        val id: UUID,
        val isScene: Boolean = false,
    ) : PrefabOp

    @Serializable
    @SerialName("set_source")
    data class SetSource(
        val path: List<String> = emptyList(),
        val source: String? = null,
    ) : PrefabOp
}

enum class PrefabDiagnosticKind {
    MISSING_BASE, CYCLIC_BASE, MISSING_TARGET_NODE, MISSING_COMPONENT, INVALID_DATA,
}

data class PrefabDiagnostic(
    val prefabId: String,
    val opIndex: Int,
    val op: PrefabOp?,
    val kind: PrefabDiagnosticKind,
    val message: String,
)

internal val PrefabOp.targetPath: List<String>
    get() = when (this) {
        is PrefabOp.AddNode -> parent
        is PrefabOp.SetPose -> path
        is PrefabOp.SetEnabled -> path
        is PrefabOp.SetComponent -> path
        is PrefabOp.RemoveComponent -> path
        is PrefabOp.SetSource -> path
    }

internal fun PrefabOp.reroot(path: List<String>): PrefabOp = when (this) {
    is PrefabOp.AddNode -> copy(parent = path)
    is PrefabOp.SetPose -> copy(path = path)
    is PrefabOp.SetEnabled -> copy(path = path)
    is PrefabOp.SetComponent -> copy(path = path)
    is PrefabOp.RemoveComponent -> copy(path = path)
    is PrefabOp.SetSource -> copy(path = path)
}

internal fun PrefabOp.affectsSubtree(prefix: List<String>): Boolean {
    val path = targetPath
    return path.size >= prefix.size && path.subList(0, prefix.size) == prefix
}

internal fun PrefabOp.replacePathPrefix(
    oldPrefix: List<String>,
    newPrefix: List<String>,
): PrefabOp {
    val path = targetPath
    if (path.size < oldPrefix.size || path.subList(0, oldPrefix.size) != oldPrefix) return this
    return reroot(newPrefix + path.subList(oldPrefix.size, path.size))
}

internal fun PrefabOp.forSceneOwner(): PrefabOp = when {
    targetPath.isNotEmpty() -> this
    this is PrefabOp.SetComponent -> copy(isScene = true)
    this is PrefabOp.RemoveComponent -> copy(isScene = true)
    else -> this
}
