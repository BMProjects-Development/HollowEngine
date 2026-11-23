package ru.hollowhorizon.hollowengine.client.ui.ide

import kotlinx.serialization.json.Json
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.modelMountOf
import ru.hollowhorizon.hollowengine.client.scene.rigComponentId
import ru.hollowhorizon.hollowengine.client.ui.ide.files.rig.RigModelInfo
import ru.hollowhorizon.hollowengine.client.ui.ide.files.rig.rigText
import ru.hollowhorizon.hollowengine.client.ui.ide.files.rig.title
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.treeLabel
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.vfx.played
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.RigAttachmentTypes
import ru.hollowhorizon.hollowengine.common.models.hasModelArmature
import ru.hollowhorizon.hollowengine.common.models.rigId
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.resolveEditTarget
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeTypes
import java.util.*

/** A model hung as [attachment] on [bone] of the model before it, null [bone] being that model itself. */
internal data class NestStep(val bone: String?, val attachment: String)

/**
 * Where a part of an object is: through the models nested on the way to it, then a bone of the last one,
 * an attachment on that bone, or with neither, the model itself.
 */
internal data class PartPath(
    val steps: List<NestStep> = emptyList(),
    val bone: String? = null,
    val attachment: String? = null,
    val material: String? = null,
    val effectNode: String? = null,
    val componentId: UUID? = null,
    val sceneAddress: SceneAddress? = null,
) {
    val isRigPart: Boolean get() = steps.isNotEmpty() || bone != null || attachment != null || material != null

    fun encode(): String = buildString {
        sceneAddress?.let { append('n').append(Json.encodeToString(SceneAddress.serializer(), it)).append(SEPARATOR) }
        componentId?.let { append('c').append(it).append(SEPARATOR) }
        steps.forEach { step ->
            append('s').append(step.bone.orEmpty()).append(FIELD).append(step.attachment).append(SEPARATOR)
        }
        bone?.let { append('b').append(it).append(SEPARATOR) }
        attachment?.let { append('a').append(it).append(SEPARATOR) }
        material?.let { append('m').append(it).append(SEPARATOR) }
        effectNode?.let { append('v').append(it).append(SEPARATOR) }
    }

    companion object {
        private const val SEPARATOR = '\u001F'
        private const val FIELD = '\u001E'

        fun decode(text: String): PartPath? {
            val steps = ArrayList<NestStep>()
            var bone: String? = null
            var attachment: String? = null
            var material: String? = null
            var effectNode: String? = null
            var componentId: UUID? = null
            var sceneAddress: SceneAddress? = null
            text.split(SEPARATOR).filter { it.isNotEmpty() }.forEach { token ->
                val value = token.substring(1)
                when (token[0]) {
                    's' -> {
                        val (holder, id) = value.split(FIELD).takeIf { it.size == 2 } ?: return null
                        steps += NestStep(holder.ifEmpty { null }, id)
                    }

                    'b' -> bone = value
                    'a' -> attachment = value
                    'm' -> material = value
                    'v' -> effectNode = value
                    'c' -> componentId = runCatching { UUID.fromString(value) }.getOrNull() ?: return null
                    'n' -> sceneAddress =
                        runCatching { Json.decodeFromString(SceneAddress.serializer(), value) }.getOrNull()
                            ?: return null

                    else -> return null
                }
            }
            return PartPath(steps, bone, attachment, material, effectNode, componentId, sceneAddress)
        }
    }
}

internal enum class PartKind { MODEL, BONE, ATTACHMENT, MATERIALS, MATERIAL, EFFECT_NODE, COMPONENT, SCENE_NODE }

/** One part of an object as the scene lists it; [inherited] marks an attachment that comes from a rig file. */
internal data class PartNode(
    val path: PartPath,
    val label: String,
    val icon: String,
    val kind: PartKind,
    val children: List<PartNode>,
    val inherited: Boolean = false,
)

internal data class ModelScopeKey(
    val sceneAddress: SceneAddress?,
    val componentId: UUID?,
    val steps: List<NestStep>,
)

