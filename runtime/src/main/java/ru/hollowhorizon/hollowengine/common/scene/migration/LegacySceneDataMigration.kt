package ru.hollowhorizon.hollowengine.common.scene.migration

import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.IkTargetSpec
import ru.hollowhorizon.hollowengine.common.models.ModelAttachmentSpec
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.RigBone
import ru.hollowhorizon.hollowengine.common.models.RigBoneOrigin
import ru.hollowhorizon.hollowengine.common.models.rigId
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelAttachmentSpec
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import java.util.UUID

@Serializable
internal data class LegacyNodePlacement(
    val offset: Vec3f = Vec3f.ZERO,
    val rotation: Vec3f = Vec3f.ZERO,
    val scale: Float = 1f,
) {
    fun origin(parent: String?) = RigBoneOrigin(parent, offset, rotation, Vec3f(scale, scale, scale))
}

internal fun Any.hadLegacyPlacement(): Boolean = when (this) {
    is ModelAttachmentSpec, is VfxComponent, is Decal, is UiPanelAttachmentSpec, is IkTargetSpec -> true
    else -> false
}

internal fun legacyPlacementNode(parent: String?, id: String): String {
    val entry = "${parent.orEmpty()}\u0000$id"
    return "${id}_${UUID.nameUUIDFromBytes(entry.toByteArray(Charsets.UTF_8))}"
}

internal fun ModelRig.migrateLegacyPlacements(placement: (String?, Int) -> LegacyNodePlacement): ModelRig {
    if (attachments.none { it.hadLegacyPlacement() } &&
        bones.values.none { bone -> bone.attachments.any { it.hadLegacyPlacement() } }
    ) return this
    val placed = LinkedHashMap(bones)
    fun migrate(parent: String?, specs: List<Any>): List<Any> = buildList {
        for ((index, spec) in specs.withIndex()) {
            if (!spec.hadLegacyPlacement()) add(spec)
            else {
                val name = legacyPlacementNode(parent, spec.rigId)
                require(name !in placed) { "Legacy placement conflicts with rig bone '$name'" }
                placed[name] = RigBone(attachments = listOf(spec), origin = placement(parent, index).origin(parent))
            }
        }
    }
    val root = migrate(null, attachments)
    for ((name, bone) in bones) placed[name] = bone.copy(attachments = migrate(name, bone.attachments))
    return copy(bones = placed, attachments = root)
}

internal fun applyLegacySceneComponents(root: SceneObject, data: CompoundTag, syncOnly: Boolean) {
    val direct = data.copy()
    for (key in data.allKeys) {
        val id = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
        val entry = data.getCompound(key)
        if (entry.getString("type") != "hollowengine:rig/vfx") continue
        val placement = runCatching {
            NBTFormat.deserialize(LegacyNodePlacement.serializer(), entry.getCompound("data"))
        }.getOrNull() ?: continue
        if (placement == LegacyNodePlacement()) continue
        val nodeId = UUID.nameUUIDFromBytes("placement:${root.createdId}:$id".toByteArray(Charsets.UTF_8))
        val name = "effect_$id"
        val child = root.children.firstOrNull { it.createdId == nodeId } ?: root.create(name, nodeId)
        child.localTransform.set(placement.origin(null).localTransform())
        direct.remove(key)
        SceneComponentData.apply(child, CompoundTag().apply { put(key, entry) }, syncOnly)
    }
    SceneComponentData.apply(root, direct, syncOnly)
}
