package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeCategory.*
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderNodeCategory.TEXTURE
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinType.FLOAT
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinType.VEC2
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinType.VEC3
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderPinType.VEC4
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.Principled
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.models.DEFAULT_MODEL_MATERIAL
import ru.hollowhorizon.hollowengine.generated.Assets

/** The kinds of node the engine ships, in the order the add menu lists them. */
object ShaderNodeLibrary {
    const val COMBINE_BUNDLE = "hollowengine:bundle/combine"
    const val SEPARATE_BUNDLE = "hollowengine:bundle/separate"
    const val JOIN_BUNDLE = "hollowengine:bundle/join"
    const val FUNCTION_INPUT = "hollowengine:function/input"
    const val FUNCTION_OUTPUT = "hollowengine:function/output"
    const val FUNCTION_CALL = "hollowengine:function/call"
    const val MATERIAL_OUTPUT = "hollowengine:output/material"
    const val PRINCIPLED = "hollowengine:shading/principled"
    const val PRINCIPLED_VOLUME = "hollowengine:shading/principled_volume"
    const val VOLUME_INFO = "hollowengine:input/volume_info"
    const val UNLIT = "hollowengine:shading/unlit"
    const val BASE_SURFACE = "hollowengine:input/base_surface"
    internal const val SURFACE_OUTPUT = "hollowengine:output/surface"
    const val POST_OUTPUT = "hollowengine:output/post"
    const val PROPERTY = "hollowengine:input/property"
    const val EXPRESSION = ShaderMathNodes.EXPRESSION
    const val REROUTE = "hollowengine:reroute"
    const val REROUTE_INPUT = "In"
    const val REROUTE_OUTPUT = "Out"

    val all: List<ShaderNodeType> by lazy {
        inputs() + uv() + texture() + labPbr + postNodes + output() + ShaderMathNodes.all + ShaderNormalNodes.all + ShaderRayNodes.all + reroute() +
            ShaderInterfaceNodes.all + listOf(Principled.node, unlitNode, baseSurfaceNode, principledVolume, volumeInfo)
    }

    /** What a new graph of [target] starts as. */
    fun default(target: ShaderTarget): ShaderGraph = when (target) {
        ShaderTarget.SURFACE -> defaultSurface()
        ShaderTarget.POST -> defaultPost()
        ShaderTarget.FUNCTION -> ShaderInterfaceNodes.defaultFunction()
    }

    fun call(path: String, graph: ShaderGraph) = ShaderInterfaceNodes.call(path, graph)

    fun defaultPbr(): ShaderGraph = materialTemplate(DEFAULT_MODEL_MATERIAL)

    val volumeTemplates = listOf("fog", "ground_fog", "cloud", "smoke", "light_beam", "aura")

    fun defaultVolume(name: String = volumeTemplates.first()): ShaderGraph {
        require(name in volumeTemplates) { "Unknown volume template $name" }
        return materialTemplate("hollowengine:materials/$name.material")
    }

    private fun materialTemplate(location: String): ShaderGraph {
        val path = ResourceLocation.parse(location)
        val source = EngineAssets.readBytesOrThrow(path, LogicalSide.CLIENT).decodeToString()
        return ShaderGraphFormat.read(source, location)
    }

    /** What a new post effect starts as: the frame passed through untouched. */
    fun defaultPost() = ShaderGraph(
        target = ShaderTarget.POST,
        nodes = listOf(
            ShaderGraphNode("scene", "hollowengine:input/source", x = -300f, y = 0f),
            ShaderGraphNode("output", POST_OUTPUT, x = -60f, y = 0f),
        ),
        links = listOf(ShaderGraphLink("scene", "RGB", "output", PostOutputs.COLOR)),
    )