/** An object's model and everything on it, read off the drawn instance. */
internal data class ObjectParts(
    val model: Model?,
    val components: Map<UUID, Any>,
    val roots: List<PartNode>,
    val bones: Map<List<NestStep>, List<String>>,
    val models: Map<List<NestStep>, RigModelInfo>,
    val loading: Boolean,
    val sceneComponents: Map<SceneAddress, Map<UUID, Any>> = emptyMap(),
    val scopedBones: Map<ModelScopeKey, List<String>> = emptyMap(),
    val scopedModels: Map<ModelScopeKey, RigModelInfo> = emptyMap(),
    val sceneModels: Map<Pair<SceneAddress?, UUID>, Model> = emptyMap(),
) {
    fun scopeKey(path: PartPath): ModelScopeKey = ModelScopeKey(
        sceneAddress = if (path.isRigPart) path.sceneAddress else null,
        componentId = if (path.isRigPart) path.componentId else null,
        steps = path.steps,
    )

    fun bonesFor(path: PartPath): List<String> = scopedBones[scopeKey(path)] ?: bones[path.steps].orEmpty()

    fun modelInfoFor(path: PartPath): RigModelInfo =
        scopedModels[scopeKey(path)] ?: models[path.steps] ?: RigModelInfo()

    fun modelFor(path: PartPath): Model? {
        val binding = path.componentId
        return if (binding != null && path.isRigPart) sceneModels[path.sceneAddress to binding] else model
    }

    fun component(path: PartPath): Any? {
        val id = path.componentId ?: return null
        return if (path.sceneAddress == null) components[id] else sceneComponents[path.sceneAddress]?.get(id)
    }

    fun find(path: PartPath): PartNode? {
        fun search(node: PartNode): PartNode? =
            if (node.path == path) node else node.children.firstNotNullOfOrNull(::search)
        return roots.firstNotNullOfOrNull(::search)
    }
}

/** A part of one object. */
internal data class PartRef(val entityId: Int, val uuid: UUID, val path: PartPath)

internal object PartIcons {
    const val MODEL = "hollowengine:textures/gui/icons/files/rig.svg"
    const val BONE = "hollowengine:textures/gui/icons/graph.svg"
    const val MESH = "hollowengine:textures/gui/icons/box.svg"
    const val EFFECT = "hollowengine:textures/gui/icons/files/effect.svg"
    const val ATTACHMENT = "hollowengine:textures/gui/icons/link.svg"
    const val MATERIALS = "hollowengine:textures/gui/icons/files/image.svg"
    const val MATERIAL = "hollowengine:textures/gui/icons/file_image.svg"
    const val ADD = "hollowengine:textures/gui/icons/add.svg"
    const val REMOVE = "hollowengine:textures/gui/icons/remove.svg"
    const val VISIBLE = "hollowengine:textures/gui/icons/visible.svg"
    const val INVISIBLE = "hollowengine:textures/gui/icons/invisible.svg"
}

/** Builds the hierarchy uniformly from an arbitrary [SceneObject] subtree and its active model mounts. */
internal class PartsReader {
    private val sceneComponents = LinkedHashMap<SceneAddress, Map<UUID, Any>>()
    private val sceneModels = HashMap<Pair<SceneAddress?, UUID>, Model>()
    private var worldRoot: SceneObject? = null
    private val bones = HashMap<List<NestStep>, List<String>>()
    private val models = HashMap<List<NestStep>, RigModelInfo>()
    private val scopedBones = HashMap<ModelScopeKey, List<String>>()
    private val scopedModels = HashMap<ModelScopeKey, RigModelInfo>()
    private var modelMountResolver: (SceneObject, UUID?, Model?) -> ClientModelMount? = { _, _, _ -> null }
    private var loading = false

    fun read(
        scene: SceneObject?,
        resolveModelMount: (owner: SceneObject, binding: UUID?) -> ClientModelMount? = { owner, binding ->
            if (binding != null) owner.modelMountOf(binding)
            else ClientModelMount.ofRoot(owner)?.takeIf { it.isMounted }
        },
    ): ObjectParts {
        worldRoot = scene
        modelMountResolver = { owner, binding, _ -> resolveModelMount(owner, binding) }
        val components = scene?.components.orEmpty()
        val roots = if (scene == null) emptyList() else nodeContents(scene, address = null)
        return ObjectParts(
            model = null,
            components = components,
            roots = roots,
            bones = bones,
            models = models,
            loading = loading,
            sceneComponents = sceneComponents,
            scopedBones = scopedBones,
            scopedModels = scopedModels,
            sceneModels = sceneModels,
        )
    }

