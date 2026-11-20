package ru.hollowhorizon.hollowengine.client.models.internal.v2

import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.models.internal.Material
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.attachments.components.Model as ModelSpec
import ru.hollowhorizon.hollowengine.common.models.ModelAttachmentSpec
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.rigId
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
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

    /** Imports migrated rig entries as scene defaults so untouched entries follow the rig without baking into saves. */
    fun bindComponents(rig: ModelRig, ready: Boolean = instance.model !== Model.EMPTY) {
        val retained = buildMap<SceneObject, Set<UUID>> {
            for ((node, specs) in sequenceOf(root to rig.attachments) + instance.poseNodesByIndex.values.asSequence()
                .map { it to rig.bone(it.poseName)?.attachments.orEmpty() }) {
                if (specs.isEmpty()) continue
                val ids = LinkedHashSet<UUID>()
                for (spec in specs) {
                    val component = sceneComponentOf(spec)
                    if (!node.accepts(component)) continue
                    val id = rigComponentId(spec.rigId)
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

    fun respecComponents(rig: ModelRig) {
        for ((node, specs) in sequenceOf(root to rig.attachments) + instance.poseNodesByIndex.values.asSequence().map {
            it to rig.bone(it.poseName)?.attachments.orEmpty()
        }) {
            if (node.isRemoved) continue
            for (spec in specs) {
                val component = sceneComponentOf(spec)
                if (!node.accepts(component)) continue
                val id = rigComponentId(spec.rigId)
                node.setDefaultComponent(id, component)
            }
        }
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

    fun bindNodes(owner: ModelAttachment, materials: (Material) -> Material): List<RenderModelNode> = buildList {
        for (node in instance.poseNodesByIndex.values) {
            val definition = node.source as NodeDefinition
            val parent = node.poseParent
            node.setModelVisibility(definition.visible && parent?.modelVisible != false, includeChildren = false)
            val binding = RenderModelNode(node, definition, owner, materials)
            if (parent == null) add(binding)
        }
    }

    override fun close() {
        if (ownedScene != null) ownedScene.close()
        else if (!root.isRemoved && !root.scene.isClosed) instance.close()
    }

    companion object {
        fun create(
            parent: Attachment?,
            model: Model,
            root: SceneObject?,
            collectSceneSystems: Boolean,
            asset: String? = null,
        ): ModelRenderScene {
            val scene = if (root == null) Scene(
                ClientSceneContext(),
                parent?.let(::AttachmentSceneTransform),
            ) else null
            try {
                val mount = root ?: checkNotNull(scene).create("model").also {
                    if (asset != null) it.modelMountAsset = asset
                }
                val context =
                    if (collectSceneSystems && (scene != null || parent == null)) mount.scene.context as? ClientSceneContext else null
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
