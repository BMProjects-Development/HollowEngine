package ru.hollowhorizon.hollowengine.common.ui.scene

import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.UiColor
import ru.hollowhorizon.hollowengine.client.ui.style.UiImageFit
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.HudPlacement

/** A null resolution follows the viewport. Logical dimensions are independent of the world scale. */
@Registerable
@Syncable
@SerialName("hollowengine:ui/surface")
@WorldSpace
class UiSurface(
    var resolution: SurfaceResolution? = null,
    var fit: UiImageFit = UiImageFit.CONTAIN,
    var theme: String? = null,
    var stylesheet: String? = null,
    var background: UiColor? = null,
    var refreshRate: Float? = null,
) : Component()

/** An unset source refers to the surface on the projection's own node. */
@WorldSpace
abstract class UiProjection : Component() {
    var source: UiSurface? by componentRef()

    fun resolveSurface(): UiSurface? {
        val surface = if (refAddress("source") == null) sceneObject?.componentOfType<UiSurface>() else source
        return surface?.takeIf { it.owner.isActive && it.owner.componentEnabled(it.componentId) }
    }
}

@Registerable
@Syncable
@SerialName("hollowengine:ui/world_projection")
class WorldProjection(
    var width: Float = 1f,
    var emissive: Boolean = true,
    var doubleSided: Boolean = false,
    var interactive: Boolean = false,
    var reach: Float = 5f,
    var influence: ViewInfluence = ViewInfluence(),
) : UiProjection()

@Registerable
@Syncable
@AllowMultiple
@SerialName("hollowengine:ui/screen_projection")
class ScreenProjection(
    var audience: SurfaceAudience = SurfaceAudience.OWNER,
    var hudLayer: String? = null,
    var placement: HudPlacement = HudPlacement.AFTER,
    var layer: Int = 0,
    var interactive: Boolean = false,
    var influence: ViewInfluence = ViewInfluence(),
) : UiProjection()

@Registerable
@Syncable
@SerialName("hollowengine:ui/marker")
@WorldSpace
class UiMarker(
    var clampToEdge: Boolean = false,
    var edgeInset: Float = 0f,
) : Component() {
    var target: SceneObject? by nodeRef()
}
