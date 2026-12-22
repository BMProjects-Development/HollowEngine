package ru.hollowhorizon.hollowengine.client.shadergraph

internal class SlangFailure(val diagnostic: ShaderDiagnostic) : IllegalArgumentException(diagnostic.detail)

/**
 * The template owns the Minecraft vertex layout, fog, flipbooks and scene attachments. Slang owns
 * the complete graph, including its library functions and the selection of a preview. Intrinsics
 * call back into the template without introducing a second set of texture or uniform bindings.
 */
internal class SlangStage(
    private val stage: ShaderStageCode,
    private val vertex: Boolean,
    private val properties: List<ShaderGraphProperty>,
    private val libraries: List<ShaderLibrary>,
    private val inputs: Set<ShaderInput>,
    private val outputs: Map<String, ShaderType>,
    private val selection: String,
    private val preview: Boolean = false,
) {
    private val locals = listOf(
        ShaderInput.UV, ShaderInput.TEXTURE_UV, ShaderInput.COLOR, ShaderInput.TIME,
        ShaderInput.POSITION, ShaderInput.OBJECT_POSITION, ShaderInput.NORMAL, ShaderInput.VIEW_DIRECTION,
        ShaderInput.SCREEN_UV, ShaderInput.NODE_POSITION,
    ).filter { it in inputs && !(vertex && it.fragmentOnly) }

    private val owners = mutableListOf<String>()

    private fun StringBuilder.locate(node: String) {
        appendLine("#line 1 \"node_${owners.size}.slang\"")
        owners += node
    }

    private fun source() = buildString {
        appendLine("struct HEGraphConstants { float4 values[${ShaderGraphConstants.COUNT}]; };")
        appendLine("ConstantBuffer<HEGraphConstants> he;")
        fun intrinsic(target: String, signature: String) {
            appendLine("__target_intrinsic(glsl, \"$target\") $signature;")
        }
        intrinsic("sg_frame_uv", "float2 sg_frame_uv(float2 uv)")
        intrinsic("sg_scene_color", "float3 sg_scene_color(float2 uv)")
        intrinsic("sg_project", "float3 sg_project(float3 point)")
        intrinsic("sg_source", "float4 sg_source(float2 uv)")
        intrinsic("sg_scene_depth", "float sg_scene_depth()")
        intrinsic("sg_fragment_depth", "float sg_fragment_depth()")
        for (type in ShaderType.entries.filter { it.isVector }) {
            val t = type.slang
            // Preserve GLSL's floor-based modulo for negative graph inputs.
            appendLine("$t sg_mod($t x, $t y) { return x - y * floor(x / y); }")
            appendLine("$t sg_atan($t x) { return atan(x); }")
            appendLine("$t sg_atan($t y, $t x) { return atan2(y, x); }")
            if (preview) intrinsic("sg_show", "float4 sg_show($t value)")
        }
        if (preview) {
            intrinsic("sg_show_signed", "float4 sg_show_signed(float3 value)")
            intrinsic("sg_show_shape", "float4 sg_show_shape()")
            intrinsic("sg_surface", "float4 sg_surface(float3 color, float alpha, float3 emission, float cutoff)")
            intrinsic("sg_post", "float4 sg_post(float3 color, float alpha)")
            intrinsic("PreviewValues[\$0]", "float4 hePreview(int index)")
        }
        libraries.forEach { appendLine(it.code.trimIndent()) }
        stage.functions.forEachIndexed { index, function ->
            appendLine("namespace heNode$index {")
            locate(function.node)
            try {
                appendLine(function.source())
            } catch (e: Exception) {
                throw SlangFailure(ShaderDiagnostic(ShaderProblem.SLANG_ERROR, function.node, e.message.orEmpty()))
            }
            appendLine("}")
        }
        appendLine("#line 1 \"graph.slang\"")
        // Existing addon output lambdas can still construct vectors and sample textures with
        // their original spelling. Keep this compatibility vocabulary out of user functions.
        ShaderExpression.slangNames.forEach { (old, slang) -> appendLine("#define $old $slang") }
        appendLine("#define texture(tex, uv) (tex).Sample(uv)")
        appendLine("#define textureLod(tex, uv, lod) (tex).SampleLevel(uv, lod)")
        // Scope aliases to generated statements. A user function may have a parameter named like a uniform.
        fun read(name: String, type: String) {
            intrinsic("($name)", "$type heRead_$name()")
            appendLine("#define $name heRead_$name()")
        }
        locals.forEach { read(it.glsl, it.type.slang) }
        read("Sampler0", "Sampler2D")
        read("SourceSize", "float2")
        read("LogicalSize", "float2")
        if (preview) read("PreviewNode", "int")
        properties.forEach { read(propertyUniform(it.name), it.type.slang) }
        outputs.forEach { (name, type) ->
            intrinsic("($name = \$0)", "void heWrite_$name(${type.slang} value)")
        }
        appendLine("void main() {")
        if (preview) outputs.forEach { (name, type) -> appendLine("${type.slang} $name = 0.0;") }
        stage.statements.forEachIndexed { index, statement ->
            stage.owners.getOrNull(index)?.let { locate(it) }
            appendLine(statement)
        }
        appendLine("#line 1 \"output.slang\"")
        appendLine(selection)
        if (preview) outputs.keys.forEach { appendLine("heWrite_$it($it);") }
        appendLine("}")
    }

    fun fill(template: String, marker: String, extraUniforms: String = ""): String {
        val uniforms = properties.map { "uniform ${it.type.glsl} ${propertyUniform(it.name)};" } + extraUniforms
        val base = template.replace("//#uniforms", uniforms.filter { it.isNotBlank() }.joinToString("\n"))
        if (outputs.isEmpty()) return base.replace("//#functions", "").replace(marker, "")
        val glsl = try {
            SlangCompiler.glsl(source(), vertex)
        } catch (e: SlangFailure) {
            throw e
        } catch (e: Exception) {
            val text = e.message.orEmpty()
            val index = nodeLocation.find(text)?.groupValues?.get(1)?.toIntOrNull()
            val node = index?.let { owners.getOrNull(it) }
            val file = stage.functions.firstOrNull { it.node == node }?.file
            val message = if (file != null) "$file\n$text" else text
            throw SlangFailure(ShaderDiagnostic(ShaderProblem.SLANG_ERROR, node, message.take(2048)))
        }

        // Slang emits a standalone Vulkan-style GLSL entry point. Keep its functions and std140
        // layout, but let Minecraft supply the GLSL version and OpenGL assign the UBO binding.
        val params = locals.map { "${it.type.glsl} ${it.glsl}" } + outputs.map { (name, type) -> "out ${type.glsl} $name" }
        val arguments = locals.map { it.glsl } + outputs.keys
        check("void main()" in glsl) { "Missing Slang entry point" }
        val functions = glsl.lineSequence().filterNot {
            it.startsWith("#version ") || defaultLayout.matches(it) || it == "layout(binding = 0)"
        }.joinToString("\n").replace("void main()", "void heGraph(${params.joinToString()})")
        return base.replace("//#functions", functions).replace(marker, "heGraph(${arguments.joinToString()});")
    }

    private companion object {
        val defaultLayout = Regex("""layout\((row|column)_major\) (uniform|buffer);""")
        val nodeLocation = Regex("""node_(\d+)\.slang""")
    }
}
