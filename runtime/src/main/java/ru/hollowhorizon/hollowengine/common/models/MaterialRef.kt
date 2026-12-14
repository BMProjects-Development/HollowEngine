package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.utils.Color

@Serializable
enum class MaterialBlend {
    OPAQUE,
    BLEND,
    ADDITIVE,
}

/**
 * Typed material reference stored on a [Mesh] component.
 *
 * Explicitly separates model-local material slots, external `.pbr` assets, and inline PBR overrides
 * so names never collide across namespaces and future shader-graph materials fit cleanly as another branch.
 */
@Serializable
sealed interface MaterialRef : SchemaCopyable {
    override fun copyForSchema(): MaterialRef = when (this) {
        Default, is Model, is Pbr -> this
        is Inline -> copy(color = color.copy())
    }

    /** Uses the primitive's authored material (model meshes) or a plain white surface (procedural meshes). */
    @Serializable
    @SerialName("default")
    @EditorName("hollowengine.gui.material_ref.default")
    data object Default : MaterialRef

    /** References a named material authored inside the owning model asset (e.g. `"Body"`, `"skin"`). */
    @Serializable
    @SerialName("model")
    @EditorName("hollowengine.gui.material_ref.model")
    data class Model(
        @EditorName("hollowengine.gui.material_ref.model.name")
        val name: String = "",
    ) : MaterialRef

    /** References a `.pbr` material asset registered in client `PbrMaterials`. */
    @Serializable
    @SerialName("pbr")
    @EditorName("hollowengine.gui.material_ref.pbr")
    data class Pbr(
        @EditorName("hollowengine.gui.material_ref.pbr.id")
        @EditorAsset("pbr")
        val id: String = "",
    ) : MaterialRef

    /** Inline PBR surface parameters without creating a separate `.pbr` asset file. */
    @Serializable
    @SerialName("inline")
    @EditorName("hollowengine.gui.material_ref.inline")
    data class Inline(
        @EditorName("hollowengine.gui.material_ref.inline.texture")
        @EditorAsset("png")
        val texture: String = "",
        @EditorName("hollowengine.gui.material_ref.inline.normal")
        @EditorAsset("png")
        val normal: String = "",
        @EditorName("hollowengine.gui.material_ref.inline.specular")
        @EditorAsset("png")
        val specular: String = "",
        @EditorName("hollowengine.gui.material_ref.inline.color")
        val color: Color = Color.WHITE,
        @EditorName("hollowengine.gui.material_ref.inline.blend")
        val blend: MaterialBlend = MaterialBlend.OPAQUE,
        @EditorName("hollowengine.gui.material_ref.inline.double_sided")
        val doubleSided: Boolean = false,
        @EditorName("hollowengine.gui.material_ref.inline.emissive")
        val emissive: Boolean = false,
    ) : MaterialRef
}
