package ru.hollowhorizon.hollowengine.client.models.internal.v2

import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.allMaterials
import ru.hollowhorizon.hollowengine.client.models.internal.manager.MaterialSources
import ru.hollowhorizon.hollowengine.client.models.internal.manager.PbrMaterials
import ru.hollowhorizon.hollowengine.common.models.MaterialSource
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.util.*

class ModelInstanceMaterials(model: Model) {
    private val instancesBySource = IdentityHashMap<PbrMaterial, PbrMaterial>()

    /** Materials a rig or mesh component names that the model does not have, each made from the base mesh material. */
    private val added = LinkedHashMap<String, Pair<PbrMaterial, PbrMaterial>>()

    private val modelMaterials: List<PbrMaterial>

    /** This instance's materials, the model's and those added dynamically. */
    val values: List<PbrMaterial> get() = modelMaterials + added.values.map { it.second }

    private val names: LinkedHashMap<String, PbrMaterial>

    /** This instance's materials by name; a name the model uses twice keeps the first. */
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
     * The material called [name]: the model's own, or one made for it from [base], the material the mesh
     * asking for it was drawn with, which it looks like until it is dressed or matched in [PbrMaterials].
     */
    fun named(name: String, base: PbrMaterial): PbrMaterial = names[name] ?: run {
        val made = base.copyForInstance().also { it.name = name }
        added[name] = base to made
        names[name] = made
        val override = wearing[name]
        if (override != null) applyOverride(made, override)
        else PbrMaterials[name]?.let { applyTemplate(made, it) }
        made
    }

    /**
     * Dresses this instance in [overrides], and puts everything else back the way the model authored it.
     */
    fun apply(overrides: Map<String, MaterialSource>) {
        wearing = overrides
        instancesBySource.forEach { (source, instance) -> instance.restoreFrom(source) }
        added.forEach { (name, pair) ->
            val (base, made) = pair
            made.restoreFrom(base)
            if (name !in overrides) PbrMaterials[name]?.let { applyTemplate(made, it) }
        }
        if (overrides.isEmpty()) return

        overrides.forEach { (name, source) ->
            val material = names[name] ?: return@forEach
            applyOverride(material, source)
        }
    }

    private fun applyTemplate(material: PbrMaterial, template: PbrMaterial) {
        if (template.texture != PbrMaterial.MISSING_TEXTURE) {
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
        normalTexture = source.normalTexture
        specularTexture = source.specularTexture
        doubleSided = source.doubleSided
        blend = source.blend
        emissive = source.emissive
    }
}
