package ru.hollowhorizon.hollowengine.common.scene.migration

import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.allMaterials
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.MutableQuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.common.attachments.components.Model as LegacyModel

/**
 * Stateless migration bridge that converts legacy [ModelRig] / `.rig` markup into layered [ScenePrefab]
 * operations targeting a model asset, and provides shared placement helpers for legacy entity migration.
 */
object RigPrefabMigration {
    const val RIG_EXTENSION = ".rig"

    fun isRigPath(raw: String): Boolean {
        val clean = raw.trim().lowercase()
        if (!clean.endsWith(RIG_EXTENSION)) return false
        val modelPart = clean.dropLast(RIG_EXTENSION.length)
        return ':' in modelPart && ModelPrefabImporter.isModelPath(modelPart)
    }

    fun isRigAsset(location: ResourceLocation): Boolean {
        val path = location.path
        return path.endsWith(RIG_EXTENSION, ignoreCase = true) &&
            ModelPrefabImporter.isModelPath(path.dropLast(RIG_EXTENSION.length))
    }

    fun rigLocationOf(modelLocation: ResourceLocation): ResourceLocation = modelLocation.withSuffix(RIG_EXTENSION)

    fun modelLocationOf(rigLocation: ResourceLocation): ResourceLocation? {
        val path = rigLocation.path
        if (!path.endsWith(RIG_EXTENSION, ignoreCase = true)) return null
        val modelLocation = ResourceLocation.tryBuild(rigLocation.namespace, path.dropLast(RIG_EXTENSION.length))
            ?: return null
        return modelLocation.takeIf(ModelPrefabImporter::isModelAsset)
    }

    /** Applies a legacy [RigPose] offset on top of a bone's [base] rest transform using `RigPoses` math. */
    internal fun composeRigPose(base: TrsTransformF, rigPose: RigPose): TrsTransformF = TrsTransformF().setCompositionOf(
        Vec3f(base.translation) + rigPose.position,
        MutableQuatF(base.rotation).mul(rigPose.rotation).norm(),
        Vec3f(base.scale) * rigPose.scale,
    )

    /** Topologically orders [added] bones, optionally skipping keys that collide with [existingNames]. */
    internal fun orderAddedBones(
        added: Map<String, RigBone>,
        existingNames: Set<String>,
        skipExisting: Boolean = true,
    ): Pair<List<Pair<String, RigBone>>, List<Pair<String, RigBone>>> {
        val remaining = if (skipExisting) added.filterKeys { it !in existingNames }.toMutableMap() else added.toMutableMap()
        val ordered = ArrayList<Pair<String, RigBone>>(remaining.size)
        val orderedNames = HashSet<String>()
        while (remaining.isNotEmpty()) {
            val ready = remaining.filterValues { bone ->
                val parent = bone.origin?.parent
                parent == null || parent in existingNames || parent in orderedNames
            }
            if (ready.isEmpty()) break
            for ((name, bone) in ready) {
                ordered += name to bone
                orderedNames += name
                remaining.remove(name)
            }
        }
        return ordered to remaining.entries.map { it.key to it.value }
    }

