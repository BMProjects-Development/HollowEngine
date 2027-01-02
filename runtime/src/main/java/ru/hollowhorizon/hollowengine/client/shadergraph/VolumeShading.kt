package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.PRINCIPLED_VOLUME
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.PROPERTY
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeLibrary.VOLUME_INFO
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinType.FLOAT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinType.VEC3
import ru.hollowhorizon.hollowengine.generated.Assets

enum class VolumeMode(val key: String) {
    INTERIOR("interior"), SHELL("shell")
}

object VolumeOutputs {
    const val DENSITY = "Density"
    const val COLOR = "Color"
    const val ANISOTROPY = "Anisotropy"
    const val EMISSION = "Emission"
    const val STRENGTH = "Emission Strength"
    const val THICKNESS = "Shell Thickness"
    const val DEFAULT_THICKNESS = 0.25f
}

internal val ShaderGraphNode.volumeMode: VolumeMode
    get() = VolumeMode.entries.firstOrNull { it.key == options["volume_mode"] } ?: VolumeMode.INTERIOR

/** Shell bounds are needed before sampling. The half-width in blocks must be constant across the draw. */
internal fun ShaderGraph.shellThickness(): ShaderScalar? {
    var current = volumeNode ?: return null
    if (current.volumeMode != VolumeMode.SHELL) return null
    var pin = VolumeOutputs.THICKNESS
    var fallback = VolumeOutputs.DEFAULT_THICKNESS
    val visited = hashSetOf<String>()
    while (visited.add(current.id)) {
        if (linkInto(current.id, pin) == null) {
            return ShaderScalar.Literal(current.values[pin]?.firstOrNull() ?: fallback)
        }
        val source = sourceOf(current, pin) ?: return null
        current = node(source.from) ?: return null
        if (current.type == PROPERTY) {
            return property(current.options["property"].orEmpty())?.takeIf { it.type == ShaderType.FLOAT }
                ?.let(ShaderScalar::Property)
        }
        val input = ShaderNodeTypes.of(current)?.output(source.output)?.forwarded ?: return null
        if (input.type != FLOAT || input.fallback != null) return null
        pin = input.name
        fallback = input.default.firstOrNull() ?: 0f
    }
    return null
}

internal val principledVolume = shaderNode(PRINCIPLED_VOLUME, ShaderNodeCategory.SHADING) {
    noPreview()
    option("volume_mode", *VolumeMode.entries.map { it.key }.toTypedArray())
    toggle("self_shadow")
    input("Volume", type = ShaderPinType.BUNDLE)
    input(VolumeOutputs.THICKNESS, VolumeOutputs.DEFAULT_THICKNESS, type = FLOAT, shownFor = { it.volumeMode == VolumeMode.SHELL })
    input(VolumeOutputs.DENSITY, 1f, type = FLOAT)
    input(VolumeOutputs.COLOR, 0.8f, 0.8f, 0.8f, type = VEC3, color = true)
    input(VolumeOutputs.ANISOTROPY, 0f, type = FLOAT)
    input(VolumeOutputs.EMISSION, 0f, 0f, 0f, type = VEC3, color = true)
    input(VolumeOutputs.STRENGTH, 1f, type = FLOAT)
    output("Volume", ShaderPinType.VOLUME) { error("Unresolved volume output") }
}

internal val volumeInputs = ShaderInput.volumeOnly + setOf(
    OBJECT_POSITION, POSITION, VIEW_DIRECTION, NORMAL, UV, TEXTURE_UV, FRAME_UV, COLOR, TIME, MAIN_TEXTURE,
)

internal val volumeInfo = shaderNode(VOLUME_INFO, ShaderNodeCategory.INPUT) {
    group("volume")
    icon(Assets.Hollowengine.Textures.Gui.Icons.Graph.COORDINATES_ID)
    noPreview()
    fun channel(name: String, input: ShaderInput) {
        output(name, ShaderPinType.of(input.type)) { read(input) }
    }
    channel("Local Position", OBJECT_POSITION)
    channel("Generated", GENERATED)
    channel("Generated Step", GENERATED_STEP)
    channel("World Position", WORLD_POSITION)
    channel("View Direction", VIEW_DIRECTION)
    channel("Boundary Distance", BOUNDARY_DISTANCE)
    channel("Surface Distance", SURFACE_DISTANCE)
    channel("Surface Normal", NORMAL)
    channel("UV", UV)
    channel("Age", AGE)
    channel("Along", ALONG)
}

/** Only shared expressions and the requested output tree participate in validation and code generation. */
internal fun ShaderGraph.materialPass(volume: Boolean): ShaderGraph {
    val sink = materialOutput ?: return this
    if (sink.hasVolumeExport || linkInto(sink.id, "Volume") == null || !volume && linkInto(sink.id, "Surface") == null) return this
    val incoming = links.groupBy { it.to }
    val live = linkedSetOf(sink.id)
    fun visit(id: String) {
        if (live.add(id)) incoming[id]?.forEach { visit(it.from) }
    }
    val selected = incoming[sink.id].orEmpty().filter { (it.input == "Volume") == volume }
    selected.forEach { visit(it.from) }
    return copy(
        nodes = nodes.filter { it.id in live },
        links = links.filter { if (it.to == sink.id) it in selected else it.to in live },
    )
}

/** Material bindings supply the uniforms. Emission is linear radiance per block, independent of extinction. */
fun ShaderGraphCode.volumeFunction(): String = buildString {
    require(diagnostics.isEmpty()) { diagnostics.joinToString() }
    require(shading == PRINCIPLED_VOLUME) { "Expected a volume graph" }
    for (library in fragmentLibraries) appendLine(library.code.trimIndent())
    if (FRAME_UV in inputs || TEXTURE_UV in inputs) {
        appendLine("uniform vec4 he_FrameUV;")
        appendLine("vec2 sg_frame_uv(vec2 uv) { return he_FrameUV.xy + uv * he_FrameUV.zw; }")
    }
    append(volumeBody(fragment, outputs, inputs))
}

internal fun volumeBody(
    fragment: ShaderStageCode, outputs: Map<String, String>, inputs: Set<ShaderInput>, preview: Boolean = false,
): String = buildString {
    appendLine("void sg_volume(vec3 sg_object_position, vec3 sg_generated, vec3 sg_world_position,")
    appendLine("               vec3 sg_position, vec3 sg_view_direction, float sg_boundary, float sg_surfaceDistance,")
    appendLine("               vec3 sg_normal, vec2 sg_uv, float sg_age, float sg_along, vec4 sg_color, vec3 sg_generated_step,")
    appendLine("               out float density, out vec3 albedo, out float anisotropy, out vec3 emission) {")
    if (TEXTURE_UV in inputs) appendLine("    vec2 sg_texture_uv = sg_frame_uv(sg_uv);")
    if (preview) appendLine("    float sg_time = PreviewTime;")
    appendLine(fragment.text.prependIndent("    "))
    appendLine("    density = max(${outputs.getValue(VolumeOutputs.DENSITY)}, 0.0);")
    appendLine("    albedo = clamp(${outputs.getValue(VolumeOutputs.COLOR)}, 0.0, 1.0);")
    appendLine("    anisotropy = clamp(${outputs.getValue(VolumeOutputs.ANISOTROPY)}, -0.99, 0.99);")
    val color = outputs.getValue(VolumeOutputs.EMISSION)
    val strength = outputs.getValue(VolumeOutputs.STRENGTH)
    appendLine("    emission = max($color, vec3(0.0)) * max($strength, 0.0);")
    appendLine("}")
}
