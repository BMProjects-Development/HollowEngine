package ru.hollowhorizon.hollowengine.client.shadergraph

import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput.*

internal val worldInputs = setOf(SCENE_COLOR, SCENE_DEPTH, POSITION, VIEW_DIRECTION, SCREEN_PROJECTION)
internal val depthInputs = setOf(SCENE_DEPTH, POSITION, VIEW_DIRECTION)

internal val Set<ShaderInput>.needsPosition get() = POSITION in this || VIEW_DIRECTION in this
internal val Set<ShaderInput>.needsScreen get() = SCREEN_UV in this || needsPosition || SCENE_DEPTH in this
internal val Set<ShaderInput>.needsSource get() = SOURCE in this || SOURCE_RGB in this || SOURCE_ALPHA in this || MAIN_TEXTURE in this

/** Source UVs and the transform to screen UVs are local to the pass. World attachments are optional. */
internal fun postInputs(
    requested: Set<ShaderInput>,
    color: Boolean,
    depth: Boolean,
    projection: Boolean = true,
    node: Boolean = false,
) = requested.filterTo(mutableSetOf()) {
    when (it) {
        SCENE_COLOR -> color
        in depthInputs -> depth && projection
        SCREEN_PROJECTION -> projection
        NODE_POSITION -> node
        else -> it in ShaderTarget.POST.inputs
    }
}

internal fun postTemplate(source: String, inputs: Set<ShaderInput>): String {
    val position = inputs.needsPosition
    val needsScreen = inputs.needsScreen
    val view = buildString {
        if (needsScreen) appendLine("uniform mat4 SourceToScreen;")
        if (NODE_POSITION in inputs) appendLine("uniform vec3 NodeOffset;")
        if (SCENE_COLOR in inputs) appendLine("""
            uniform sampler2D SceneColor;
            vec3 sg_scene_color(vec2 uv) { return texture(SceneColor, vec2(uv.x, 1.0 - uv.y)).rgb; }
        """.trimIndent())
        if (inputs.any { it in depthInputs }) appendLine("uniform sampler2D SceneDepth;")
        if (SCENE_DEPTH in inputs) appendLine("""
            uniform mat4 SceneProjMat;
            vec2 depthUv;
            float sg_scene_depth() {
                float z = texture(SceneDepth, depthUv).r * 2.0 - 1.0;
                return (SceneProjMat[3][2] - z * SceneProjMat[3][3]) / (SceneProjMat[2][2] - z * SceneProjMat[2][3]);
            }
        """.trimIndent())
        if (position || SCREEN_PROJECTION in inputs) appendLine("uniform vec3 ViewEye;")
        if (position) appendLine("""
            uniform mat4 InvViewProjMat;
            vec3 sg_pixel_position(vec2 uv) {
                float depth = texture(SceneDepth, uv).r;
                vec4 at = InvViewProjMat * vec4(uv * 2.0 - 1.0, depth * 2.0 - 1.0, 1.0);
                return at.xyz / at.w - ViewEye;
            }
        """.trimIndent())
        if (SCREEN_PROJECTION in inputs) appendLine("""
            uniform mat4 ViewProjMat;
            vec3 sg_project(vec3 point) {
                vec4 clip = ViewProjMat * vec4(point + ViewEye, 1.0);
                return vec3(clip.xy * vec2(0.5, -0.5) / max(abs(clip.w), 0.0001) + 0.5, clip.w);
            }
        """.trimIndent())
    }
    val coords = buildString {
        if (needsScreen) appendLine("""
            vec4 screen = SourceToScreen * vec4(sg_uv, 0.0, 1.0);
            vec2 sg_screen_uv = screen.xy / screen.w;
            ${if (SCENE_DEPTH in inputs) "depthUv" else "vec2 depthUv"} = vec2(sg_screen_uv.x, 1.0 - sg_screen_uv.y);
        """.trimIndent())
        if (position) appendLine("vec3 sg_position = sg_pixel_position(depthUv);")
        if (VIEW_DIRECTION in inputs) appendLine("vec3 sg_view_direction = normalize(-sg_position);")
        if (NODE_POSITION in inputs) appendLine("vec3 sg_node_position = NodeOffset;")
    }
    return source.replace("//#view", view).replace("//#coordinates", coords.prependIndent("    "))
}
