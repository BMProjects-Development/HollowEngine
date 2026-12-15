package ru.hollowhorizon.hollowengine.common.ui.scene

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.SchemaType

@Serializable
@SchemaType
data class SurfaceResolution(val width: Int, val height: Int)

@Serializable
@SchemaType
data class AnchorPoint(val x: Float = 0.5f, val y: Float = 0.5f)

@Serializable
@SchemaType
data class ViewInfluence(
    val maxDistance: Float? = null,
    val fadeStart: Float? = null,
    val requireInView: Boolean = false,
    val requireLineOfSight: Boolean = false,
) {
    companion object {
        val Unrestricted = ViewInfluence()
    }
}

@Serializable
enum class SurfaceAudience { OWNER, VIEWERS, SPATIAL }

@Serializable
enum class SurfaceAction { SHOW, HIDE, TOGGLE, EVENT }
