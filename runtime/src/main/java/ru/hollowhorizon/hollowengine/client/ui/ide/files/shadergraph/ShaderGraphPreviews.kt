package ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph

import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.VertexBuffer
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ShaderInstance
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite
import net.minecraft.resources.ResourceLocation
import org.lwjgl.opengl.GL20
import org.lwjgl.system.MemoryStack
import ru.hollowhorizon.hollowengine.client.models.internal.manager.MaterialSources
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.render.withOwnRenderTarget
import java.util.concurrent.atomic.AtomicInteger

/**
 * What every node computes, drawn into a small texture per node.
 *
 * The whole graph is one program: a uniform picks whose value a draw shows, so an edit compiles once
 * however many nodes there are, and a value typed on a node is a uniform too, so changing it compiles
 * nothing. A node that reads the shape of what it is on, and the output node, are drawn on the mesh
 * the graph picked; the rest on a flat quad. Every preview of a post effect is the screen: a quad of
 * its aspect over a UI sample or a matching color and depth pair.
 */
internal class ShaderGraphPreviews(private val report: (ShaderDiagnostic?) -> Unit) {
    /** A graph to draw, and what tells one version of it from the next. */
    private class Frame(
        val graph: ShaderGraph,
        val revision: ShaderGraphCode,
        val hints: Map<String, List<ShaderSocket>>,
        val visible: Set<String>,
    ) {
        val master = graph.nodes.firstOrNull { ShaderNodeTypes.of(it)?.master != null }?.id
    }

    @Volatile
    private var latest: Frame? = null

    private val name = "preview_${Counter.incrementAndGet()}"
    private val meshes = ShaderPreviewMeshes()
    private val sample = ShaderPreviewSample()
    private val scene = ShaderPreviewScene()
    private val sceneDepth = ShaderPreviewScene()
    private val started = System.nanoTime()
    private var program: ShaderInstance? = null
    private var programSource: String? = null
    private var code: ShaderPreviewCode? = null
    private var drawn: Frame? = null
    private var valuesLocation = -1
    private var animated = false
    private val targets = HashMap<String, TextureTarget>()

    /** Called from composition with the graph as it is now. */
    fun show(graph: ShaderGraph, revision: ShaderGraphCode, hints: Map<String, List<ShaderSocket>>, visible: Set<String>) {
        val previous = latest
        if (previous == null || previous.revision !== revision || previous.visible != visible) {
            latest = Frame(graph, revision, hints, visible)
        }
    }

    /** The texture of [node]'s preview, or 0 while there is none; read while the UI draws. */
    fun texture(node: String): Int = targets[node]?.colorTextureId ?: 0

    /** Draws what changed; runs on the render thread, inside a UI draw. */
    fun render() {
        val frame = latest ?: return
        val changed = frame !== drawn
        if (!changed && !animated) return
        if (frame.revision !== drawn?.revision) rebuild(frame.graph, frame.hints)
        drawn = frame
        val shader = program ?: return
        val compiled = code ?: return
        val graph = frame.graph
        val preview = graph.preview
        val screen = graph.target == ShaderTarget.POST
        val timed = ShaderInput.TIME in compiled.inputs || ShaderInput.AGE in compiled.inputs
        if (changed) {
            (targets.keys - frame.visible).forEach { targets.remove(it)?.destroyBuffers() }
            val turning = !screen && preview.rotate && preview.mesh != ShaderPreviewMesh.QUAD &&
                compiled.spatial.any { it in compiled.previewIndex && it in frame.visible }
            animated = frame.visible.isNotEmpty() && (turning || timed)
        }
        if (frame.visible.isEmpty()) return
        withOwnRenderTarget {
            RenderSystem.disableBlend()
            RenderSystem.disableDepthTest()
            val seconds = (System.nanoTime() - started) / 1_000_000_000f
            val mainTexture = bindFrame(frame, shader, compiled, seconds, changed)
            val camera = ShaderPreviewCamera(preview.mesh, seconds, preview.rotate)
            var upload = changed
            for ((node, index) in compiled.previewIndex) {
                if (node !in frame.visible || (!changed && !timed && node !in compiled.spatial)) continue
                val width = if (node == frame.master) OUTPUT_PIXELS else PIXELS
                val height = if (screen) (width * ShaderGraphPreview.SCREEN_ASPECT).toInt() else width
                val target = target(node, width, height)
                target.setClearColor(0f, 0f, 0f, 0f)
                target.clear(Minecraft.ON_OSX)
                target.bindWrite(true)
                val mesh = preview.mesh.takeIf { !screen && node in compiled.spatial } ?: ShaderPreviewMesh.QUAD
                val flat = mesh == ShaderPreviewMesh.QUAD
                val current = if (flat) flatCamera else camera
                if (flat) RenderSystem.disableCull() else RenderSystem.enableCull()
                val buffer = meshes.of(mesh)
                buffer.bind()
                shader.setDefaultUniforms(VertexFormat.Mode.TRIANGLES, current.view, current.projection, Minecraft.getInstance().window)
                shader.safeGetUniform("PreviewModel").set(current.model)
                shader.safeGetUniform("PreviewNode").set(index)
                shader.safeGetUniform("PreviewFlat").set(if (flat) 1f else 0f)
                shader.safeGetUniform("PreviewSize").set(width.toFloat(), height.toFloat())
                shader.setSampler("Sampler0", mainTexture)
                shader.apply()
                try {
                    if (upload) uploadValues(graph, compiled.values)
                    upload = false
                    buffer.draw()
                } finally {
                    shader.clear()
                    VertexBuffer.unbind()
                }
            }
        }
    }

