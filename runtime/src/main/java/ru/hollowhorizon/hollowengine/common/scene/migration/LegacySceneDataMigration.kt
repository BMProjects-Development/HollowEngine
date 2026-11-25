package ru.hollowhorizon.hollowengine.common.scene.migration

import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import java.util.UUID

@Serializable
internal data class LegacyNodePlacement(
    val offset: Vec3f = Vec3f.ZERO,
    val rotation: Vec3f = Vec3f.ZERO,
    val scale: Float = 1f,
) {
    fun localTransform(): TrsTransformF = TrsTransformF().setCompositionOf(offset, eulerRotationXyz(rotation), Vec3f(scale, scale, scale))
}

internal fun applyLegacySceneComponents(root: SceneObject, data: CompoundTag, syncOnly: Boolean) {
    val direct = data.copy()
    for (key in data.allKeys) {
        val id = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
        val entry = data.getCompound(key)
        if (entry.getString("type") != "hollowengine:rig/vfx") continue
        val rawData = entry.getCompound("data")
        val placement = runCatching {
            NBTFormat.deserialize(LegacyNodePlacement.serializer(), rawData)
        }.getOrNull()
        val effect = rawData.getString("effect").trim()
        val hasTimeline = rawData.contains("timeline")
        val targetOwner = if (placement != null && placement != LegacyNodePlacement()) {
            val nodeId = UUID.nameUUIDFromBytes("placement:${root.createdId}:$id".toByteArray(Charsets.UTF_8))
            val name = "effect_$id"
            val child = root.children.firstOrNull { it.createdId == nodeId } ?: root.create(name, nodeId)
            child.localTransform.set(placement.localTransform())
            child
        } else null
        if (effect.isNotEmpty() && !hasTimeline) {
            val mounted = targetOwner ?: createUniqueChild(
                root,
                effect.substringAfterLast('/').substringBeforeLast('.').ifBlank { "effect" },
            )
            mounted.setSceneSource(SceneSource(effect))
            direct.remove(key)
            continue
        }
        val migrated = entry.copy().apply { putString("type", VfxComponent.TYPE_ID) }
        if (targetOwner != null) {
            direct.remove(key)
            SceneComponentData.apply(targetOwner, CompoundTag().apply { put(key, migrated) }, syncOnly)
        } else {
            direct.put(key, migrated)
        }
    }
    SceneComponentData.apply(root, direct, syncOnly)
}

internal fun extractLegacyModelComponents(components: CompoundTag): List<Pair<UUID, Model>> {
    val models = ArrayList<Pair<UUID, Model>>()
    for (key in components.allKeys.toList()) {
        val id = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
        val entry = components.getCompound(key)
        if (entry.getString("type") != "hollowengine:model") continue
        val model = runCatching { NBTFormat.deserialize(Model.serializer(), entry.getCompound("data")) }.getOrNull()
        components.remove(key)
        if (model == null || model.isEmpty) continue
        models += id to model
    }
    return models
}

internal fun applyLegacyModelComponents(node: SceneObject, models: List<Pair<UUID, Model>>) {
    for ((id, model) in models) {
        if (node.sceneSource == null && model.model.isNotBlank()) {
            node.setSceneSource(SceneSource(model.model))
        } else {
            val child = createUniqueChild(node, model.id.ifBlank { "model" }, id)
            model.model.takeIf(String::isNotBlank)?.let { child.setSceneSource(SceneSource(it)) }
        }
    }
}

private fun createUniqueChild(parent: SceneObject, preferred: String, id: UUID = UUID.randomUUID()): SceneObject {
    val base = preferred.ifBlank { "node" }
    var candidate = base
    var suffix = 2
    while (parent.children.any { it.name == candidate }) candidate = "$base ($suffix)".also { suffix++ }
    return parent.create(candidate, id)
}