    /** Models and particles both supply base color and opacity in their own working color space. */
    fun defaultSurface() = ShaderGraph(
        nodes = listOf(
            ShaderGraphNode("base", BASE_SURFACE, -560f),
            ShaderGraphNode("channels", SEPARATE_BUNDLE, -280f, fields = listOf(
                ShaderSocket("BaseColor", ShaderType.VEC3), ShaderSocket("Alpha", ShaderType.FLOAT),
            )),
            ShaderGraphNode("unlit", UNLIT),
            ShaderGraphNode("output", MATERIAL_OUTPUT, 280f),
        ),
        links = listOf(
            ShaderGraphLink("base", "Surface", "channels", "Bundle"),
            ShaderGraphLink("channels", "BaseColor", "unlit", "BaseColor"),
            ShaderGraphLink("channels", "Alpha", "unlit", "Alpha"),
            ShaderGraphLink("unlit", "BSDF", "output", "Surface"),
        ),
    )

    private fun inputs() = listOf(
        engineInput("uv", ShaderInput.UV, "UV", "coordinates"),
        engineInput("texture_uv", ShaderInput.TEXTURE_UV, "UV", "coordinates"),
        engineInput("position", ShaderInput.POSITION, "Position", "coordinates"),
        engineInput("object_position", ShaderInput.OBJECT_POSITION, "Position", "coordinates"),
        engineInput("normal", ShaderInput.NORMAL, "Normal"),
        engineInput("view_direction", ShaderInput.VIEW_DIRECTION, "Direction"),
        engineInput("screen_uv", ShaderInput.SCREEN_UV, "UV", "coordinates"),
        engineInput("node_position", ShaderInput.NODE_POSITION, "Position", "coordinates"),

        shaderNode("hollowengine:input/vertex_color", INPUT) {
            group("surface")
            noPreview()
            reads(ShaderInput.COLOR)
            icon(Assets.Hollowengine.Textures.Gui.Icons.Graph.COLOR_ID)
            output("RGBA", VEC4) { read(ShaderInput.COLOR) }
            output("RGB", VEC3) { "${read(ShaderInput.COLOR)}.rgb" }
            output("A", FLOAT) { "${ShaderInput.COLOR.glsl}.a" }
        },

        shaderNode("hollowengine:input/time", INPUT) {
            group("time")
            icon(Assets.Hollowengine.Textures.Gui.Icons.Graph.TIME_ID)
            noPreview()
            reads(ShaderInput.TIME)
            output("Time", FLOAT) { ShaderInput.TIME.glsl }
            output("Sine", FLOAT) { "sin(${ShaderInput.TIME.glsl})" }
        },

        shaderNode("hollowengine:input/scene_depth", INPUT) {
            group("scene")
            noPreview()
            fragmentOnly()
            output("Scene", FLOAT, reads = setOf(ShaderInput.SCENE_DEPTH)) { ShaderInput.SCENE_DEPTH.glsl }
            output("Fragment", FLOAT, reads = setOf(ShaderInput.FRAGMENT_DEPTH)) { ShaderInput.FRAGMENT_DEPTH.glsl }
            output("Difference", FLOAT, reads = setOf(ShaderInput.SCENE_DEPTH, ShaderInput.FRAGMENT_DEPTH)) {
                "${output("Scene")} - ${output("Fragment")}"
            }
        },

        shaderNode("hollowengine:input/source", INPUT) {
            group("scene")
            reads(ShaderInput.SOURCE)
            fragmentOnly()
            icon(Assets.Hollowengine.Textures.Gui.Icons.Graph.COLOR_ID)
            val uv = input("UV", type = VEC2, fallback = ShaderInput.UV)
            output("RGBA", VEC4) { "sg_source(${uv.code})" }
            output("RGB", VEC3) { "${output("RGBA")}.rgb" }
            output("A", FLOAT) { "${output("RGBA")}.a" }
        },
        engineInput("logical_size", ShaderInput.LOGICAL_SIZE, "Size"),
        engineInput("resolution", ShaderInput.RESOLUTION, "Size"),
        engineInput("texel_size", ShaderInput.TEXEL_SIZE, "Size"),
        engineInput("pixel_scale", ShaderInput.PIXEL_SCALE, "Scale"),

        shaderNode("hollowengine:input/scene_color", INPUT) {
            group("scene")
            noPreview()
            reads(ShaderInput.SCENE_COLOR)
            icon(Assets.Hollowengine.Textures.Gui.Icons.Graph.COLOR_ID)
            fragmentOnly()
            val uv = input("UV", type = VEC2, fallback = ShaderInput.SCREEN_UV)
            output("RGB", VEC3) { "${ShaderInput.SCENE_COLOR.glsl}(${uv.code})" }
        },

        constant("float", FLOAT, 0f),
        constant("vector2", VEC2, 0f, 0f),
        constant("vector3", VEC3, 0f, 0f, 0f),
        constant("vector4", VEC4, 0f, 0f, 0f, 0f),
        shaderNode("hollowengine:input/color", INPUT) {
            group("value")
            noPreview()
            icon(Assets.Hollowengine.Textures.Gui.Icons.Graph.COLOR_ID)
            val color = input("Color", 1f, 1f, 1f, 1f, type = VEC4, color = true)
            output("RGBA", VEC4) { color.code }
            output("RGB", VEC3) { "${output("RGBA")}.rgb" }
        },
        shaderNode(PROPERTY, INPUT) {
            group("value")
            noPreview()
            property("property")
            icon(Assets.Hollowengine.Textures.Gui.Icons.Graph.PROPERTY_ID)
            output("Out", { graph.property(node.options["property"].orEmpty())?.type?.let(ShaderPinType::of) }) {
                propertyUniform(option("property"))
            }
        },
        shaderNode("hollowengine:input/main_texture", INPUT) {
            group("value")
            reads(ShaderInput.MAIN_TEXTURE)
            icon(Assets.Hollowengine.Textures.Gui.Icons.Graph.TEXTURE_ID)
            output("Texture", ShaderPinType.TEXTURE) { ShaderInput.MAIN_TEXTURE.glsl }
        },
    )

