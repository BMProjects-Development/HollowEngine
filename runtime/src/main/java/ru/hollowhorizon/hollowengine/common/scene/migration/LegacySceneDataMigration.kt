package ru.hollowhorizon.hollowengine.common.scene.migration

import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.RigBone
import ru.hollowhorizon.hollowengine.common.models.RigBoneOrigin
import ru.hollowhorizon.hollowengine.common.models.RigPose
import ru.hollowhorizon.hollowengine.common.models.rigComponentId
import ru.hollowhorizon.hollowengine.common.models.rigId
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.scene.SceneTreeData
import ru.hollowhorizon.hollowengine.common.scene.accepts
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanel
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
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
    is Model, is VfxComponent, is Decal, is UiPanel -> true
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

internal fun extractLegacyModelComponents(components: CompoundTag): List<Pair<UUID, Model>> {
    val models = ArrayList<Pair<UUID, Model>>()
    for (key in components.allKeys.toList()) {
        val id = runCatching { UUID.fromString(key) }.getOrNull() ?: continue
        val entry = components.getCompound(key)
        if (entry.getString("type") != "hollowengine:model") continue
        val model = runCatching { NBTFormat.deserialize(Model.serializer(), entry.getCompound("data")) }.getOrNull()
        components.remove(key)
        if (model == null || (model.isEmpty && model.rig == ModelRig.EMPTY)) continue
        models += id to model
    }
    return models
}

internal fun applyLegacyModelComponents(node: SceneObject, models: List<Pair<UUID, Model>>) {
    for ((id, model) in models) {
        if (node.sceneSource == null && model.model.isNotBlank()) {
            node.setSceneSource(SceneSource(model.model))
            if (model.rig != ModelRig.EMPTY) migrateRigOntoScene(node, model.rig)
        } else {
            val child = createUniqueChild(node, model.id.ifBlank { "model" }, id)
            model.model.takeIf(String::isNotBlank)?.let { child.setSceneSource(SceneSource(it)) }
            if (model.rig != ModelRig.EMPTY) migrateRigOntoScene(child, model.rig)
        }
    }
}

internal fun migrateRigOntoScene(root: SceneObject, rig: ModelRig) {
    attachLegacyRigSpecs(root, rig.attachments)

    val existingNames = collectImportedBoneNames(root)
    val (ordered, unresolved) = RigPrefabMigration.orderAddedBones(
        added = rig.bones.filterValues { it.origin != null },
        existingNames = existingNames,
        skipExisting = false,
    )
    val createdBones = HashMap<String, SceneObject>()
    for ((name, bone) in ordered) {
        val origin = bone.origin ?: continue
        val parentNode = origin.parent?.let { createdBones[it] ?: resolveBone(root, it) } ?: root
        val child = createUniqueChild(parentNode, name)
        val base = origin.localTransform()
        val finalPose = bone.pose?.takeUnless { it.isIdentity }?.let { RigPrefabMigration.composeRigPose(base, it) } ?: base
        child.localTransform.set(finalPose)
        if (bone.hidden) child.setEnabled(false)
        attachLegacyRigSpecs(child, bone.attachments)
        createdBones[name] = child
    }
    for ((name, bone) in unresolved) {
        val child = createUniqueChild(root, name)
        bone.origin?.let { origin ->
            val base = origin.localTransform()
            val finalPose = bone.pose?.takeUnless { it.isIdentity }?.let { RigPrefabMigration.composeRigPose(base, it) } ?: base
            child.localTransform.set(finalPose)
        }
        if (bone.hidden) child.setEnabled(false)
        attachLegacyRigSpecs(child, bone.attachments)
        createdBones[name] = child
    }

    for ((name, bone) in rig.bones) {
        if (bone.origin != null) continue
        val resolved = resolveBone(root, name)
        if (resolved != null) {
            val basePose = resolved.defaultRestTransform ?: resolved.modelSource?.restTransform ?: TrsTransformF()
            bone.pose?.let { resolved.setImportedRestTransform(RigPrefabMigration.composeRigPose(basePose, it)) }
            if (bone.hidden) resolved.setEnabled(false)
            attachLegacyRigSpecs(resolved, bone.attachments)
        } else if (root.sceneSource != null && !root.sourceReady && (bone.pose != null || bone.hidden || bone.attachments.isNotEmpty())) {
            val pending = root.unresolvedOverrides ?: ListTag().also { root.unresolvedOverrides = it }
            pending.add(CompoundTag().apply {
                put("path", NBTFormat.serialize(SceneTreeData.importedPathSerializer, listOf(ScenePathSegment(name))))
                bone.pose?.let { put("pose", SceneTreeData.writePose(it.localTransform())) }
                if (bone.hidden) putBoolean("enabled", false)
                val components = CompoundTag()
                val nestedModels = ListTag()
                for (spec in bone.attachments) {
                    if (spec is Model) {
                        val childId = UUID.nameUUIDFromBytes("${root.address}:$name:${spec.id}".encodeToByteArray())
                        nestedModels.add(CompoundTag().apply {
                            putUUID("id", childId)
                            putString("name", spec.id.ifBlank { "model" })
                            putBoolean("enabled", true)
                            put("components", CompoundTag())
                            spec.model.takeIf(String::isNotBlank)?.let { SceneTreeData.writeSource(this, SceneSource(it)) }
                        })
                    } else if (root.accepts(spec)) {
                        SceneComponentData.encode(spec, enabled = true, syncOnly = false)?.let { encoded ->
                            components.put(rigComponentId(spec.rigId).toString(), encoded)
                        }
                    }
                }
                if (!components.isEmpty) put("components", components)
                if (nestedModels.isNotEmpty()) put("children", nestedModels)
            })
        }
    }
}

private fun attachLegacyRigSpecs(owner: SceneObject, specs: List<Any>) {
    for (spec in specs) {
        if (spec is Model) {
            val child = createUniqueChild(owner, spec.id.ifBlank { "model" })
            spec.model.takeIf(String::isNotBlank)?.let { child.setSceneSource(SceneSource(it)) }
            if (spec.rig != ModelRig.EMPTY) migrateRigOntoScene(child, spec.rig)
        } else if (owner.accepts(spec)) {
            owner.attach(spec, rigComponentId(spec.rigId))
        }
    }
}

private fun collectImportedBoneNames(root: SceneObject): Set<String> = buildSet {
    fun walk(node: SceneObject) {
        for (child in node.children) {
            if (child.createdId == null) {
                add(child.name)
                walk(child)
            }
        }
    }
    walk(root)
}

private fun resolveBone(root: SceneObject, name: String): SceneObject? {
    fun search(node: SceneObject): SceneObject? {
        for (child in node.children) {
            if (child.createdId == null && child.name == name) return child
            search(child)?.let { return it }
        }
        return null
    }
    return search(root)
}

private fun createUniqueChild(parent: SceneObject, preferred: String, id: UUID = UUID.randomUUID()): SceneObject {
    val base = preferred.ifBlank { "node" }
    var candidate = base
    var suffix = 2
    while (parent.children.any { it.name == candidate }) candidate = "$base ($suffix)".also { suffix++ }
    return parent.create(candidate, id)
}

private fun RigPose.localTransform(): TrsTransformF = TrsTransformF().setCompositionOf(position, rotation, scale)
