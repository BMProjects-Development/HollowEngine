package ru.hollowhorizon.hollowengine.client.shadergraph

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import ru.hollowhorizon.hollowengine.common.models.MaterialState
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.generated.Assets

/** What a graph shades, which decides its output node and the engine [inputs] it can read. */
@Serializable
enum class ShaderTarget(val extension: String, val inputs: Set<ShaderInput>) {
    /** A material. Surface and volume passes have separate input sets. */
    SURFACE(".material", ShaderInput.entries.toSet() - ShaderInput.postInputs - ShaderInput.volumeOnly -
        ShaderInput.NODE_POSITION - ShaderInput.SCREEN_PROJECTION),

    POST(".post",
        setOf(
            ShaderInput.UV, ShaderInput.TEXTURE_UV, ShaderInput.FRAME_UV, ShaderInput.SCREEN_UV, ShaderInput.TIME,
            ShaderInput.POSITION, ShaderInput.VIEW_DIRECTION, ShaderInput.MAIN_TEXTURE, ShaderInput.SCENE_DEPTH,
            ShaderInput.SCENE_COLOR, ShaderInput.NODE_POSITION,
            ShaderInput.SCREEN_PROJECTION,
        ) + ShaderInput.postInputs
    ),
    FUNCTION(".shaderfunc", ShaderInput.entries.toSet());

    companion object {
        fun fromPath(path: String): ShaderTarget? = entries.firstOrNull { path.endsWith(it.extension, true) }
    }
}

/** [name] is the link key. A label can change independently of saved links and callers. */
@Serializable
data class ShaderSocket(
    val name: String,
    val type: ShaderType,
    val default: List<Float> = emptyList(),
    val optional: Boolean = false,
    val label: String = "",
    val fields: List<ShaderSocket> = emptyList(),
)

/**
 * One node of a graph: its kind, where it sits on the canvas, the values its unconnected inputs take
 * and the choices it offers, such as which property a property node reads.
 */
@Serializable
data class ShaderGraphNode(
    val id: String,
    val type: String,
    val x: Float = 0f,
    val y: Float = 0f,
    val values: Map<String, List<Float>> = emptyMap(),
    val options: Map<String, String> = emptyMap(),
    val preview: Boolean? = null,
    val collapsed: Boolean = false,
    val fields: List<ShaderSocket> = emptyList(),
    val results: List<ShaderSocket> = emptyList(),
)

/** What the previews of the editor draw a graph on. */
@Serializable
enum class ShaderPreviewMesh {
    QUAD, SPHERE, CUBE,
}

/**
 * How the editor previews a graph. It is kept with the graph so it opens the way it was left, but
 * nothing outside the editor reads it.
 */
@Serializable
data class ShaderGraphPreview(
    val mesh: ShaderPreviewMesh = ShaderPreviewMesh.SPHERE,
    val rotate: Boolean = true,
    val texture: String = DEFAULT_TEXTURE,
    val scene: String = "",
    val sceneDepth: String = DEFAULT_SCENE_DEPTH,
    val volume: Boolean = false,
) {
    companion object {
        const val DEFAULT_TEXTURE = Mesh.WHITE_TEXTURE
        const val DEFAULT_SCENE = Assets.Hollowengine.Textures.Gui.Preview.SAMPLER_PREVIEW_ID
        const val DEFAULT_SCENE_DEPTH = Assets.Hollowengine.Textures.Gui.Preview.DEPTH_PREVIEW_ID

        const val SCREEN_ASPECT = 0.8f
    }
}

/** A link from an output of one node to an input of another. */
@Serializable
data class ShaderGraphLink(
    val from: String,
    val output: String,
    val to: String,
    val input: String,
)

/**
 * Nodes put together under a title, for the author to find their way to organize the graph.
 */
@Serializable
data class ShaderGraphGroup(
    val id: String,
    val title: String = "",
    val nodes: List<String> = emptyList(),
    val collapsed: Boolean = false,
    val color: String = "",
)

/**
 * A value the graph leaves to whoever uses it: each material that names the graph sets its own. It
 * reaches the shader as a uniform, or a sampler for a texture, under [name].
 */
@Serializable
data class ShaderGraphProperty(
    val name: String,
    val type: ShaderType = ShaderType.FLOAT,
    val default: List<Float> = emptyList(),
    val texture: String = "",
    val conditions: List<ShaderCondition> = emptyList(),
    val label: String = "",
    val group: String = "",
    val description: String = "",
    val min: Float? = null,
    val max: Float? = null,
    val step: Float? = null,
    @Transient val requiredTexture: String? = null,
) {
    init {
        require(min == null || min.isFinite())
        require(max == null || max.isFinite())
        require(min == null || max == null || min < max) { "Invalid range for $name" }
        require(step == null || step.isFinite() && step > 0f) { "Invalid step for $name" }
    }
}

