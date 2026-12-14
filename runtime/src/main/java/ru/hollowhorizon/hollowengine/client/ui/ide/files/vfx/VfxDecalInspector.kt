package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.inspector.AutoFields
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentJson
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.edited

@Composable
internal fun DecalFields(document: VfxNodeEditing, state: VfxInspectorState, node: Decal) {
    Folding(state, "decal", vfxText("section_decal"), VfxIcons.DECAL) {
        VfxValueRow(vfxText("decal_opacity"), node.opacityMultiplier, "opacityMultiplier", vfxText("decal_opacity_hint")) {
            document.replace(node.edited { opacityMultiplier = it })
        }
        VfxColorRow(vfxText("tint"), node.tint, "tint") { document.replace(node.edited { tint = it }) }
        val codec = ComponentJson.serializerOf(node) ?: return@Folding
        val json = ComponentJson.encode(node, codec) ?: return@Folding
        AutoFields(null, codec.descriptor, json, "/vfx-decal-${document.fieldKey}") { edited ->
            (ComponentJson.decode(codec, edited) as? Decal)?.let { document.replace(it) }
        }
    }
}
