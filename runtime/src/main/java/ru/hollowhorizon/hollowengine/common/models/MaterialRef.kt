package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.common.animation.ClipTimed
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.SharedTemplateComponent
import ru.hollowhorizon.hollowengine.common.scene.ComponentAddress
import ru.hollowhorizon.hollowengine.common.scene.ComponentConfig
import ru.hollowhorizon.hollowengine.common.scene.cloneConfig
import ru.hollowhorizon.hollowengine.common.scene.createDefaultComponent
import ru.hollowhorizon.hollowengine.common.scene.hasDefaultComponent
import ru.hollowhorizon.hollowengine.common.textures.*
import ru.hollowhorizon.hollowengine.common.utils.Color

const val DEFAULT_MODEL_MATERIAL = "hollowengine:materials/pbr.material"

@Serializable
enum class MaterialBlend { OPAQUE, BLEND, ADDITIVE, MULTIPLY }

/** Null entries inherit the graph's render state. */
@Serializable
@SchemaType
data class MaterialState(
    @EditorName("hollowengine.gui.material_ref.blend") val blend: MaterialBlend? = null,
    @EditorName("hollowengine.gui.material_ref.cull") val cull: Boolean? = null,
    @EditorName("hollowengine.gui.material_ref.depth_test") val depthTest: Boolean? = null,
    @EditorName("hollowengine.gui.material_ref.depth_write") val depthWrite: Boolean? = null,
    @EditorName("hollowengine.gui.material_ref.alpha_cutoff") @EditorRange(min = 0.0, max = 1.0) val alphaCutoff: Float? = null,
    @EditorName("hollowengine.gui.material_ref.cast_shadow") val castShadow: Boolean? = null,
)

/** Only overrides live in the scene. Their keys and types are available to animation on both sides. */
@Serializable
@SchemaType
@EditorWidget(EditorWidgets.MATERIAL)
data class MaterialSpec(
    @EditorName("hollowengine.gui.material_ref.graph") @EditorNotAnimated @EditorAsset("material")
    val graph: String = DEFAULT_MODEL_MATERIAL,
    val arguments: Map<String, Float> = emptyMap(),
    val colors: Map<String, Color> = emptyMap(),
    val vectors: Map<String, List<Float>> = emptyMap(),
    val textures: Map<String, TextureSource> = emptyMap(),
    @EditorName("hollowengine.gui.material_ref.state") val state: MaterialState = MaterialState(),
) {
    companion object {
        const val ALBEDO = "Albedo"
    }
}

/** One instance can supply several primitives. Tracks bind to its component address, independent of [name]. */
@Registerable
@AllowMultiple
@Syncable
@SerialName("hollowengine:material_instance")
@TextureOutputs(MaterialInstance.COLOR, MaterialInstance.NORMAL, MaterialInstance.SURFACE, MaterialInstance.EMISSION)
@EditorName("hollowengine.gui.material_ref.instance")
@EditorCategory("hollowengine.gui.component_categories.geometry")
class MaterialInstance(
    @EditorName("hollowengine.gui.material_ref.name") @EditorNotAnimated var name: String = "",
    @EditorName("hollowengine.gui.material_ref.material") var material: MaterialSpec = MaterialSpec(),
) : Component(), SharedTemplateComponent, ClipTimed, TextureConsumer, TextureProvider {
    override fun textureInputs() = material.textures.values

    override fun texture(output: String, context: TextureContext) =
        if (output in textureOutputs) context.material(this, output) else null

    @Local
    internal var revision = 0
        private set

    /** Directly attached instances have no prefab to supply their original value. */
    @Local
    private var beforeOverride: MaterialSpec? = null

    internal fun overrideMaterial(value: MaterialSpec) {
        if (value == material) return
        if (beforeOverride == null && !owner.hasDefaultComponent(componentId)) beforeOverride = cloneConfig().material
        material = value
    }

    internal fun resetMaterial() {
        val original = when (val source = owner.createDefaultComponent(componentId)?.data) {
            is MaterialInstance -> source.material
            is ComponentConfig if source.isType<MaterialInstance>() -> source[MaterialInstance::material]
            else -> beforeOverride
        } ?: return
        beforeOverride = null
        material = original
    }

    override fun onEnable() { revision++ }

    override fun onChanged(paths: Set<SchemaPath>) { revision++ }

    companion object {
        const val COLOR = "color"
        const val NORMAL = "normal"
        const val SURFACE = "surface"
        const val EMISSION = "emission"
    }
}

@Serializable
sealed interface MaterialRef : SchemaCopyable {
    @Serializable
    @SerialName("default")
    @EditorName("hollowengine.gui.material_ref.default")
    data object Default : MaterialRef {
        override fun copyForSchema() = this
    }

    @Serializable
    @SerialName("instance")
    @EditorName("hollowengine.gui.material_ref.instance")
    data class Instance(val target: ComponentAddress) : MaterialRef {
        override fun copyForSchema() = copy(target = target.copyForSchema())
    }

    @Serializable
    @SerialName("resource")
    @EditorName("hollowengine.gui.material_ref.resource")
    data class Resource(
        @EditorName("hollowengine.gui.material_ref.graph") @EditorAsset("material")
        val id: String = DEFAULT_MODEL_MATERIAL,
    ) : MaterialRef {
        override fun copyForSchema() = this
    }

    @Serializable
    @SerialName("inline")
    @EditorName("hollowengine.gui.material_ref.inline")
    @SchemaType
    data class Inline(val material: MaterialSpec = MaterialSpec()) : MaterialRef
}

internal fun MaterialRef.textureInputs(): Collection<TextureSource> = when (this) {
    MaterialRef.Default, is MaterialRef.Resource -> emptyList()
    is MaterialRef.Inline -> material.textures.values
    is MaterialRef.Instance -> listOf(TextureSource.Output(target, MaterialInstance.COLOR))
}
