package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.MaterialReferencePicker
import ru.hollowhorizon.hollowengine.client.ui.inspector.AutoFields
import ru.hollowhorizon.hollowengine.client.ui.inspector.MaterialEditorTarget
import ru.hollowhorizon.hollowengine.client.ui.inspector.MaterialSpecEditor
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.generated.Lang

@Composable
internal fun DecalFields(document: VfxNodeEditing, state: VfxInspectorState, node: ComponentConfig) {
    val id = "vfx-decal-${document.fieldKey}"
    Folding(state, "material", Lang.Hollowengine.Gui.Vfx.SECTION_MATERIAL.lang, VfxIcons.MATERIAL) {
        val owner = document.owner
        val ref = node[Decal::material]
        fun select(value: MaterialRef) = document.replace(node.with(Decal::material, value))
        MaterialReferencePicker(id, owner, owner?.enclosingSourceRoot(), ref, MaterialEditorTarget.DECAL, ::select)
        if (ref is MaterialRef.Inline) {
            MaterialSpecEditor(id, ref.material, defaults = null, prefix = "material.material", target = MaterialEditorTarget.DECAL) {
                select(MaterialRef.Inline(it))
            }
        }
    }
    Folding(state, "decal", Lang.Hollowengine.Gui.Vfx.SECTION_DECAL.lang, VfxIcons.DECAL) {
        AutoFields(null, node.type.codec.descriptor, node, "/$id", excluded = setOf(Decal::material.name)) { edited ->
            document.replace(edited)
        }
    }
}