    private val flatCamera = ShaderPreviewCamera(ShaderPreviewMesh.QUAD, 0f, false)

    private fun bindFrame(
        frame: Frame, shader: ShaderInstance, compiled: ShaderPreviewCode, seconds: Float, changed: Boolean,
    ): Int {
        val graph = frame.graph
        val preview = graph.preview
        val screen = graph.target == ShaderTarget.POST
        val useSample = screen && preview.scene.isBlank() && frame.revision.inputs.none { it in worldInputs }
        val mainTexture = when {
            !screen -> textureAt(preview.texture, presets = true)
            useSample -> sample.texture()
            else -> scene.texture(preview.scene.ifBlank { ShaderGraphPreview.DEFAULT_SCENE })
        }
        val needsDepth = compiled.inputs.any { it in depthInputs || it == ShaderInput.NODE_POSITION }
        val depthTexture = if (screen && needsDepth) sceneDepth.texture(preview.sceneDepth) else mainTexture
        RenderSystem.disableBlend()
        RenderSystem.disableDepthTest()
        shader.safeGetUniform("PreviewTime").set(seconds)
        shader.safeGetUniform("PreviewPremultiplied").set(if (useSample) 1f else 0f)
        shader.safeGetUniform("PreviewScreen").set(if (screen) 1f else 0f)
        shader.safeGetUniform(ShaderInput.BASE_CUTOFF.glsl).set(graph.state.alphaCutoff ?: DEFAULT_CUTOFF)
        shader.setSampler("PreviewScene", mainTexture)
        shader.setSampler("PreviewDepth", depthTexture)
        for (property in compiled.properties) {
            if (property.type == ShaderType.TEXTURE) {
                val useMain = graph.target == ShaderTarget.SURFACE && property.name == ModelProperties.ALBEDO &&
                    property.texture.isBlank()
                val texture = if (useMain) mainTexture else textureAt(property.texture, presets = graph.target == ShaderTarget.SURFACE)
                shader.setSampler(propertyUniform(property.name), texture)
            } else if (changed) shader.safeGetUniform(propertyUniform(property.name)).set(property.defaults().toFloatArray())
        }
        return mainTexture
    }

    private fun target(node: String, width: Int, height: Int): TextureTarget {
        val existing = targets[node]
        if (existing != null && existing.width == width && existing.height == height) return existing
        existing?.destroyBuffers()
        return TextureTarget(width, height, false, Minecraft.ON_OSX).also { targets[node] = it }
    }

    /** The values typed on the nodes, read from the graph as it is now; the program only knows their slots. */
    private fun uploadValues(graph: ShaderGraph, slots: List<ShaderValueSlot>) {
        if (slots.isEmpty()) return
        if (valuesLocation < 0) return
        MemoryStack.stackPush().use { stack ->
            val buffer = stack.mallocFloat(slots.size * 4)
            val nodes = graph.nodes.associateBy { it.id }
            slots.forEach { slot ->
                val node = nodes[slot.node]
                val values = node?.values?.get(slot.pin)?.takeIf { it.isNotEmpty() }
                    ?: node?.let { ShaderNodeTypes.of(it)?.codeInputs(it)?.firstOrNull { pin -> pin.name == slot.pin }?.default }
                repeat(4) { component -> buffer.put(values?.getOrNull(component) ?: values?.lastOrNull() ?: 0f) }
            }
            buffer.flip()
            GL20.glUniform4fv(valuesLocation, buffer)
        }
    }

