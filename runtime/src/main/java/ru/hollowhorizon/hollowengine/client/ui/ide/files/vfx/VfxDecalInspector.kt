package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import ru.hollowhorizon.hollowengine.common.scene.*
import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.inspector.AutoFields
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.decals.Decal

private val customFields = setOf(Decal::color.name, Decal::opacity.name)

@Composable
internal fun DecalFields(document: VfxNodeEditing, state: VfxInspectorState, node: ComponentConfig) {
    Folding(state, "decal", vfxText("section_decal"), VfxIcons.DECAL) {
        VfxColorRow("hollowengine.gui.decal.color".lang, node[Decal::color], "color", "hollowengine.gui.decal.color.hint".lang) {
            document.replace(node.with(Decal::color, it))
        }
        VfxValueRow("hollowengine.gui.decal.opacity".lang, node[Decal::opacity], "opacity") {
            document.replace(node.with(Decal::opacity, it))
        }
        val type = node.type
        AutoFields(null, type.codec.descriptor, node, "/vfx-decal-${document.fieldKey}", excluded = customFields) { edited ->
            document.replace(edited)
        }
    }
}
