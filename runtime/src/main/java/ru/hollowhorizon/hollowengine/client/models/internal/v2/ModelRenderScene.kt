package ru.hollowhorizon.hollowengine.client.models.internal.v2

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.attachments.components.Model as ModelSpec
import ru.hollowhorizon.hollowengine.common.models.ItemSlotAttachmentSpec
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.ModelAttachmentSpec
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.RigItemSlot
import ru.hollowhorizon.hollowengine.common.models.rigId
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.scene.SceneTreeData
import ru.hollowhorizon.hollowengine.common.scene.accepts
import java.nio.charset.StandardCharsets
import java.util.*

/** Scene-owned spatial state for a rendered model and its rig-added bones. */
internal class ModelRenderScene private constructor(
    private val ownedScene: Scene?,
    val instance: ModelSceneInstance,
    val clientContext: ClientSceneContext?,
) : AutoCloseable {
    val root: SceneObject get() = instance.root
    private var imported: Map<SceneObject, Set<UUID>> = emptyMap()

    /** Imports model meshes, material overrides, and rig entries as scene defaults without baking into saves. */
    fun bindComponents(rig: ModelRig, assetId: String = "", ready: Boolean = instance.model !== Model.EMPTY) {
        val retained = buildMap<SceneObject, Set<UUID>> {
            for ((node, entries) in componentEntries(rig, assetId)) {
                if (entries.isEmpty()) continue
                val ids = LinkedHashSet<UUID>()
                for ((id, component) in entries) {
                    if (!node.accepts(component)) continue
                    node.setDefaultComponent(id, component)
                    ids += id
                }
                if (ids.isNotEmpty()) put(node, ids)
            }
        }
        for ((node, ids) in imported) {
            if (!node.isRemoved) {
                val keep = retained[node].orEmpty()
                for (id in ids) if (id !in keep) node.removeDefaultComponent(id)
            }
        }
        imported = retained
        if (ready) SceneTreeData.activateMount(root, syncOnly = true)
    }

    fun respecComponents(rig: ModelRig, assetId: String = "") {
        for ((node, entries) in componentEntries(rig, assetId)) {
            if (node.isRemoved) continue
            for ((id, component) in entries) {
                if (!node.accepts(component)) continue
                node.setDefaultComponent(id, component)
            }
        }
    }

    private fun componentEntries(rig: ModelRig, assetId: String): Sequence<Pair<SceneObject, List<Pair<UUID, Any>>>> =
        sequenceOf(root to rig.attachments.map { rigComponentId(it.rigId) to sceneComponentOf(it) }) +
            instance.poseNodesByIndex.values.asSequence().map { node ->
                val list = ArrayList<Pair<UUID, Any>>()
                val definition = node.source as NodeDefinition
                val bone = rig.bone(node.poseName)
                definition.mesh?.primitives?.forEachIndexed { index, primitive ->
                    val materialName = bone?.material ?: primitive.material.name
                    val material = if (materialName.isNotEmpty()) MaterialRef.Model(materialName) else MaterialRef.Default
                    list += assetMeshComponentId(index) to Mesh(
                        source = MeshSource.Asset(assetId, node.poseName, index),
                        material = material,
                    )
                }
                val specs = bone?.attachments ?: defaultItemSlotsFor(node.poseName)
                for (spec in specs) {
                    list += rigComponentId(spec.rigId) to sceneComponentOf(spec)
                }
                node to list
            }

    private fun defaultItemSlotsFor(boneName: String): List<Any> = when (boneName) {
        "RightHandItem" -> listOf(ItemSlotAttachmentSpec(id = "item", slot = RigItemSlot.MAINHAND))
        "LeftHandItem" -> listOf(ItemSlotAttachmentSpec(id = "item", slot = RigItemSlot.OFFHAND))
        else -> emptyList()
    }

    private fun sceneComponentOf(spec: Any): Any = when (spec) {
        is ModelAttachmentSpec -> ModelSpec(model = spec.model, rig = spec.rig)
        else -> spec
    }

    fun prepare(model: Model, rig: ModelRig) {
        if (instance.model !== model) {
            SceneTreeData.retainMountForReload(root)
            instance.reload(model).forEach { HollowEngine.LOGGER.warn("Model reload removed scene node {}", it) }
        }
        instance.setRigBones(rig).forEach { HollowEngine.LOGGER.warn("Rig rebuild removed scene subtree '{}'", it) }
    }

    /** Initializes model visibility on pose nodes and returns the root pose [SceneObject]s. */
    fun preparePoseNodes(): List<SceneObject> = buildList {
        for (node in instance.poseNodesByIndex.values) {
            val definition = node.source as NodeDefinition
            val parent = node.poseParent
            node.setModelVisibility(definition.visible && parent?.modelVisible != false, includeChildren = false)
            if (parent == null) add(node)
        }
    }

    override fun close() {
        if (ownedScene != null) ownedScene.close()
        else if (!root.isRemoved && !root.scene.isClosed) instance.close()
    }

    companion object {
        fun create(
            model: Model,
            root: SceneObject?,
            collectSceneSystems: Boolean,
            asset: String? = null,
        ): ModelRenderScene {
            val scene = if (root == null) Scene(ClientSceneContext()) else null
            try {
                val mount = root ?: checkNotNull(scene).create("model").also {
                    if (!asset.isNullOrBlank()) it.setMountSource(SceneSource.Model(asset))
                }
                val context = if (collectSceneSystems) mount.scene.context as? ClientSceneContext else null
                return ModelRenderScene(scene, ModelSceneInstance.mount(mount, model), context)
            } catch (exception: Exception) {
                try {
                    scene?.close()
                } catch (cleanup: Exception) {
                    if (cleanup !== exception) exception.addSuppressed(cleanup)
                }
                throw exception
            }
        }
    }
}

internal fun rigComponentId(rigId: String): UUID = UUID.nameUUIDFromBytes(rigId.toByteArray(StandardCharsets.UTF_8))

internal fun assetMeshComponentId(primitiveIndex: Int): UUID =
    UUID.nameUUIDFromBytes("hollowengine:asset_mesh/$primitiveIndex".toByteArray(StandardCharsets.UTF_8))
