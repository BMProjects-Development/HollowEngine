@file:UseSerializers(ForUuid::class, ForCompoundNBT::class)

package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.builtins.ListSerializer
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.*

/** Explicit layered operation recorded in a [ScenePrefab] or scene instance without snapshot diffing. */
@Serializable
sealed interface PrefabOp {
    @Serializable
    @SerialName("add_node")
    data class AddNode(
        val parent: List<ScenePathSegment> = emptyList(),
        val name: String,
        val pose: CompoundTag? = null,
        val enabled: Boolean = true,
        val id: UUID = UUID.randomUUID(),
    ) : PrefabOp

    @Serializable
    @SerialName("mount_prefab")
    data class MountPrefab(
        val parent: List<ScenePathSegment> = emptyList(),
        val name: String,
        val prefab: String,
        val pose: CompoundTag? = null,
        val enabled: Boolean = true,
        val id: UUID = UUID.randomUUID(),
    ) : PrefabOp

    @Serializable
    @SerialName("set_pose")
    data class SetPose(
        val path: List<ScenePathSegment>,
        val pose: CompoundTag,
    ) : PrefabOp

    @Serializable
    @SerialName("set_enabled")
    data class SetEnabled(
        val path: List<ScenePathSegment>,
        val enabled: Boolean,
    ) : PrefabOp

    @Serializable
    @SerialName("set_component")
    data class SetComponent(
        val path: List<ScenePathSegment> = emptyList(),
        val id: UUID,
        val component: CompoundTag,
    ) : PrefabOp

    @Serializable
    @SerialName("remove_component")
    data class RemoveComponent(
        val path: List<ScenePathSegment> = emptyList(),
        val id: UUID,
    ) : PrefabOp

    @Serializable
    @SerialName("set_source")
    data class SetSource(
        val path: List<ScenePathSegment>,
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

internal val prefabOpListSerializer: KSerializer<List<PrefabOp>> by lazy {
    ListSerializer(PrefabOp.serializer())
}

internal val PrefabOp.targetPath: List<ScenePathSegment>
    get() = when (this) {
        is PrefabOp.AddNode -> parent
        is PrefabOp.MountPrefab -> parent
        is PrefabOp.SetPose -> path
        is PrefabOp.SetEnabled -> path
        is PrefabOp.SetComponent -> path
        is PrefabOp.RemoveComponent -> path
        is PrefabOp.SetSource -> path
    }

internal fun PrefabOp.reroot(path: List<ScenePathSegment>): PrefabOp = when (this) {
    is PrefabOp.AddNode -> copy(parent = path)
    is PrefabOp.MountPrefab -> copy(parent = path)
    is PrefabOp.SetPose -> copy(path = path)
    is PrefabOp.SetEnabled -> copy(path = path)
    is PrefabOp.SetComponent -> copy(path = path)
    is PrefabOp.RemoveComponent -> copy(path = path)
    is PrefabOp.SetSource -> copy(path = path)
}

internal fun PrefabOp.affectsSubtree(prefix: List<ScenePathSegment>): Boolean {
    val path = targetPath
    return path.size >= prefix.size && path.subList(0, prefix.size) == prefix
}

internal fun PrefabOp.replacePathPrefix(
    oldPrefix: List<ScenePathSegment>,
    newPrefix: List<ScenePathSegment>,
): PrefabOp {
    val path = targetPath
    if (path.size < oldPrefix.size || path.subList(0, oldPrefix.size) != oldPrefix) return this
    return reroot(newPrefix + path.subList(oldPrefix.size, path.size))
}
