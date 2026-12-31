package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.common.scene.*

import androidx.compose.runtime.Composable
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.AutoFields
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorIconButton
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxGraphMaterials
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxShaderDeclarations
import ru.hollowhorizon.hollowengine.common.vfx.*

@Composable
internal fun PostEffectFields(document: VfxNodeEditing, state: VfxInspectorState, post: ComponentConfig) {
    ViewFields(document, state, post[VfxPostEffectSpec::view]) { document.replace(post.with(VfxPostEffectSpec::view, it)) }
    Folding(state, "post", vfxText("section_post"), VfxIcons.POST) {
        VfxShaderRow(post[VfxPostEffectSpec::shader], vfxText("shader_post_hint"), "vfx-post-shader", graphs = ShaderTarget.POST) { shader ->
            document.replace(post.with("shader", shader.orEmpty()).with("uniforms", alignUniforms(shader, post[VfxPostEffectSpec::uniforms])))
        }
        VfxShaderFields(
            post[VfxPostEffectSpec::shader],
            post[VfxPostEffectSpec::uniforms],
            post[VfxPostEffectSpec::samplers],
            onUniforms = { document.replace(post.with(VfxPostEffectSpec::uniforms, it)) },
            onSamplers = { document.replace(post.with(VfxPostEffectSpec::samplers, it)) },
        )
    }
}

@Composable
internal fun SkyFields(document: VfxNodeEditing, state: VfxInspectorState, sky: ComponentConfig) {
    Folding(state, "sky", vfxText("section_sky"), VfxIcons.SKY) {
        VfxShaderRow(sky[VfxSkySpec::shader], vfxText("shader_sky_hint"), "vfx-sky-shader") { shader ->
            document.replace(sky.with("shader", shader.orEmpty()).with("uniforms", alignUniforms(shader, sky[VfxSkySpec::uniforms])))
        }
        VfxShaderFields(
            sky[VfxSkySpec::shader],
            sky[VfxSkySpec::uniforms],
            sky[VfxSkySpec::samplers],
            onUniforms = { document.replace(sky.with(VfxSkySpec::uniforms, it)) },
            onSamplers = { document.replace(sky.with(VfxSkySpec::samplers, it)) },
        )
    }
}

@Composable
internal fun CameraShakeFields(document: VfxNodeEditing, state: VfxInspectorState, shake: ComponentConfig) {
    ViewFields(document, state, shake[VfxCameraShakeSpec::view]) { document.replace(shake.with(VfxCameraShakeSpec::view, it)) }
    Folding(state, "shake", vfxText("section_shake"), VfxIcons.SHAKE) {
        VfxValueRow(vfxText("shake_strength"), shake[VfxCameraShakeSpec::strength], "strength", vfxText("shake_strength_hint")) {
            document.replace(shake.with(VfxCameraShakeSpec::strength, it))
        }
        VfxValueRow(vfxText("shake_frequency"), shake[VfxCameraShakeSpec::frequency], "frequency", vfxText("shake_frequency_hint")) {
            document.replace(shake.with(VfxCameraShakeSpec::frequency, it))
        }
        VfxFloat3Row(vfxText("shake_amplitude"), shake[VfxCameraShakeSpec::amplitude], hint = vfxText("shake_amplitude_hint")) {
            document.replace(shake.with(VfxCameraShakeSpec::amplitude, it))
        }
    }
}

@Composable
private fun ViewFields(
    document: VfxNodeEditing, state: VfxInspectorState, settings: VfxViewSettings, change: (VfxViewSettings) -> Unit,
) {
    Folding(state, "view", vfxText("section_view"), VfxIcons.EFFECT) {
        AutoFields(null, VfxViewSettings.serializer().descriptor, settings, "/vfx-view-${document.fieldKey}", onChange = change)
    }
}

/**
 * The shader a surface or a screen effect is drawn with, by its `namespace:path` name. [hint] says what
 * the geometry hands the shader, so it lives in the tooltip of the label. [graphs] is the target of the
 * material graphs offered besides the core shaders, if any are.
 */
@Composable
internal fun VfxShaderRow(
    shader: String?,
    hint: String,
    id: String,
    graphs: ShaderTarget? = null,
    onChange: (String?) -> Unit,
) {
    VfxAssetRow(
        label = vfxText(if (graphs == ShaderTarget.SURFACE) "surface_shader" else "shader"),
        value = shader.orEmpty(),
        hint = hint,
        id = id,
        candidates = { VfxShaderAssets.list(graphs) },
        exists = { VfxShaderAssets.exists(it, graphs) },
        placeholder = vfxText("shader_placeholder"),
    ) { typed -> onChange(typed.trim().ifBlank { null }) }
}