    fun read(
        model: Model?,
        instance: ClientModelMount?,
        components: Map<UUID, Any>,
        scene: SceneObject? = null,
        resolveModelMount: (owner: SceneObject, binding: UUID, model: Model) -> ClientModelMount? = { _, _, _ -> null },
    ): ObjectParts {
        worldRoot = scene
        modelMountResolver = { owner, binding, spec ->
            if (binding != null && spec != null) resolveModelMount(owner, binding, spec)
            else ClientModelMount.ofRoot(owner)?.takeIf { it.isMounted }
        }
        val roots = buildList {
            if (model != null) add(
                PartNode(
                    PartPath(),
                    modelTitle(model.model),
                    PartIcons.MODEL,
                    PartKind.MODEL,
                    scope(instance, model.rig, emptyList()),
                )
            )
            if (scene != null) {
                addAll(nodeContents(scene, address = null, includeSource = model == null))
            } else {
                addAll(componentRows(components, owner = null))
            }
        }
        return ObjectParts(
            model,
            components,
            roots,
            bones,
            models,
            loading,
            sceneComponents,
            scopedBones,
            scopedModels,
            sceneModels
        )
    }

    private fun nodeContents(
        node: SceneObject,
        address: SceneAddress?,
        includeSource: Boolean = true,
    ): List<PartNode> = buildList {
        if (includeSource && node.hasModelArmature()) {
            val mount = modelMountResolver(node, null, null)
            addAll(scope(mount, ModelRig.EMPTY, emptyList(), modelOwner = address, modelBinding = null))
        }
        val components = node.components
        if (address != null && components.isNotEmpty()) sceneComponents[address] = components
        addAll(componentRows(components, address, node))
        node.children.mapNotNullTo(this, ::sceneNode)
    }

    private fun componentRows(
        components: Map<UUID, Any>,
        address: SceneAddress? = null,
        owner: SceneObject? = null,
    ): List<PartNode> = components.entries.mapNotNull { (id, value) ->
        if (value is ModelArmature ||
            ComponentDescriptorRegistry.descriptorOrNull(value::class)?.serializer?.descriptor?.let(ComponentLabels::isHidden) == true
        ) {
            return@mapNotNull null
        }
        val path = PartPath(componentId = id, sceneAddress = address)
        val children = when {
            value is Model && owner != null -> {
                sceneModels[address to id] = value
                val mount = modelMountResolver(owner, id, value)
                val active = owner.isActive && owner.componentEnabled(id)
                if (mount == null && !active) emptyList()
                else scope(mount, value.rig, emptyList(), modelOwner = address, modelBinding = id)
            }

            value is VfxComponent && value.timeline == null -> value.played()?.nodes.orEmpty()
                .map { effectNode(it, path) }

            else -> emptyList()
        }
        PartNode(
            path,
            if (value is Model) modelTitle(value.model) else componentLabel(value),
            if (value is Model) PartIcons.MODEL else componentIcon(value),
            PartKind.COMPONENT,
            children,
        )
    }

    private fun sceneNode(node: SceneObject): PartNode? {
        if (node.isModelMount || node.modelSource != null) return null
        val address = node.address
        return PartNode(
            path = PartPath(sceneAddress = address),
            label = node.name,
            icon = if (node.hasModelArmature()) PartIcons.MODEL else PartIcons.BONE,
            kind = PartKind.SCENE_NODE,
            children = nodeContents(node, address),
        )
    }

