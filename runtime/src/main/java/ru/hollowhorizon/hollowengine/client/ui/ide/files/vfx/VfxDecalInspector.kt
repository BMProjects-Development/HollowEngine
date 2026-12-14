package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.Composable
import ru.hollowhorizon.hollowengine.client.ui.inspector.AutoFields
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentJson
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.edited

private val customFields = setOf(Decal::color.name, Decal::opacity.name)

@Composable
internal fun DecalFields(document: VfxNodeEditing, state: VfxInspectorState, node: Decal) {
    Folding(state, "decal", vfxText("section_decal"), VfxIcons.DECAL) {
        VfxColorRow("hollowengine.gui.decal.color".lang, node.color, "color", "hollowengine.gui.decal.color.hint".lang) {
            document.replace(node.edited { color = it })
        }
        VfxValueRow("hollowengine.gui.decal.opacity".lang, node.opacity, "opacity") {
            document.replace(node.edited { opacity = it })
        }
        val codec = ComponentJson.serializerOf(node) ?: return@Folding
        val json = ComponentJson.encode(node, codec) ?: return@Folding
        AutoFields(null, codec.descriptor, json, "/vfx-decal-${document.fieldKey}", excluded = customFields) { edited ->
            (ComponentJson.decode(codec, edited) as? Decal)?.let { document.replace(it) }
        }
    }
}
