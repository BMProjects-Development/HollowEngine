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
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

const val DEFAULT_MODEL_MATERIAL = Assets.Hollowengine.Materials.PBR_ID

@Serializable
enum class MaterialBlend { OPAQUE, BLEND, ADDITIVE, MULTIPLY }

/** Null entries inherit the graph's render state. */
@Serializable
@SchemaType
data class MaterialState(
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.BLEND) val blend: MaterialBlend? = null,
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.CULL) val cull: Boolean? = null,
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.DEPTH_TEST) val depthTest: Boolean? = null,
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.DEPTH_WRITE) val depthWrite: Boolean? = null,
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.ALPHA_CUTOFF) @EditorRange(min = 0.0, max = 1.0) val alphaCutoff: Float? = null,
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.CAST_SHADOW) val castShadow: Boolean? = null,
)

/** Only overrides live in the scene. Their keys and types are available to animation on both sides. */
@Serializable
@SchemaType
@EditorWidget(EditorWidgets.MATERIAL)
data class MaterialSpec(
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.GRAPH) @EditorNotAnimated @EditorAsset("material")
    val graph: String = DEFAULT_MODEL_MATERIAL,
    val arguments: Map<String, Float> = emptyMap(),
    val colors: Map<String, Color> = emptyMap(),
    val vectors: Map<String, List<Float>> = emptyMap(),
    val textures: Map<String, TextureSource> = emptyMap(),
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.STATE) val state: MaterialState = MaterialState(),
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
@EditorName(Lang.Hollowengine.Gui.MaterialRef.INSTANCE)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.GEOMETRY)
class MaterialInstance(
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.NAME) @EditorNotAnimated var name: String = "",
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.MATERIAL) var material: MaterialSpec = MaterialSpec(),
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
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.DEFAULT)
    data object Default : MaterialRef {
        override fun copyForSchema() = this
    }

    @Serializable
    @SerialName("instance")
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.INSTANCE)
    data class Instance(val target: ComponentAddress) : MaterialRef {
        override fun copyForSchema() = copy(target = target.copyForSchema())
    }

    @Serializable
    @SerialName("resource")
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.RESOURCE)
    data class Resource(
        @EditorName(Lang.Hollowengine.Gui.MaterialRef.GRAPH) @EditorAsset("material")
        val id: String = DEFAULT_MODEL_MATERIAL,
    ) : MaterialRef {
        override fun copyForSchema() = this
    }

    @Serializable
    @SerialName("inline")
    @EditorName(Lang.Hollowengine.Gui.MaterialRef.INLINE)
    @SchemaType
    data class Inline(val material: MaterialSpec = MaterialSpec()) : MaterialRef
}

internal fun MaterialRef.textureInputs(): Collection<TextureSource> = when (this) {
    MaterialRef.Default, is MaterialRef.Resource -> emptyList()
    is MaterialRef.Inline -> material.textures.values
    is MaterialRef.Instance -> listOf(TextureSource.Output(target, MaterialInstance.COLOR))
}
