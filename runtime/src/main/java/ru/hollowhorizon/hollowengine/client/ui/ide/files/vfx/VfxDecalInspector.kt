package ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx

import androidx.compose.runtime.Composable
import kotlinx.serialization.json.JsonObject
import ru.hollowhorizon.hollowengine.client.ui.inspector.AutoFields
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentJson
import ru.hollowhorizon.hollowengine.common.decals.DecalData
import ru.hollowhorizon.hollowengine.common.scene.edited
import ru.hollowhorizon.hollowengine.common.vfx.VfxDecalSpec

/** How strong the decal of a node is and what it is tinted, then the decal itself, the same as any decal. */
@Composable
internal fun DecalFields(document: VfxNodeEditing, state: VfxInspectorState, node: VfxDecalSpec) {
    Folding(state, "decal", vfxText("section_decal"), VfxIcons.DECAL) {
        VfxValueRow(vfxText("decal_opacity"), node.opacity, "opacity", vfxText("decal_opacity_hint")) {
            document.replace(node.edited { opacity = it })
        }
        VfxColorRow(vfxText("tint"), node.tint, "tint") { document.replace(node.edited { tint = it }) }
        val format = ComponentJson.format
        val json = format.encodeToJsonElement(DecalData.serializer(), node.decal) as JsonObject
        AutoFields(null, DecalData.serializer().descriptor, json, "/vfx-decal-${document.fieldKey}") { edited ->
            runCatching { format.decodeFromJsonElement(DecalData.serializer(), edited) }.getOrNull()
                ?.let { document.replace(node.edited { decal = it }) }
        }
    }
}
