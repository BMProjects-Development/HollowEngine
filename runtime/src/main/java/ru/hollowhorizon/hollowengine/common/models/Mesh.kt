package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorAsset
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import ru.hollowhorizon.hollowengine.common.utils.Color

/** Built-in geometry in the local space of its owner. */
@Registerable
@Syncable
@Serializable
@SerialName("hollowengine:mesh")
@EditorName("hollowengine.gui.scene_mesh.name")
@EditorIcon("hollowengine:textures/gui/icons/vfx/node_cube.svg")
@Attach(SceneObject::class)
data class Mesh(
    @EditorName("hollowengine.gui.scene_mesh.shape")
    val shape: MeshShape = MeshShape.CUBE,
    @EditorName("hollowengine.gui.scene_mesh.segments")
    val segments: Int = 24,
    @EditorName("hollowengine.gui.scene_mesh.caps")
    val caps: Boolean = true,
    @EditorName("hollowengine.gui.scene_mesh.texture")
    @EditorAsset("png", "jpeg", "jpg")
    val texture: String = WHITE_TEXTURE,
    @EditorName("hollowengine.gui.scene_mesh.color")
    val color: Color = Color.WHITE,
) {
    internal val geometry: MeshGeometry get() = MeshGeometry.of(shape, segments, caps)

    companion object {
        const val WHITE_TEXTURE = "hollowengine:textures/particle/white.png"
    }
}

@Serializable
enum class MeshShape { PLANE, CUBE, SPHERE, CYLINDER }

/** Cache key for the geometry shared by scene meshes and particle rendering. */
data class MeshGeometry(val shape: MeshShape, val segments: Int, val caps: Boolean) {
    companion object {
        private const val MAX_SEGMENTS = 128
        private val plane = MeshGeometry(MeshShape.PLANE, 0, false)
        private val cube = MeshGeometry(MeshShape.CUBE, 0, false)

        fun of(shape: MeshShape, segments: Int = 24, caps: Boolean = true): MeshGeometry = when (shape) {
            MeshShape.PLANE -> plane
            MeshShape.CUBE -> cube
            MeshShape.SPHERE -> MeshGeometry(shape, segments.coerceIn(4, MAX_SEGMENTS), false)
            MeshShape.CYLINDER -> MeshGeometry(shape, segments.coerceIn(3, MAX_SEGMENTS), caps)
        }
    }
}
