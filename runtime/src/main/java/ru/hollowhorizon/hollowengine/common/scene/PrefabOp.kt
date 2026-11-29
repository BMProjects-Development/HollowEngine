@file:UseSerializers(ForPrefabOpUuid::class, ForCompoundNBT::class)

package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.builtins.ListSerializer
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForCompoundNBT
import java.util.*

/** Explicit layered operation recorded in a [ScenePrefab] or scene instance without snapshot diffing. */
@Serializable
sealed interface PrefabOp {
    @Serializable
    @SerialName("add_node")
    @OptIn(ExperimentalSerializationApi::class)
    data class AddNode(
        val parent: List<ScenePathSegment> = emptyList(),
        val name: String,
        val pose: CompoundTag? = null,
        val enabled: Boolean = true,
        @EncodeDefault val id: UUID = UUID.randomUUID(),
        val source: String? = null,
    ) : PrefabOp

    @Serializable
    @SerialName("set_pose")
    data class SetPose(
        val path: List<ScenePathSegment> = emptyList(),
        val pose: CompoundTag,
    ) : PrefabOp

    @Serializable
    @SerialName("set_enabled")
    data class SetEnabled(
        val path: List<ScenePathSegment> = emptyList(),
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
        val path: List<ScenePathSegment> = emptyList(),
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

/** Upgrades the old creation operation before decoding the current schema. */
internal fun CompoundTag.upgradeLegacyMount(): CompoundTag? {
    val mount = get("mount_prefab") as? CompoundTag ?: return null
    val params = CompoundTag()
    for (key in mount.allKeys) params.put(if (key == "prefab") "source" else key, checkNotNull(mount[key]))
    return CompoundTag().apply { put("add_node", params) }
}

internal fun ListTag.upgradeLegacyMounts(): ListTag? {
    var upgraded: ListTag? = null
    for (index in indices) {
        val entry = this[index]
        val mount = (entry as? CompoundTag)?.upgradeLegacyMount()
        if (mount != null && upgraded == null) {
            upgraded = ListTag()
            for (previous in 0 until index) upgraded.add(this[previous])
        }
        upgraded?.add(mount ?: entry)
    }
    return upgraded
}

internal val PrefabOp.targetPath: List<ScenePathSegment>
    get() = when (this) {
        is PrefabOp.AddNode -> parent
        is PrefabOp.SetPose -> path
        is PrefabOp.SetEnabled -> path
        is PrefabOp.SetComponent -> path
        is PrefabOp.RemoveComponent -> path
        is PrefabOp.SetSource -> path
    }

internal fun PrefabOp.reroot(path: List<ScenePathSegment>): PrefabOp = when (this) {
    is PrefabOp.AddNode -> copy(parent = path)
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
