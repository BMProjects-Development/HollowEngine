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

private const val DEFAULT_THICKNESS = 1.0f / 32.0f
private const val MAX_THICKNESS = 1.0

/** Extrudes the visible texels along the surface normals, or against them when [thickness] is negative. */
@Registerable
@Syncable
@RequiresComponent(Mesh::class)
@SerialName(MeshExtrusionSpec.TYPE_ID)
@EditorName("hollowengine.gui.rig_editor.kind_mesh_extrusion")
@Runtime(ClientMeshExtrusion::class, LogicalSide.CLIENT)
@EditorCategory("hollowengine.gui.component_categories.geometry")
@EditorIcon("hollowengine:textures/gui/icons/gizmo_scale.svg")
open class MeshExtrusionSpec(
    @EditorName("hollowengine.gui.rig_editor.extrusion_thickness")
    @EditorDescription("hollowengine.gui.rig_editor.extrusion_thickness_hint")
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
