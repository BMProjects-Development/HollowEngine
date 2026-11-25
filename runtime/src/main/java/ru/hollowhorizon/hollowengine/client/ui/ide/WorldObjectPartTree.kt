package ru.hollowhorizon.hollowengine.client.ui.ide

import kotlinx.serialization.json.Json
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.treeLabel
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentLabels
import ru.hollowhorizon.hollowengine.client.vfx.played
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.hasModelArmature
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeTypes
import java.util.*

/** Where an item in an object's scene tree lives: a node address, an optional component UUID, and an optional effect node. */
internal data class PartPath(
    val effectNode: String? = null,
    val componentId: UUID? = null,
    val sceneAddress: SceneAddress? = null,
) {
    fun encode(): String = buildString {
        sceneAddress?.let { append('n').append(Json.encodeToString(SceneAddress.serializer(), it)).append(SEPARATOR) }
        componentId?.let { append('c').append(it).append(SEPARATOR) }
        effectNode?.let { append('v').append(it).append(SEPARATOR) }
    }

    companion object {
        private const val SEPARATOR = '\u001F'

        fun decode(text: String): PartPath? {
            var effectNode: String? = null
            var componentId: UUID? = null
            var sceneAddress: SceneAddress? = null
            text.split(SEPARATOR).filter { it.isNotEmpty() }.forEach { token ->
                val value = token.substring(1)
                when (token[0]) {
                    'v' -> effectNode = value
                    'c' -> componentId = runCatching { UUID.fromString(value) }.getOrNull() ?: return null
                    'n' -> sceneAddress =
                        runCatching { Json.decodeFromString(SceneAddress.serializer(), value) }.getOrNull()
                            ?: return null

                    else -> return null
                }
            }
            return PartPath(effectNode, componentId, sceneAddress)
        }
    }
}

internal enum class PartKind { BONE, EFFECT_NODE, COMPONENT, SCENE_NODE }

internal data class PartNode(
    val path: PartPath,
    val label: String,
    val icon: String,
    val kind: PartKind,
    val children: List<PartNode>,
)

/** An object's scene tree and components. */
internal data class ObjectParts(
    val components: Map<UUID, Any>,
    val roots: List<PartNode>,
    val loading: Boolean,
    val sceneComponents: Map<SceneAddress, Map<UUID, Any>> = emptyMap(),
) {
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

internal data class PartRef(val entityId: Int, val uuid: UUID, val path: PartPath)

internal object PartIcons {
    const val MODEL = "hollowengine:textures/gui/icons/files/rig.svg"
    const val BONE = "hollowengine:textures/gui/icons/graph.svg"
    const val MESH = "hollowengine:textures/gui/icons/box.svg"
    const val EFFECT = "hollowengine:textures/gui/icons/files/effect.svg"
    const val ATTACHMENT = "hollowengine:textures/gui/icons/link.svg"
    const val ADD = "hollowengine:textures/gui/icons/add.svg"
    const val REMOVE = "hollowengine:textures/gui/icons/remove.svg"
    const val VISIBLE = "hollowengine:textures/gui/icons/visible.svg"
    const val INVISIBLE = "hollowengine:textures/gui/icons/invisible.svg"
}

/** Builds the scene tree uniformly from any [SceneObject] hierarchy. */
internal class PartsReader {
    private val sceneComponents = LinkedHashMap<SceneAddress, Map<UUID, Any>>()
    private var modelMountResolver: (SceneObject) -> ClientModelMount? = { null }
    private var loading = false

    fun read(
        scene: SceneObject?,
        resolveModelMount: (owner: SceneObject) -> ClientModelMount? = { owner ->
            ClientModelMount.ofRoot(owner)?.takeIf { it.isMounted }
        },
    ): ObjectParts {
        modelMountResolver = resolveModelMount
        val components = scene?.components.orEmpty()
        val roots = if (scene == null) emptyList() else nodeContents(scene, address = null)
        return ObjectParts(
            components = components,
            roots = roots,
            loading = loading,
            sceneComponents = sceneComponents,
        )
    }

    private fun nodeContents(node: SceneObject, address: SceneAddress?): List<PartNode> = buildList {
        if (node.hasModelArmature()) {
            val mount = modelMountResolver(node)
            if (mount == null || (mount.location != null && node.children.none { it.modelSource != null })) {
                loading = true
            }
        }
        val components = node.components
        if (address != null && components.isNotEmpty()) sceneComponents[address] = components
        addAll(componentRows(components, address))
        for (child in node.children) {
            if (child.modelSource != null) add(boneNode(child))
            else add(sceneNode(child))
        }
    }

    private fun boneNode(node: SceneObject): PartNode {
        val address = node.address
        val definition = node.modelSource as? NodeDefinition
        val hasMesh = definition?.mesh != null || node.components.values.any { it is Mesh }
        return PartNode(
            path = PartPath(sceneAddress = address),
            label = node.poseName,
            icon = when {
                !node.enabled -> PartIcons.INVISIBLE
                hasMesh -> PartIcons.MESH
                else -> PartIcons.BONE
            },
            kind = PartKind.BONE,
            children = nodeContents(node, address),
        )
    }

    private fun sceneNode(node: SceneObject): PartNode {
        val address = node.address
        return PartNode(
            path = PartPath(sceneAddress = address),
            label = node.name,
            icon = if (node.hasModelArmature()) PartIcons.MODEL else PartIcons.BONE,
            kind = PartKind.SCENE_NODE,
            children = nodeContents(node, address),
        )
    }

    private fun componentRows(components: Map<UUID, Any>, address: SceneAddress? = null): List<PartNode> =
        components.entries.mapNotNull { (id, value) ->
            if (value is ModelArmature ||
                ComponentDescriptorRegistry.descriptorOrNull(value::class)?.serializer?.descriptor?.let(ComponentLabels::isHidden) == true
            ) {
                return@mapNotNull null
            }
            val path = PartPath(componentId = id, sceneAddress = address)
            val children = if (value is VfxComponent && value.timeline == null) {
                value.played()?.nodes.orEmpty().map { effectNode(it, path) }
            } else {
                emptyList()
            }
            PartNode(
                path = path,
                label = componentLabel(value),
                icon = componentIcon(value),
                kind = PartKind.COMPONENT,
                children = children,
            )
        }

    private fun effectNode(node: VfxNodeSpec, attachment: PartPath): PartNode = PartNode(
        path = attachment.copy(effectNode = node.id),
        label = node.treeLabel(),
        icon = VfxNodeTypes.of(node)?.icon ?: PartIcons.EFFECT,
        kind = PartKind.EFFECT_NODE,
        children = node.children.map { effectNode(it, attachment) },
    )
}
