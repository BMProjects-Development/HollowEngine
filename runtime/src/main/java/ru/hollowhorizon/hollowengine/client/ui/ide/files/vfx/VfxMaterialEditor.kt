package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.*
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.ShaderRenderSettings
import ru.hollowhorizon.hollowengine.client.ui.inspector.CollapsibleSection
import ru.hollowhorizon.hollowengine.client.ui.inspector.MaterialSpecEditor
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaderDeclarations
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.vfx.*

/** The material inspector edits constants. Expression, gradient and curve bindings keep their track indices. */
internal fun VfxMaterialSpec.inspectorMaterial(tint: VfxColorValue): MaterialSpec {
    val graph = shader ?: DEFAULT_MODEL_MATERIAL
    val declaration = VfxShaderDeclarations.of(graph)
    val numbers = linkedMapOf<String, Float>()
    val vectors = linkedMapOf<String, List<Float>>()
    val colors = linkedMapOf<String, Color>()
    val textures = samplers.associateTo(linkedMapOf()) { it.name to it.texture }
    textures[ModelProperties.ALBEDO] = texture
    if (tint is VfxColorValue.Solid) colors[ModelProperties.TINT] = tint.color
    for ((name, binding) in uniforms) {
        val values = binding.constants()
        when (binding) {
            is VfxUniformValue.Scalar -> numbers[name] = values[0]
            is VfxUniformValue.Vector -> vectors[name] = values.take(declaration?.uniform(name)?.count ?: 3)
            is VfxUniformValue.Color -> {
                if (ShaderMaterials.read(graph)?.property(name)?.type == ShaderType.VEC4) vectors[name] = values.toList()
                else colors[name] = Color(values[0], values[1], values[2], values[3])
            }
        }
    }
    return MaterialSpec(graph, numbers, colors, vectors, textures, MaterialState(blend, cull, depthTest, depthWrite, alphaCutoff))
}

internal fun VfxMaterialSpec.editedMaterial(before: MaterialSpec, after: MaterialSpec, defaultTexture: String): VfxMaterialSpec {
    val values = linkedMapOf<String, VfxUniformValue>()
    for ((name, number) in after.arguments) values[name] = VfxUniformValue.Scalar(VfxValue.of(number))
    for ((name, color) in after.colors) if (name != ModelProperties.TINT) {
        values[name] = VfxUniformValue.Color(VfxColorValue.Solid(color))
    }
    for ((name, v) in after.vectors) {
        values[name] = if (v.size == 4) VfxUniformValue.Color(VfxColorValue.Solid(Color(v[0], v[1], v[2], v[3])))
            else VfxUniformValue.Vector(VfxVec3Value.of(v[0], v[1], v.getOrElse(2) { 0f }))
    }
    val next = buildList {
        for (binding in uniforms) {
            val name = binding.name
            val replacement = values.remove(name) ?: continue
            val unchanged = before.arguments[name] == after.arguments[name] && before.colors[name] == after.colors[name] &&
                    before.vectors[name] == after.vectors[name]
            add(if (unchanged) binding else VfxUniformSpec(name, replacement))
        }
        for ((name, value) in values) add(VfxUniformSpec(name, value))
    }
    val images = after.textures.filterKeys { it != ModelProperties.ALBEDO }.map { VfxSamplerSpec(it.key, it.value) }
    val state = after.state
    val inherited = ShaderMaterials.read(after.graph)?.state
    return copy(
        texture = after.textures[ModelProperties.ALBEDO] ?: defaultTexture,
        shader = after.graph.takeUnless { it == DEFAULT_MODEL_MATERIAL && next.isEmpty() && images.isEmpty() },
        blend = state.blend ?: inherited?.blend ?: MaterialBlend.BLEND,
        depthWrite = state.depthWrite ?: inherited?.depthWrite ?: false,
        depthTest = state.depthTest ?: inherited?.depthTest ?: true,
        cull = state.cull ?: inherited?.cull ?: false,
        alphaCutoff = state.alphaCutoff,
        uniforms = next, samplers = images,
    )
}

@Composable
internal fun VfxMaterialEditor(document: VfxNodeEditing, surface: ComponentConfig) {
    val material = surface[VfxSurfaceSpec::material]
    val tint = surface[VfxSurfaceSpec::tint]
    val id = "vfx-material-${document.fieldKey}"
    val core = material.shader?.let { !ShaderMaterials.isGraph(it) } == true
    val texture = if (surface.isType<VfxPlaneSpec>()) VfxMaterialSpec.DEFAULT_TEXTURE else Mesh.WHITE_TEXTURE
    fun update(next: VfxMaterialSpec, nextTint: VfxColorValue = tint) =
        document.replace(surface.with(VfxSurfaceSpec::material, next).with(VfxSurfaceSpec::tint, nextTint))

    val spec = remember(material, tint, ShaderMaterials.version) { material.inspectorMaterial(tint) }
    if (!core) {
        MaterialSpecEditor(id, spec, MaterialSpec(graph = spec.graph, textures = mapOf(ModelProperties.ALBEDO to texture)),
            prefix = "material", effectSurface = true) { next ->
            val color = next.colors[ModelProperties.TINT]
            val nextTint = if (color == spec.colors[ModelProperties.TINT]) tint else VfxColorValue.Solid(color ?: Color.WHITE)
            update(material.editedMaterial(spec, next, texture), nextTint)
        }
    } else {
        VfxAssetRow(vfxText("texture"), material.texture, VfxTextureExtensions, id = "$id-texture") {
            update(material.copy(texture = it))
        }
        ShaderRenderSettings("$id-state", spec.state, shadows = false) { update(material.editedMaterial(spec, spec.copy(state = it), texture)) }
    }

    var animate by remember(id) { mutableStateOf(false) }
    CollapsibleSection(vfxText("parameter_animation"), animate, "$id-animation", onToggle = { animate = !animate }) {
        VfxColorRow(vfxText("tint"), tint, "tint", vfxText("tint_hint")) { update(material, it) }
        if (!core) VfxShaderFields(spec.graph, material.uniforms, emptyList(), "material.uniforms", parametersOnly = true,
            onUniforms = { update(material.copy(shader = spec.graph, uniforms = it)) }, onSamplers = {})
    }

    var showCore by remember(id) { mutableStateOf(core) }
    CollapsibleSection("GLSL", showCore, "$id-core", onToggle = { showCore = !showCore }) {
        val hint = when {
            surface.isType<VfxMeshSpec>() -> "shader_mesh_hint"
            surface.isType<VfxPlaneSpec>() -> "shader_plane_hint"
            else -> "shader_ribbon_hint"
        }
        VfxShaderRow(material.shader.takeIf { core }, vfxText(hint), "$id-shader") { shader ->
            update(material.copy(shader = shader, uniforms = alignUniforms(shader, material.uniforms)))
        }
        if (core) VfxShaderFields(material.shader, material.uniforms, material.samplers, "material.uniforms",
            onUniforms = { update(material.copy(uniforms = it)) }, onSamplers = { update(material.copy(samplers = it)) })
    }
}
