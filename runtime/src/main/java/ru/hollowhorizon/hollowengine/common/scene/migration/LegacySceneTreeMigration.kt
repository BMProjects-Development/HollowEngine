package ru.hollowhorizon.hollowengine.common.scene.migration

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.StringTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.util.*

/**
 * One-way read-only migration adapter converting legacy tree NBT (`components`, `children`, `overrides`,
 * `removedComponents`, `source`, `sources`) and legacy `.prefab` NBT (`contents`, `bases`) into the unified
 * `base + ops` representation.
 */
internal object LegacySceneTreeMigration {
    private val KNOWN_NEW_KEYS = setOf("name", "enabled", "pose", "base", "ops")
    private val LEGACY_TREE_KEYS =
        setOf("components", "children", "overrides", "removedComponents", "source", "sources")

    fun isLegacyBareComponents(data: CompoundTag): Boolean {
        if (data.isEmpty) return false
        for (key in data.allKeys) {
            if (key in KNOWN_NEW_KEYS || key in LEGACY_TREE_KEYS) return false
        }
        return true
    }

    fun isLegacyTreeTag(data: CompoundTag): Boolean = LEGACY_TREE_KEYS.any(data::contains)

    fun readSource(data: CompoundTag): SceneSource? {
        val raw = data.get("base") ?: data.get("source") ?: return null
        if (raw is StringTag) return SceneSource(raw.asString)
        if (raw is CompoundTag) {
            val location = raw.getString("location")
            if (location.isNotBlank() || raw.contains("location")) return SceneSource(location)
        }
        return runCatching { NBTFormat.deserialize(SceneSource.serializer(), raw) }.getOrNull()
    }

    fun readLegacyBases(tag: CompoundTag): List<SceneSource> {
        val list = tag.get("bases") as? ListTag ?: return emptyList()
        return list.mapNotNull { entry ->
            when (entry) {
                is StringTag -> SceneSource(entry.asString)
                is CompoundTag -> entry.getString("location").takeIf(String::isNotBlank)?.let(::SceneSource)
                else -> null
            }
        }
    }

    fun readLegacyTree(data: CompoundTag): SceneTreePayload {
        val hasPlacementHeader = data.contains("name")
        val name = data.getString("name").takeIf { hasPlacementHeader }
        val enabled = if (data.contains("enabled")) data.getBoolean("enabled") else null
        val pose = (data.get("pose") as? CompoundTag)?.let { SceneTreeData.readPose(it) }
        var base = readSource(data)
        val ops = ArrayList<PrefabOp>()
        collectLegacyOps(
            path = emptyList(),
            nodeTag = data,
            ops = ops,
            includePlacement = false,
            onDiscoveredRootSource = { discovered -> if (base == null) base = discovered },
        )
        return SceneTreePayload(
            name = name,
            enabled = enabled,
            pose = pose,
            base = base,
            ops = ops,
            hasPlacementHeader = hasPlacementHeader,
        )
    }

    fun readLegacyPrefab(tag: CompoundTag): ScenePrefab {
        val contents = tag.getCompound("contents")
        val legacyBases = readLegacyBases(tag)
        var rootSource = legacyBases.firstOrNull() ?: readSource(contents)
        val ops = ArrayList<PrefabOp>()
        collectLegacyOps(
            path = emptyList(),
            nodeTag = contents,
            ops = ops,
            includePlacement = false,
            onDiscoveredRootSource = { discovered -> if (rootSource == null) rootSource = discovered },
        )
        return ScenePrefab.of(rootSource?.location, ops)
    }

    private fun collectLegacyOps(
        path: List<ScenePathSegment>,
        nodeTag: CompoundTag,
        ops: MutableList<PrefabOp>,
        includePlacement: Boolean,
        onDiscoveredRootSource: ((SceneSource) -> Unit)? = null,
    ) {
        if (includePlacement) {
            (nodeTag.get("pose") as? CompoundTag)?.let { poseTag ->
                ops += PrefabOp.SetPose(path, poseTag.copy())
            }
            if (nodeTag.contains("enabled")) {
                ops += PrefabOp.SetEnabled(path, nodeTag.getBoolean("enabled"))
            }
            readSource(nodeTag)?.let { source ->
                ops += PrefabOp.SetSource(path, source.location)
            }
        }
        val removed = nodeTag.getList("removedComponents", Tag.TAG_STRING.toInt())
        for (i in 0 until removed.size) {
            val id = runCatching { UUID.fromString(removed.getString(i)) }.getOrNull() ?: continue
            ops += PrefabOp.RemoveComponent(path, id)
        }
        val rawComponents = nodeTag.get("components") as? CompoundTag
        val remainingComponents = if (rawComponents != null && rawComponents.allKeys.any {
                rawComponents.getCompound(it).getString("type") == "hollowengine:model"
            }) {
            val copy = rawComponents.copy()
            val models = extractLegacyModelComponents(copy)
            var assignedRootSource = readSource(nodeTag) != null
            val childNames = LinkedHashSet<String>().apply {
                val childrenList = nodeTag.getList("children", Tag.TAG_COMPOUND.toInt())
                for (i in 0 until childrenList.size) add(childrenList.getCompound(i).getString("name"))
            }
            for ((id, model) in models) {
                if (!assignedRootSource && model.model.isNotBlank()) {
                    assignedRootSource = true
                    if (path.isEmpty() && onDiscoveredRootSource != null) {
                        onDiscoveredRootSource(SceneSource(model.model))
                    } else {
                        ops += PrefabOp.SetSource(path, model.model)
                    }
                } else {
                    val baseName = model.id.ifBlank { "model" }
                    var candidate = baseName
                    var suffix = 2
                    while (!childNames.add(candidate)) candidate = "$baseName (${suffix++})"
                    if (model.model.isNotBlank()) {
                        ops += PrefabOp.MountPrefab(path, candidate, model.model, id = id)
                    } else {
                        ops += PrefabOp.AddNode(path, candidate, id = id)
                    }
                }
            }
            copy
        } else {
            rawComponents
        }
        if (remainingComponents != null) {
            for (key in remainingComponents.allKeys) {
                val id = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
                ops += PrefabOp.SetComponent(path, id, remainingComponents.getCompound(key).copy())
            }
        }
        val children = nodeTag.getList("children", Tag.TAG_COMPOUND.toInt())
        for (i in 0 until children.size) {
            val childTag = children.getCompound(i)
            val childName = childTag.getString("name")
            if (childName.isBlank() || !childTag.hasUUID("id")) continue
            val childId = childTag.getUUID("id")
            val childSource = readSource(childTag)
            val pose = childTag.get("pose") as? CompoundTag
            val enabled = !childTag.contains("enabled") || childTag.getBoolean("enabled")
            ops += if (childSource != null) {
                PrefabOp.MountPrefab(path, childName, childSource.location, pose, enabled, childId)
            } else {
                PrefabOp.AddNode(path, childName, pose, enabled, childId)
            }
            collectLegacyOps(path + ScenePathSegment(childName, 1), childTag, ops, includePlacement = false)
        }
        val overrides = nodeTag.getList("overrides", Tag.TAG_COMPOUND.toInt())
        for (i in 0 until overrides.size) {
            val overrideTag = overrides.getCompound(i)
            val subPath = overrideTag.get("path")?.let { raw ->
                runCatching { NBTFormat.deserialize(SceneTreeData.importedPathSerializer, raw) }.getOrNull()
            }?.takeIf { it.isNotEmpty() } ?: continue
            collectLegacyOps(path + subPath, overrideTag, ops, includePlacement = true)
        }
    }
}
