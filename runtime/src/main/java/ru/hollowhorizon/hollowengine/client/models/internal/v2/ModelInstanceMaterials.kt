package ru.hollowhorizon.hollowengine.client.models.internal.v2

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.allMaterials
import ru.hollowhorizon.hollowengine.client.models.internal.manager.MaterialSources
import ru.hollowhorizon.hollowengine.client.models.internal.manager.PbrMaterials
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSource
import ru.hollowhorizon.hollowengine.common.models.TexturePresets
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.util.*

class ModelInstanceMaterials(model: Model) {
    private val instancesBySource = IdentityHashMap<PbrMaterial, PbrMaterial>()

    /** Model-local material slots named by a rig or mesh component that the model did not author up front. */
    private val added = LinkedHashMap<String, Pair<PbrMaterial, PbrMaterial>>()

    private val modelMaterials: List<PbrMaterial>

    /** This instance's model-local materials, both authored and rig-added. */
    val values: List<PbrMaterial> get() = modelMaterials + added.values.map { it.second }

    private val names: LinkedHashMap<String, PbrMaterial>

    /** This instance's model-local materials by name; a name the model uses twice keeps the first. */
    internal val byName: Map<String, PbrMaterial> get() = names

    /** What this instance was last dressed in, to put back on when a source finally resolves. */
    private var wearing: Map<String, MaterialSource> = emptyMap()

    init {
        val sources = model.allMaterials()
        sources.forEach { source -> instancesBySource[source] = source.copyForInstance() }

        modelMaterials = sources.map { source -> instancesBySource.getValue(source) }
        names = modelMaterials
            .filter { it.name.isNotEmpty() }
            .associateByTo(LinkedHashMap(), PbrMaterial::name)
    }

    fun resolve(source: PbrMaterial): PbrMaterial =
        instancesBySource[source] ?: source.copyForInstance().also { instancesBySource[source] = it }

    /**
     * Resolves a typed [MaterialRef] against this model instance without mixing local model slots and external
     * `.pbr` asset IDs.
     */
    fun resolveRef(ref: MaterialRef, base: PbrMaterial): PbrMaterial = when (ref) {
        MaterialRef.Default -> base
        is MaterialRef.Model -> if (ref.name.isBlank()) base else named(ref.name, base)
        is MaterialRef.Pbr, is MaterialRef.Inline -> resolveStandaloneMaterialRef(ref, base)
    }

    /**
     * The model-local material called [name]: the model's own, or one created from [base] until dressed.
     * Never falls through to [PbrMaterials], preventing collisions with external `.pbr` IDs.
     */
    fun named(name: String, base: PbrMaterial): PbrMaterial = names[name] ?: run {
        val made = base.copyForInstance().also { it.name = name }
        added[name] = base to made
        names[name] = made
        wearing[name]?.let { applyOverride(made, it) }
        made
    }

    /**
     * Dresses this instance in [overrides], and puts everything else back the way the model authored it.
     */
    fun apply(overrides: Map<String, MaterialSource>) {
        wearing = overrides
        instancesBySource.forEach { (source, instance) -> instance.restoreFrom(source) }
        added.values.forEach { (base, made) -> made.restoreFrom(base) }
        if (overrides.isEmpty()) return

        overrides.forEach { (name, source) ->
            val material = names[name] ?: return@forEach
            applyOverride(material, source)
        }
    }

    private fun applyOverride(material: PbrMaterial, source: MaterialSource) {
        val resolved = MaterialSources.resolve(source) { apply(wearing) }
        resolved.texture?.let {
            material.texture = it
            material.textureContent = null
        }
        resolved.normal?.let { material.normalTexture = it }
        resolved.specular?.let { material.specularTexture = it }
        resolved.color?.let { hex -> Color.fromHexOrNull(hex)?.let { material.color = it } }
    }

    private fun PbrMaterial.restoreFrom(source: PbrMaterial) {
        color = Color(source.color)
        texture = source.texture
        textureContent = source.textureContent
        texturePreset = source.texturePreset
        normalTexture = source.normalTexture
        specularTexture = source.specularTexture
        doubleSided = source.doubleSided
        blend = source.blend
        emissive = source.emissive
    }
}

internal fun resolveStandaloneMaterialRef(ref: MaterialRef, base: PbrMaterial): PbrMaterial = when (ref) {
    MaterialRef.Default, is MaterialRef.Model -> base
    is MaterialRef.Pbr -> {
        val template = ref.id.takeIf(String::isNotBlank)?.let(PbrMaterials::get) ?: return base
        base.copyForInstance().apply {
            name = ref.id
            applyPbrTemplate(this, template)
        }
    }
    is MaterialRef.Inline -> base.copyForInstance().apply {
        applyInlineMaterial(this, ref)
    }
}

private fun applyPbrTemplate(material: PbrMaterial, template: PbrMaterial) {
    if (template.texturePreset != null) {
        material.texturePreset = template.texturePreset
        material.texture = PbrMaterial.MISSING_TEXTURE
        material.textureContent = null
    } else if (template.texture != PbrMaterial.MISSING_TEXTURE) {
        material.texturePreset = null
        material.texture = template.texture
        material.textureContent = template.textureContent
    }
    if (template.normalTexture != PbrMaterial.MISSING_NORMAL) {
        material.normalTexture = template.normalTexture
    }
    if (template.specularTexture != PbrMaterial.MISSING_SPECULAR) {
        material.specularTexture = template.specularTexture
    }
    material.color = Color(template.color)
    material.doubleSided = template.doubleSided
    material.blend = template.blend
    material.emissive = template.emissive
}

private fun applyInlineMaterial(material: PbrMaterial, inline: MaterialRef.Inline) {
    val trimmedTexture = inline.texture.trim()
    if (TexturePresets.isPreset(trimmedTexture)) {
        material.texturePreset = trimmedTexture
        material.texture = PbrMaterial.MISSING_TEXTURE
        material.textureContent = null
    } else {
        trimmedTexture.takeIf(String::isNotEmpty)?.let(ResourceLocation::tryParse)?.let {
            material.texturePreset = null
            material.texture = it
            material.textureContent = null
        }
    }
    inline.normal.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)?.let {
        material.normalTexture = it
    }
    inline.specular.takeIf(String::isNotBlank)?.let(ResourceLocation::tryParse)?.let {
        material.specularTexture = it
    }
    material.color = Color(inline.color)
    material.doubleSided = inline.doubleSided
    material.blend = when (inline.blend) {
        MaterialBlend.OPAQUE -> if (inline.color.a < 1f) PbrMaterial.Blend.BLEND else PbrMaterial.Blend.OPAQUE
        MaterialBlend.BLEND -> PbrMaterial.Blend.BLEND
        MaterialBlend.ADDITIVE -> PbrMaterial.Blend.ADDITIVE
    }
    material.emissive = inline.emissive
}