/** Shared expression graph. The document type determines its output and available inputs. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ShaderGraph(
    @EncodeDefault val version: Int = CURRENT_VERSION,
    val target: ShaderTarget = ShaderTarget.SURFACE,
    val nodes: List<ShaderGraphNode> = emptyList(),
    val links: List<ShaderGraphLink> = emptyList(),
    val properties: List<ShaderGraphProperty> = emptyList(),
    val preview: ShaderGraphPreview = ShaderGraphPreview(),
    val groups: List<ShaderGraphGroup> = emptyList(),
    val filterLabel: String = "",
    val state: MaterialState = MaterialState(),
) {
    internal val usage by lazy { ShaderConditions(properties) }

    val functionPaths: Set<String> by lazy {
        buildSet {
            for (node in nodes) {
                if (node.type == ShaderNodeLibrary.FUNCTION_CALL) node.options["path"]?.let(::add)
            }
        }
    }

    internal val materialOutput by lazy { nodes.firstOrNull { it.type == ShaderNodeLibrary.MATERIAL_OUTPUT } }

    internal fun sourceOf(destination: ShaderGraphNode, input: String): ShaderGraphLink? {
        val seen = hashSetOf<String>()
        var link = linkInto(destination.id, input)
        while (link != null && seen.add(link.from)) {
            val source = node(link.from) ?: break
            if (source.type != ShaderNodeLibrary.REROUTE) return link
            link = linkInto(source.id, ShaderNodeLibrary.REROUTE_INPUT)
        }
        return null
    }

    internal val shadingNode: ShaderGraphNode? by lazy {
        materialOutput?.let { sourceOf(it, "Surface") }?.takeIf { it.output == "BSDF" }?.let { node(it.from) }
    }

    internal val volumeNode: ShaderGraphNode? by lazy {
        materialOutput?.takeUnless { it.hasVolumeExport }?.let { sourceOf(it, "Volume") }
            ?.takeIf { it.output == "Volume" }?.let { node(it.from) }
            ?.takeIf { it.type == ShaderNodeLibrary.PRINCIPLED_VOLUME }
    }

    val hasSurface: Boolean by lazy {
        target == ShaderTarget.SURFACE && (shadingNode != null || nodes.any { it.type == ShaderNodeLibrary.SURFACE_OUTPUT })
    }
    val hasVolume: Boolean get() = target == ShaderTarget.SURFACE && volumeNode != null
    internal val previewVolume: Boolean get() = hasVolume && (!hasSurface || preview.volume)
    val volumeMode: VolumeMode get() = volumeNode?.volumeMode ?: VolumeMode.INTERIOR
    val volumeSelfShadow: Boolean get() = volumeNode?.options?.get("self_shadow") == "true"
    val volumeThickness: ShaderScalar by lazy { shellThickness() ?: ShaderScalar.Literal(0f) }

    val isPrincipled: Boolean get() = shadingNode?.type == ShaderNodeLibrary.PRINCIPLED

    fun node(id: String): ShaderGraphNode? = nodes.firstOrNull { it.id == id }

    fun group(id: String): ShaderGraphGroup? = groups.firstOrNull { it.id == id }

    fun groupOf(node: String): ShaderGraphGroup? = groups.firstOrNull { node in it.nodes }

    fun linkInto(node: String, input: String): ShaderGraphLink? = links.lastOrNull { it.to == node && it.input == input }

    fun property(name: String): ShaderGraphProperty? = properties.firstOrNull { it.name == name }

    companion object {
        const val CURRENT_VERSION = 2
    }
}

/** How a graph is stored: JSON, with what equals the defaults left out. */
object ShaderGraphFormat {
    private val json = Json {
        prettyPrint = true
        encodeDefaults = false
        ignoreUnknownKeys = true
    }

    fun read(text: String): ShaderGraph {
        if (text.isBlank()) return ShaderGraph()
        val graph = json.decodeFromString(ShaderGraph.serializer(), text)
        require(graph.version in 1..ShaderGraph.CURRENT_VERSION) { "Unsupported graph version ${graph.version}" }
        return graph.copy(version = ShaderGraph.CURRENT_VERSION).withMaterialOutput()
    }

    fun read(text: String, path: String): ShaderGraph {
        val target = requireNotNull(ShaderTarget.fromPath(path)) { "Unknown graph extension: $path" }
        val graph = if (text.isBlank()) ShaderNodeLibrary.default(target) else read(text)
        require(graph.target == target) { "Expected $target at $path, found ${graph.target}" }
        return graph
    }

    fun write(graph: ShaderGraph): String = json.encodeToString(ShaderGraph.serializer(), graph.withMaterialOutput())
}