    private fun rebuild(graph: ShaderGraph, hints: Map<String, List<ShaderSocket>>) {
        val compiled = ShaderGraphCompiler.compilePreview(graph, hints = hints)
        val source = ShaderGraphTemplates.preview(compiled)
        val vertexSource = ShaderGraphTemplates.previewVertex(compiled)
        code = compiled
        (targets.keys - compiled.previewIndex.keys).forEach { targets.remove(it)?.destroyBuffers() }
        if (vertexSource + source == programSource) return

        program?.close()
        program = null
        programSource = vertexSource + source
        val stage = "${name}_${Integer.toHexString((vertexSource + source).hashCode())}"
        val built = ShaderGraphPrograms.create(
            name = stage,
            json = ShaderGraphPrograms.json(
                vertex = ShaderGraphPrograms.stage(stage),
                fragment = ShaderGraphPrograms.stage(stage),
                attributes = listOf("Position", "Color", "UV0", "UV1", "UV2", "Normal"),
                samplers = listOf("Sampler0", "PreviewScene", "PreviewDepth") + ShaderGraphPrograms.propertySamplers(compiled.properties),
                uniforms = listOf(
                    ShaderGraphUniform("ModelViewMat", "matrix4x4", IDENTITY),
                    ShaderGraphUniform("ProjMat", "matrix4x4", IDENTITY),
                    ShaderGraphUniform("PreviewModel", "matrix4x4", IDENTITY),
                    ShaderGraphUniform("PreviewNode", "int", listOf(0f)),
                    ShaderGraphUniform("PreviewTime", "float", listOf(0f)),
                    ShaderGraphUniform(ShaderInput.BASE_CUTOFF.glsl, "float", listOf(DEFAULT_CUTOFF)),
                    ShaderGraphUniform("PreviewPremultiplied", "float", listOf(0f)),
                    ShaderGraphUniform("PreviewFlat", "float", listOf(1f)),
                    ShaderGraphUniform("PreviewScreen", "float", listOf(0f)),
                    ShaderGraphUniform("PreviewSize", "float", listOf(PIXELS.toFloat(), PIXELS.toFloat())),
                ) + ShaderGraphPrograms.propertyUniforms(compiled.properties),
            ),
            stages = mapOf("vsh" to vertexSource, "fsh" to source),
            format = meshes.format,
        )
        program = built.getOrNull()
        valuesLocation = program?.let { GL20.glGetUniformLocation(it.id, "PreviewValues") } ?: -1
        report(built.exceptionOrNull()?.let { diagnose(it.message.orEmpty(), source, compiled) })
    }

    /**
     * What the driver said, pinned to the node whose statement it points at when it names a line of
     * the graph's code, which drivers write as `0(12)` or `0:12`.
     */
    private fun diagnose(message: String, source: String, compiled: ShaderPreviewCode): ShaderDiagnostic {
        val first = ShaderGraphTemplates.previewStatementLines(source, compiled)
        val line = ErrorLine.find(message)?.groupValues?.get(1)?.toIntOrNull()
        val node = if (first != null && line != null) compiled.statementNodes.getOrNull(line - first) else null
        val text =
            message.lineSequence().firstOrNull { "error" in it.lowercase() && ErrorLine.containsMatchIn(it) }?.trim()
                ?: message
        return ShaderDiagnostic(ShaderProblem.GLSL_ERROR, node, text.take(ERROR_LENGTH))
    }

    /** Frees the program, the meshes and the textures; GL objects, so on the render thread. */
    fun release() {
        program?.close()
        program = null
        programSource = null
        drawn = null
        meshes.release()
        sample.release()
        scene.release()
        sceneDepth.release()
        targets.values.forEach(TextureTarget::destroyBuffers)
        targets.clear()
    }

    private fun textureAt(location: String, presets: Boolean): Int {
        val id = if (presets) MaterialSources.resolveTexture(location)
        else location.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)
        return Minecraft.getInstance().textureManager.getTexture(id ?: MissingTextureAtlasSprite.getLocation()).id
    }

    private companion object {
        const val DEFAULT_CUTOFF = 0.1f
        const val PIXELS = 128
        const val OUTPUT_PIXELS = 192
        const val ERROR_LENGTH = 400
        val IDENTITY = listOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        val ErrorLine = Regex("""\b0[(:](\d+)""")

        /** Programs are cached by name, so every editor gets names of its own. */
        val Counter = AtomicInteger()
    }
}