    /** Translates a [MaterialSource] slot override into a standalone [MaterialRef.Inline]. */
    internal fun materialSourceToInlineRef(source: MaterialSource, base: PbrMaterial?): MaterialRef.Inline {
        val baseBlend = when (base?.blend ?: PbrMaterial.Blend.OPAQUE) {
            PbrMaterial.Blend.OPAQUE -> MaterialBlend.OPAQUE
            PbrMaterial.Blend.BLEND -> MaterialBlend.BLEND
            PbrMaterial.Blend.ADDITIVE -> MaterialBlend.ADDITIVE
        }
        val baseColor = base?.let { Color(it.color) } ?: Color.WHITE
        val baseNormal = base?.normalTexture?.takeIf { it != PbrMaterial.MISSING_NORMAL }?.toString().orEmpty()
        val baseSpecular = base?.specularTexture?.takeIf { it != PbrMaterial.MISSING_SPECULAR }?.toString().orEmpty()
        val doubleSided = base?.doubleSided ?: false
        val emissive = base?.emissive ?: false

        return when (source) {
            is MaterialSource.Texture -> MaterialRef.Inline(
                texture = source.texture.toString(),
                normal = source.normal?.toString() ?: baseNormal,
                specular = source.specular?.toString() ?: baseSpecular,
                color = source.color?.let(Color::fromHexOrNull) ?: baseColor,
                blend = baseBlend,
                doubleSided = doubleSided,
                emissive = emissive,
            )

            is MaterialSource.Player -> {
                val preset = when (source.part) {
                    PlayerSkinPart.SKIN -> TexturePresets.skin(source.player)
                    PlayerSkinPart.CAPE -> TexturePresets.cape(source.player)
                    PlayerSkinPart.ELYTRA -> TexturePresets.elytra(source.player)
                }
                MaterialRef.Inline(
                    texture = preset,
                    normal = baseNormal,
                    specular = baseSpecular,
                    color = baseColor,
                    blend = baseBlend,
                    doubleSided = doubleSided,
                    emissive = emissive,
                )
            }
        }
    }

    /** Default `ItemSlot` component IDs suppressed by explicit bone configuration in `.rig`. */
    internal fun suppressedDefaultSlotIds(poseName: String, bone: RigBone): List<UUID> {
        val defaults = defaultItemSlotsFor(poseName)
        if (defaults.isEmpty()) return emptyList()
        val kept = bone.attachments.asSequence()
            .filterNot { it is LegacyModel }
            .mapTo(HashSet()) { rigComponentId(it.rigId) }
        return defaults.mapNotNull { slot ->
            val id = rigComponentId(slot.rigId)
            id.takeUnless(kept::contains)
        }
    }