    /**
     * What a model shows: what hangs on the model itself, its bones, then its materials. [own] is the rig
     * this object gives it.
     */
    private fun scope(
        model: ClientModelMount?,
        own: ModelRig,
        steps: List<NestStep>,
        modelOwner: SceneAddress? = null,
        modelBinding: UUID? = null,
    ): List<PartNode> {
        val roots = model?.sceneRoot?.modelChildren().orEmpty()
        if (model == null || model.location != null && roots.isEmpty()) {
            loading = true
            return emptyList()
        }
        val rig = model.rig
        val native =
            model.sceneRoot.sourceReady && worldRoot?.resolveEditTarget(model.sceneRoot.address) === model.sceneRoot
        val names = ArrayList<String>()
        val meshNodes = HashSet<String>()
        val extrusionNodes = HashSet<String>()
        val materials =
            (model.modelMaterials.map { it.name } + rig.materials.keys).filter { it.isNotEmpty() }.distinct().sorted()

        fun bone(node: SceneObject): PartNode {
            val name = node.poseName
            val mesh = (node.modelSource as? NodeDefinition)?.mesh
            names.add(name)
            if (mesh != null) meshNodes.add(name)
            if (mesh?.primitives?.any { it.supportsExtrusion } == true) extrusionNodes.add(name)
            val address = if (native && !node.isSynthetic) node.address else null
            if (address != null && node.components.isNotEmpty()) sceneComponents[address] = node.components
            return PartNode(
                path = if (address == null) PartPath(steps, name, componentId = modelBinding, sceneAddress = modelOwner)
                else PartPath(sceneAddress = address),
                label = name,
                icon = when {
                    rig.bone(name)?.hidden == true -> PartIcons.INVISIBLE
                    mesh != null -> PartIcons.MESH
                    else -> PartIcons.BONE
                },
                kind = PartKind.BONE,
                children = buildList {
                    addAll(
                        attachments(
                            node,
                            name,
                            rig,
                            own,
                            steps,
                            native = address != null,
                            modelOwner,
                            modelBinding
                        )
                    )
                    if (address != null) {
                        if (node.hasModelArmature()) {
                            val nestedMount = modelMountResolver(node, null, null)
                            addAll(scope(nestedMount, ModelRig.EMPTY, emptyList(), modelOwner = address, modelBinding = null))
                        }
                        addAll(componentRows(node.components, address, node))
                    }
                    for (child in node.physicalChildren) {
                        if (child.modelSource != null) add(bone(child))
                        else if (address != null && child.createdId != null) sceneNode(child)?.let(::add)
                    }
                },
            )
        }

        val boneRows = roots.map(::bone)
        val info = RigModelInfo(materials, meshNodes, extrusionNodes)
        bones[steps] = names
        models[steps] = info
        scopedBones[ModelScopeKey(modelOwner, modelBinding, steps)] = names
        scopedModels[ModelScopeKey(modelOwner, modelBinding, steps)] = info

        val materialRows = materials.map { name ->
            PartNode(
                PartPath(steps, material = name, componentId = modelBinding, sceneAddress = modelOwner),
                name,
                PartIcons.MATERIAL,
                PartKind.MATERIAL,
                emptyList(),
                inherited = name !in own.materials
            )
        }
        val materialGroup = PartNode(
            PartPath(steps, material = "", componentId = modelBinding, sceneAddress = modelOwner),
            rigText("materials"),
            PartIcons.MATERIALS,
            PartKind.MATERIALS,
            materialRows
        )
        return attachments(
            model.sceneRoot,
            null,
            rig,
            own,
            steps,
            modelOwner = modelOwner,
            modelBinding = modelBinding
        ) + boneRows + listOfNotNull(materialGroup.takeIf { materialRows.isNotEmpty() })
    }

    private fun SceneObject.modelChildren() = physicalChildren.filter { it.modelSource != null }

    private fun attachments(
        holder: SceneObject?,
        bone: String?,
        rig: ModelRig,
        own: ModelRig,
        steps: List<NestStep>,
        native: Boolean = false,
        modelOwner: SceneAddress? = null,
        modelBinding: UUID? = null,
    ): List<PartNode> = rig.holder(bone).attachments.mapNotNull { spec ->
        if (native && ComponentDescriptorRegistry.descriptorOrNull(spec::class) != null) return@mapNotNull null
        val path = PartPath(steps, bone, spec.rigId, componentId = modelBinding, sceneAddress = modelOwner)
        attachmentNode(spec, path, holder, own.holder(bone).attachment(spec.rigId) == null, modelOwner, modelBinding)
    }

    private fun attachmentNode(
        spec: Any,
        path: PartPath,
        holder: SceneObject? = null,
        inherited: Boolean = false,
        modelOwner: SceneAddress? = null,
        modelBinding: UUID? = null,
    ): PartNode {
        val children = when (spec) {
            is Model -> {
                val nested = holder?.modelMountOf(rigComponentId(spec.id))
                scope(nested, spec.rig, path.steps + NestStep(path.bone, spec.id), modelOwner, modelBinding)
            }

            is VfxComponent -> spec.played()?.nodes.orEmpty().map { effectNode(it, path) }
            else -> emptyList()
        }
        return PartNode(
            path = path,
            label = attachmentLabel(spec),
            icon = componentIcon(spec),
            kind = PartKind.ATTACHMENT,
            children = children,
            inherited = inherited,
        )
    }

    private fun effectNode(node: VfxNodeSpec, attachment: PartPath): PartNode = PartNode(
        path = attachment.copy(effectNode = node.id),
        label = node.treeLabel(),
        icon = VfxNodeTypes.of(node)?.icon ?: PartIcons.EFFECT,
        kind = PartKind.EFFECT_NODE,
        children = node.children.map { effectNode(it, attachment) },
    )

    private fun modelTitle(path: String): String = fileName(path) ?: rigText("model")
}

internal fun attachmentLabel(spec: Any): String = when (spec) {
    is Model -> fileName(spec.model) ?: spec.id
    is VfxComponent -> fileName(spec.effect)?.let { if (spec.ownEffect != null) "$it *" else it } ?: spec.id
    else -> "${RigAttachmentTypes.of(spec).title()} (${spec.rigId})"
}

private fun fileName(path: String): String? = path.substringAfterLast('/').substringBeforeLast('.').ifBlank { null }