    private fun uv() = listOf(
        shaderNode("hollowengine:uv/tiling_offset", UV) {
            val uv = input("UV", type = VEC2, fallback = ShaderInput.UV)
            val tiling = input("Tiling", 1f, 1f, type = VEC2)
            val offset = input("Offset", 0f, 0f, type = VEC2)
            output("Out", VEC2) { "${uv.code} * ${tiling.code} + ${offset.code}" }
        },
        shaderNode("hollowengine:uv/rotate", UV) {
            uses(ShaderLibrary.ROTATE)
            val uv = input("UV", type = VEC2, fallback = ShaderInput.UV)
            val center = input("Center", 0.5f, 0.5f, type = VEC2)
            val degrees = input("Degrees", 0f, type = FLOAT)
            output("Out", VEC2) { "sg_rotate(${uv.code}, ${center.code}, ${degrees.code})" }
        },
        shaderNode("hollowengine:uv/polar", UV) {
            uses(ShaderLibrary.POLAR)
            val uv = input("UV", type = VEC2, fallback = ShaderInput.UV)
            val center = input("Center", 0.5f, 0.5f, type = VEC2)
            output("Out", VEC2) { "sg_polar(${uv.code}, ${center.code})" }
        },
        shaderNode("hollowengine:uv/scroll", UV) {
            reads(ShaderInput.TIME)
            val uv = input("UV", type = VEC2, fallback = ShaderInput.UV)
            val speed = input("Speed", 0f, 0.5f, type = VEC2)
            output("Out", VEC2) { "${uv.code} + ${speed.code} * ${ShaderInput.TIME.glsl}" }
        },
    )

    private fun texture() = listOf(
        shaderNode("hollowengine:texture/sample", TEXTURE) {
            toggle("flip_x")
            toggle("flip_y")
            reads(ShaderInput.FRAME_UV)
            val texture = input("Texture", type = ShaderPinType.TEXTURE, fallback = ShaderInput.MAIN_TEXTURE)
            val uv = input("UV", type = VEC2, fallback = ShaderInput.TEXTURE_UV)
            output("RGBA", VEC4) {
                val at = sampledUv(uv.code, uv.linked, toggle("flip_x"), toggle("flip_y"))
                if (graph.target == ShaderTarget.POST && texture.code == ShaderInput.MAIN_TEXTURE.glsl) "sg_source($at)"
                else sample2D(texture.code, at)
            }
            output("RGB", VEC3) { "${output("RGBA")}.rgb" }
            output("A", FLOAT) { "${output("RGBA")}.a" }
        },
    )