/**
 * What the loaded packs offer an effect to draw with, named the way a material names them.
 */
internal object VfxShaderAssets {
    private const val Root = "shaders/core/"

    /** The core shaders, and before them the material graphs of [graphs], when it is given. */
    fun list(graphs: ShaderTarget?): List<String> {
        val manager = Minecraft.getInstance().resourceManager ?: return emptyList()
        return runCatching {
            val materials = if (graphs != null) {
                ShaderMaterials.graphs.keys.filter { VfxGraphMaterials.accepts(it, graphs) }.sorted()
            } else {
                emptyList()
            }
            val shaders = manager.listResources(Root.trimEnd('/')) { it.path.endsWith(".json") }.keys
                .filter { it.namespace != "minecraft" }
                .map { "${it.namespace}:${it.path.removePrefix(Root).removeSuffix(".json")}" }
                .sorted()
            materials + shaders
        }.getOrDefault(emptyList())
    }

    fun exists(name: String, target: ShaderTarget?): Boolean {
        if (!ShaderMaterials.isGraph(name)) return VfxShaderDeclarations.of(name) != null
        return target != null && VfxGraphMaterials.accepts(name, target)
    }
}

/** [authored] brought in line with what [shader] declares, or left as it is when it cannot be read. */
internal fun alignUniforms(shader: String?, authored: List<VfxUniformSpec>): List<VfxUniformSpec> =
    shader?.let(VfxShaderDeclarations::of)?.align(authored) ?: authored

/**
 * One row per uniform and sampler the shader json declares; the engine's own are left out. A shader
 * that cannot be read shows nothing here, its name field already says why.
 */
@Composable
internal fun VfxShaderFields(
    shader: String?,
    uniforms: List<VfxUniformSpec>,
    samplers: List<VfxSamplerSpec>,
    uniformFieldPrefix: String = "uniforms",
    onUniforms: (List<VfxUniformSpec>) -> Unit,
    onSamplers: (List<VfxSamplerSpec>) -> Unit,
) {
    if (shader.isNullOrBlank()) return
    val declaration = VfxShaderDeclarations.of(shader) ?: return

    declaration.uniforms.forEach { uniform ->
        val uniformIndex = uniforms.indexOfFirst { it.name == uniform.name && uniform.accepts(it.value) }
        val value = if (uniformIndex >= 0) uniforms[uniformIndex].value else uniform.defaultValue()
        val property = if (uniformIndex >= 0) "$uniformFieldPrefix.$uniformIndex.value" else null
        fun set(next: VfxUniformValue) = onUniforms(uniforms.upsert(VfxUniformSpec(uniform.name, next)) { it.name })

        when (value) {
            is VfxUniformValue.Scalar -> VfxValueRow(uniform.name, value.value, property) {
                set(VfxUniformValue.Scalar(it))
            }

            is VfxUniformValue.Vector -> VfxVec3Row(uniform.name, value.value, property) {
                set(VfxUniformValue.Vector(it))
            }

            is VfxUniformValue.Color -> VfxColorRow(uniform.name, value.value, property) {
                set(VfxUniformValue.Color(it))
            }
        }
    }

    val stale = uniforms.filter { declaration.uniform(it.name) == null }
    if (stale.isNotEmpty()) {
        Row(modifier = Modifier.size(100.percent).gap(3.px).alignItems(vertical = UiAlign.CENTER)) {
            Text(
                vfxText("uniforms_stale") + " " + stale.joinToString { it.name },
                tags = listOf("insp-hint"),
                modifier = Modifier.size(0.px, UiLength.Fit).grow(1f),
            )
            InspectorIconButton(
                VfxIcons.REMOVE,
                vfxText("uniforms_drop"),
                tags = listOf("insp-inline-icon", "danger"),
            ) { onUniforms(uniforms - stale.toSet()) }
        }
    }

    declaration.samplers.forEach { name ->
        val texture = samplers.firstOrNull { it.name == name }?.texture.orEmpty()
        VfxAssetRow(name, texture, EditorAssetRegistry.textureExtensions, id = "vfx-sampler-$name") { typed ->
            val kept = samplers.filterNot { it.name == name }
            onSamplers(if (typed.isBlank()) kept else samplers.upsert(VfxSamplerSpec(name, typed)) { it.name })
        }
    }
}

/** [item] in place of the element with the same key, or added at the end when there is none. */
private fun <T> List<T>.upsert(item: T, key: (T) -> String): List<T> {
    val index = indexOfFirst { key(it) == key(item) }
    return if (index < 0) this + item else toMutableList().also { it[index] = item }
}
