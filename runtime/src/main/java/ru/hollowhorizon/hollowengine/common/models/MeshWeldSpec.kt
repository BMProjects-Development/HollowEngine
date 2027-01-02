package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.models.internal.weld.ClientMeshWeld
import ru.hollowhorizon.hollowengine.common.attachments.editor.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.RequiresComponent
import ru.hollowhorizon.hollowengine.common.scene.Runtime
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang


/**
 * Welds a mesh's seam face to a neighboring [bone] so two rigid cubes meeting at an elbow, knee,
 * or torso joint deform as one continuous limb instead of separating and clipping.
 */
@Registerable
@AllowMultiple
@Syncable
@RequiresComponent(Mesh::class)
@SerialName("hollowengine:rig/mesh_weld")
@EditorName(Lang.Hollowengine.Gui.RigEditor.KIND_MESH_WELD)
@Runtime(ClientMeshWeld::class, LogicalSide.CLIENT)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.GEOMETRY)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.LINK_ID)
open class MeshWeldSpec(
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Weld.BONE)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Weld.Bone.HINT)
    @EditorBone
    @EditorNotAnimated
    var bone: String = "",
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Weld.MODE)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Weld.Mode.HINT)
    @EditorNotAnimated
    var mode: MeshWeldMode = MeshWeldMode.SHARP,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Weld.SMOOTHNESS)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Weld.Smoothness.HINT)
    @EditorRange(MIN_SMOOTHNESS, MAX_SMOOTHNESS)
    @EditorNotAnimated
    var smoothness: Float = 0.5f,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Weld.SEGMENTS)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Weld.Segments.HINT)
    @EditorRange(1.0, MAX_SEGMENTS.toDouble())
    @EditorNotAnimated
    var segments: Int = 4,
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Weld.MITER_LIMIT)
    @EditorDescription(Lang.Hollowengine.Gui.RigEditor.Weld.MiterLimit.HINT)
    @EditorRange(1.0, MAX_MITER_LIMIT)
    @EditorNotAnimated
    var miterLimit: Float = 2.0f,
) : Component() {
    init {
        require(smoothness in MIN_SMOOTHNESS.toFloat()..MAX_SMOOTHNESS.toFloat()) {
            "Invalid mesh weld smoothness: $smoothness"
        }
        require(segments in 1..MAX_SEGMENTS) {
            "Invalid mesh weld segments: $segments"
        }
        require(miterLimit in 1.0f..MAX_MITER_LIMIT.toFloat()) {
            "Invalid mesh weld miter limit: $miterLimit"
        }
    }

    companion object {
        const val MIN_SMOOTHNESS = 0.05
        const val MAX_SMOOTHNESS = 1.0
        const val MAX_SEGMENTS = 16
        const val MAX_MITER_LIMIT = 4.0
    }
}

/** How the joint between two welded meshes deforms when the neighboring bone rotates. */
@Serializable
enum class MeshWeldMode {
    /** Keeps straight cube sides meeting cleanly along the joint's bisector plane with volume preservation. */
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Weld.Mode.SHARP)
    SHARP,

    /** Subdivides the bend zone near the joint and curves it smoothly along a circular arc. */
    @EditorName(Lang.Hollowengine.Gui.RigEditor.Weld.Mode.SMOOTH)
    SMOOTH,
}
