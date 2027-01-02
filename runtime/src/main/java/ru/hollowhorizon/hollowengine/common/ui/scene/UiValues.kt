package ru.hollowhorizon.hollowengine.common.ui.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.utils.nbt.ForUuid
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Lang

@Serializable
@SchemaType
data class SurfaceResolution(val width: Int, val height: Int)

@Serializable
@SchemaType
data class AnchorPoint(val x: Float = 0.5f, val y: Float = 0.5f)

/** Distances are measured from the camera in blocks. A missing limit leaves distance unrestricted. */
@Serializable
@SchemaType
data class ViewInfluence(
    val maxDistance: Float? = null,
    val fadeStart: Float? = null,
    @EditorDescription(Lang.Hollowengine.Gui.SceneUi.FRUSTUM_HINT)
    val requireInView: Boolean = false,
    @EditorDescription(Lang.Hollowengine.Gui.SceneUi.LOS_HINT)
    val requireLineOfSight: Boolean = false,
) {
    companion object {
        val Unrestricted = ViewInfluence()
    }
}

/** Selects viewers of a tracked scene. Visibility tests apply independently to every audience. */
@Serializable
sealed interface SurfaceAudience : SchemaCopyable {
    /** Only the player whose entity carries the projection. */
    @Serializable
    @SerialName("owner")
    data object Owner : SurfaceAudience

    /** An explicit allowlist. Empty means nobody. */
    @Serializable
    @SerialName("viewers")
    data class Viewers(val players: Set<@Serializable(ForUuid::class) UUID> = emptySet()) : SurfaceAudience

    /** Everyone tracking the source. Configure [ViewInfluence.maxDistance] to restrict range. */
    @Serializable
    @SerialName("spatial")
    data object Spatial : SurfaceAudience

    override fun copyForSchema(): SurfaceAudience = when (this) {
        Owner, Spatial -> this
        is Viewers -> copy(players = players.toSet())
    }
}

@Serializable
enum class SurfaceAction { SHOW, HIDE, TOGGLE, EVENT }

@Serializable
enum class CursorMode {
    AUTO, FREE, UNCHANGED;

    fun requestsPointer(interactive: Boolean) = this == FREE || this == AUTO && interactive
}