    /** Produces ordered [PrefabOp] layers representing [rig] on top of [modelLocation] and [model]. */
    fun convertOps(
        modelLocation: ResourceLocation,
        model: AssetModel,
        rig: ModelRig,
        resolveModel: (ResourceLocation) -> AssetModel? = { null },
    ): List<PrefabOp> {
        ModelPrefabImporter.ensureArmatureDescriptor()
        val ops = ArrayList<PrefabOp>()
        val occurrences = HashMap<Pair<List<ScenePathSegment>, String>, Int>()

        fun nextSegment(parentPath: List<ScenePathSegment>, rawName: String): ScenePathSegment {
            val name = rawName.ifBlank { "node" }
            val next = (occurrences[parentPath to name] ?: 0) + 1
            occurrences[parentPath to name] = next
            return ScenePathSegment(name, next)
        }

        fun encodeAttachment(spec: Any): CompoundTag? {
            if (spec is UnknownRigComponent) {
                return CompoundTag().apply {
                    putString("type", spec.typeId)
                    put("data", spec.payload.copy())
                    putBoolean("enabled", true)
                }
            }
            return SceneComponentData.encode(spec, enabled = true, syncOnly = false)
        }

        fun appendRig(
            prefixPath: List<ScenePathSegment>,
            assetId: String,
            currentModel: AssetModel,
            currentRig: ModelRig,
        ) {
            val allBones = ArrayList<Pair<List<ScenePathSegment>, NodeDefinition>>()
            val bonesByName = LinkedHashMap<String, MutableList<Pair<List<ScenePathSegment>, NodeDefinition>>>()
            val paths = currentModel.nodePaths

            fun indexBones(definition: NodeDefinition, parentPath: List<ScenePathSegment>) {
                if (definition.isSynthetic) {
                    for (child in definition.children) indexBones(child, parentPath)
                    return
                }
                val segment = paths.segment(definition) ?: return
                val nodePath = parentPath + segment
                val key = parentPath to segment.name
                occurrences[key] = maxOf(occurrences[key] ?: 0, segment.occurrence)
                val poseName = definition.name?.takeUnless(String::isBlank) ?: "Node_${definition.index}"
                allBones += nodePath to definition
                bonesByName.getOrPut(poseName) { ArrayList() } += nodePath to definition
                for (child in definition.children) indexBones(child, nodePath)
            }

            for (rootNode in currentModel.scenes.getOrNull(currentModel.scene)?.nodes.orEmpty()) {
                indexBones(rootNode, prefixPath)
            }

            val modelMaterialsByName = currentModel.allMaterials()
                .filter { it.name.isNotEmpty() }
                .associateBy(PbrMaterial::name)

            fun emitAttachments(targetPath: List<ScenePathSegment>, specs: List<Any>) {
                for (spec in specs) {
                    if (spec is LegacyModel) {
                        val segment = nextSegment(targetPath, spec.id.ifBlank { "model" })
                        val childPath = targetPath + segment
                        val id = deterministicNodeId(targetPath, segment.name, segment.occurrence)
                        if (spec.model.isNotBlank()) {
                            ops += PrefabOp.MountPrefab(
                                parent = targetPath,
                                name = segment.name,
                                prefab = spec.model,
                                id = id,
                            )
                            if (spec.rig != ModelRig.EMPTY) {
                                val nestedModel = ResourceLocation.tryParse(spec.model)?.let(resolveModel) ?: AssetModel.EMPTY
                                appendRig(childPath, spec.model, nestedModel, spec.rig)
                            }
                        } else {
                            ops += PrefabOp.AddNode(parent = targetPath, name = segment.name, id = id)
                            if (spec.rig != ModelRig.EMPTY) {
                                appendRig(childPath, "", AssetModel.EMPTY, spec.rig)
                            }
                        }
                        continue
                    }
                    encodeAttachment(spec)?.let { encoded ->
                        ops += PrefabOp.SetComponent(targetPath, rigComponentId(spec.rigId), encoded)
                    }
                }
            }

            emitAttachments(prefixPath, currentRig.attachments)

            val added = currentRig.bones.filterValues { it.origin != null }
            val (orderedAdded, unresolvedAdded) = orderAddedBones(added, bonesByName.keys)
            val addedPaths = HashMap<String, List<ScenePathSegment>>()
            for ((name, bone) in orderedAdded) {
                val origin = bone.origin ?: continue
                val parentPath = when {
                    origin.parent == null -> prefixPath
                    origin.parent in addedPaths -> addedPaths.getValue(origin.parent)
                    else -> bonesByName.getValue(origin.parent).first().first
                }
                val baseTransform = origin.localTransform()
                val finalTransform = bone.pose?.takeUnless { it.isIdentity }
                    ?.let { composeRigPose(baseTransform, it) }
                    ?: baseTransform
                val segment = nextSegment(parentPath, name)
                val nodePath = parentPath + segment
                ops += PrefabOp.AddNode(
                    parent = parentPath,
                    name = segment.name,
                    pose = SceneTreeData.writePose(finalTransform),
                    enabled = !bone.hidden,
                    id = deterministicNodeId(parentPath, segment.name, segment.occurrence),
                )
                addedPaths[name] = nodePath
                emitAttachments(nodePath, bone.attachments)
            }
            for ((name, bone) in unresolvedAdded) {
                val origin = bone.origin ?: continue
                val parentName = origin.parent ?: continue
                val missingParentPath = prefixPath + ScenePathSegment(parentName)
                val baseTransform = origin.localTransform()
                val finalTransform = bone.pose?.takeUnless { it.isIdentity }
                    ?.let { composeRigPose(baseTransform, it) }
                    ?: baseTransform
                val segment = nextSegment(missingParentPath, name)
                ops += PrefabOp.AddNode(
                    parent = missingParentPath,
                    name = segment.name,
                    pose = SceneTreeData.writePose(finalTransform),
                    enabled = !bone.hidden,
                    id = deterministicNodeId(missingParentPath, segment.name, segment.occurrence),
                )
            }

            for ((bonePath, definition) in allBones) {
                val poseName = definition.name?.takeUnless(String::isBlank) ?: "Node_${definition.index}"
                val assetNodeName = definition.name ?: "Node_${definition.index}"
                val bone = currentRig.bone(poseName)
                if (bone != null) {
                    bone.pose?.takeUnless { it.isIdentity }?.let { rigPose ->
                        ops += PrefabOp.SetPose(
                            bonePath,
                            SceneTreeData.writePose(composeRigPose(definition.baseTransform, rigPose)),
                        )
                    }
                    if (bone.hidden) {
                        ops += PrefabOp.SetEnabled(bonePath, false)
                    }
                    for (slotId in suppressedDefaultSlotIds(poseName, bone)) {
                        ops += PrefabOp.RemoveComponent(bonePath, slotId)
                    }
                    emitAttachments(bonePath, bone.attachments)
                }

                definition.mesh?.primitives.orEmpty().forEachIndexed { index, primitive ->
                    val baseName = primitive.material.name
                    val baseRef = if (baseName.isNotEmpty()) MaterialRef.Model(baseName) else MaterialRef.Default
                    val effectiveSlot = bone?.material ?: baseName
                    val sourceOverride = currentRig.materials[effectiveSlot]
                    val desiredRef = when {
                        sourceOverride != null -> {
                            val fallbackBase = modelMaterialsByName[effectiveSlot] ?: primitive.material
                            materialSourceToInlineRef(sourceOverride, fallbackBase)
                        }
                        bone?.material != null -> {
                            if (effectiveSlot.isNotEmpty()) MaterialRef.Model(effectiveSlot) else MaterialRef.Default
                        }
                        else -> baseRef
                    }
                    if (desiredRef != baseRef) {
                        encodeAttachment(Mesh(MeshSource.Asset(assetId, assetNodeName, index), desiredRef))?.let { encoded ->
                            ops += PrefabOp.SetComponent(bonePath, assetMeshComponentId(index), encoded)
                        }
                    }
                }
            }

            for ((name, bone) in currentRig.bones) {
                if (bone.origin != null || name in bonesByName) continue
                if (!bone.hidden && (bone.pose == null || bone.pose.isIdentity) && bone.attachments.isEmpty()) continue
                val missingPath = prefixPath + ScenePathSegment(name)
                bone.pose?.takeUnless { it.isIdentity }?.let { rigPose ->
                    ops += PrefabOp.SetPose(missingPath, SceneTreeData.writePose(composeRigPose(TrsTransformF(), rigPose)))
                }
                if (bone.hidden) ops += PrefabOp.SetEnabled(missingPath, false)
                emitAttachments(missingPath, bone.attachments)
            }
        }

        appendRig(emptyList(), modelLocation.toString(), model, rig)
        return ops
    }

    /** Converts [rig] into a derived [ScenePrefab] layered on top of [modelLocation] and [model]. */
    fun convert(
        modelLocation: ResourceLocation,
        model: AssetModel,
        rig: ModelRig,
        resolveModel: (ResourceLocation) -> AssetModel? = { null },
    ): ScenePrefab = ScenePrefab.of(
        base = modelLocation.toString(),
        ops = convertOps(modelLocation, model, rig, resolveModel),
    )

    private fun deterministicNodeId(parentPath: List<ScenePathSegment>, name: String, occurrence: Int): UUID {
        val key = buildString {
            append("hollowengine:rig_node:")
            parentPath.joinTo(this, "/") { "${it.name}#${it.occurrence}" }
            append('/')
            append(name)
            append('#')
            append(occurrence)
        }
        return UUID.nameUUIDFromBytes(key.toByteArray(Charsets.UTF_8))
    }
}
