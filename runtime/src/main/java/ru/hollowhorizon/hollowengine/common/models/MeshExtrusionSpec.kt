package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.models.internal.extrusion.ClientMeshExtrusion
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorRange
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresComponent
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

private const val DEFAULT_THICKNESS = 1.0f / 32.0f
private const val MAX_THICKNESS = 1.0

/** Extrudes the visible texels along the surface normals, or against them when [thickness] is negative. */
@Registerable
@Syncable
@RequiresComponent(Mesh::class)
@SerialName(MeshExtrusionSpec.TYPE_ID)
@EditorName(Lang.Hollowengine.Gui.RigEditor.KIND_MESH_EXTRUSION)
@Runtime(ClientMeshExtrusion::class, LogicalSide.CLIENT)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.GEOMETRY)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.GIZMO_SCALE_ID)
open class MeshExtrusionSpec(
    @EditorName(Lang.Hollowengine.Gui.RigEditor.EXTRUSION_THICKNESS)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.EXTRUSION_THICKNESS_HINT)
    @EditorRange(-MAX_THICKNESS, MAX_THICKNESS)
    @EditorNotAnimated
    var thickness: Float = DEFAULT_THICKNESS,
) : Component() {
    init {
        require(thickness in -MAX_THICKNESS.toFloat()..MAX_THICKNESS.toFloat()) {
            "Invalid mesh extrusion thickness: $thickness"
        }
    }

    companion object {
        const val TYPE_ID = "hollowengine:rig/mesh_extrusion"
    }
}