    /**
     * Where a sample reads: [uv] as it is, or turned over. With nothing linked the surface UV is turned
     * over and then mapped into the texture, so a flipbook frame turns over in place.
     */
    private fun sampledUv(uv: String, linked: Boolean, flipX: Boolean, flipY: Boolean): String {
        if (!flipX && !flipY) return uv
        fun flip(of: String): String {
            val x = if (flipX) "1.0 - $of.x" else "$of.x"
            val y = if (flipY) "1.0 - $of.y" else "$of.y"
            return "vec2($x, $y)"
        }
        return if (linked) flip("($uv)") else "${ShaderInput.FRAME_UV.glsl}(${flip(ShaderInput.UV.glsl)})"
    }

    /**
     * A point a link passes through, to lead it around other nodes: whatever comes in goes out as it
     * is, a texture too. The editor draws it as a dot and leaves it out of the categories of the add menu.
     */
    private fun reroute() = shaderNode(REROUTE, INPUT) {
        noPreview()
        val value = input(REROUTE_INPUT, 0f, type = ShaderPinType.PASS)
        output(REROUTE_OUTPUT, typeOf = { input(REROUTE_INPUT)?.let(ShaderPinType::of) }) { value.code }
    }

    private fun output() = listOf(
        shaderNode(POST_OUTPUT, OUTPUT) {
            master(ShaderTarget.POST)
            input(PostOutputs.COLOR, type = VEC3, fallback = ShaderInput.SOURCE_RGB)
            input(PostOutputs.ALPHA, type = FLOAT, fallback = ShaderInput.SOURCE_ALPHA)
        },
    )

    /** A node that hands out one thing the engine gives every graph. */
    private fun engineInput(name: String, input: ShaderInput, output: String, iconName: String? = null) =
        shaderNode("hollowengine:input/$name", INPUT) {
            group("surface")
            iconName?.let { icon(graphIcon(it)) }
            reads(input)
            if (input.fragmentOnly) fragmentOnly()
            if (input == ShaderInput.NORMAL || input == ShaderInput.VIEW_DIRECTION) preview(ShaderPreviewStyle.SIGNED)
            output(output, ShaderPinType.of(input.type)) { input.glsl }
        }

    /** A value typed in on the node itself: an input with nothing to link, passed straight out. */
    private fun constant(name: String, type: ShaderPinType, vararg default: Float) =
        shaderNode("hollowengine:input/$name", INPUT) {
            group("value")
            noPreview()
            val value = input("Value", *default, type = type)
            output("Out", value)
        }
}

/** The inputs of the surface output node, which the templates read back by these names. */
object SurfaceOutputs {
    const val COLOR = "Color"
    const val ALPHA = "Alpha"

    /** Linear radiance contributed by the surface. An unlinked output emits no light. */
    const val EMISSION = "Emission"

    /** Fragments with less alpha than this are dropped. */
    const val ALPHA_CLIP = "Alpha Clip"

    /** Blocks the vertex moves by, in the space of the view. */
    const val VERTEX_OFFSET = "Vertex Offset"
}

/** Output names requested by the post-processing template. */
object PostOutputs {
    const val COLOR = SurfaceOutputs.COLOR

    /** Output coverage. An unconnected pin keeps the alpha sampled from Source. */
    const val ALPHA = SurfaceOutputs.ALPHA
}

/** The uniform a property reads, named so it cannot clash with anything of the engine's. */
fun propertyUniform(property: String): String {
    if (!property.startsWith('_') && "__" !in property && property.all { it.isGlslLetterOrDigit() || it == '_' }) return "p_$property"
    return property.toCharArray().joinToString("_", "encoded_") { it.code.toString(16) }
}

/** Strip nothing. A readable suffix never contains the separator of the encoded form. */
internal fun outputIdentifier(name: String): String =
    if (name.isNotEmpty() && name.all { it.isGlslLetterOrDigit() }) name
    else name.toCharArray().joinToString("_", "u_") { it.code.toString(16) }

private fun Char.isGlslLetterOrDigit() = this in 'a'..'z' || this in 'A'..'Z' || this in '0'..'9'
