package ru.hollowhorizon.hollowengine.common.ui.scene

import ru.hollowhorizon.hollowengine.common.textures.TextureProvider
import ru.hollowhorizon.hollowengine.common.textures.TextureContext
import kotlinx.serialization.SerialName
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorDescription
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorIcon
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.entity.Entity
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.style.UiImageFit
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorNotAnimated
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidget
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidgets
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.HudPlacement
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.util.UUID
import ru.hollowhorizon.hollowengine.generated.Assets
import ru.hollowhorizon.hollowengine.generated.Lang

/** A null resolution follows the viewport. Logical dimensions are independent of the world scale. */
@Registerable
@Syncable
@SerialName("hollowengine:ui/surface")
@AllowsChildren(UiCompatible::class)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.INTERFACE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.LAYERS_ID)
class UiSurface(
    var resolution: SurfaceResolution? = null,
    var fit: UiImageFit = UiImageFit.CONTAIN,
    var theme: String? = null,
    var stylesheet: String? = null,
    var background: Color? = null,
    var refreshRate: Float? = null,
) : Component(), SceneScope, TextureProvider {
    override fun textureSize(output: String) = resolution?.takeIf { it.valid() }?.let { it.width to it.height }
    override fun texture(output: String, context: TextureContext) = if (output in textureOutputs) context.surface(this) else null
}

/** An unset source refers to the surface on the projection's own node. */
abstract class UiProjection : Component() {
    /** The concrete schema owns the delegate and stores its address. */
    abstract var source: UiSurface?

    open fun resolveSurface(): UiSurface? {
        val surface = if (refAddress("source") == null) sceneObject?.componentOfType<UiSurface>() else source
        return surface?.takeIf { it.availableTo(scene) }
    }
}

/** Draw the source in one HUD slot. Larger layers cover lower ones within that slot. */
@Registerable
@Syncable
@AllowMultiple
@SerialName("hollowengine:ui/screen_projection")
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.INTERFACE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.View.PREVIEW_ID)
@RequiresExtension(SceneWorldSpace::class)
class ScreenProjection(
    var audience: SurfaceAudience = SurfaceAudience.Owner,
    var hudLayer: String? = null,
    var placement: HudPlacement = HudPlacement.AFTER,
    var layer: Int = 0,
    /** Suppression lasts only while this projection is visible in the local player's view. */
    @EditorWidget(EditorWidgets.HUD_LAYERS)
    @EditorNotAnimated
    var hiddenLayers: Set<ResourceLocation> = emptySet(),
    var interactive: Boolean = false,
    var influence: ViewInfluence = ViewInfluence(),
    @EditorDescription(Lang.Hollowengine.Gui.SceneUi.CURSOR_HINT)
    var cursor: CursorMode = CursorMode.AUTO,
) : UiProjection() {
    override var source: UiSurface? by componentRef()
}

/** HUD suppression key for one attached projection, including repeated instances of a prefab. */
val ScreenProjection.hudId: ResourceLocation
    get() {
        val path = requireNotNull(sceneObject).address.path.joinToString("/") { "${it.length}:$it" }
        val entity = scene.extensionOrNull<Entity>()?.uuid
        val key = UUID.nameUUIDFromBytes("$entity/$path/$componentId".toByteArray())
        return ResourceLocation.fromNamespaceAndPath("hollowengine", "ui/projection/$key")
    }

/** Places the fixed-size HUD surface at the projected target, defaulting to this node. */
@Registerable
@Syncable
@SerialName("hollowengine:ui/marker")
@RequiresComponent(ScreenProjection::class)
@EditorCategory(Lang.Hollowengine.Gui.ComponentCategories.INTERFACE)
@EditorIcon(Assets.Hollowengine.Textures.Gui.Icons.Timeline.PIN_ID)
class UiMarker(
    var clampToEdge: Boolean = false,
    var edgeInset: Float = 0f,
) : Component() {
    var target: SceneObject? by nodeRef()
}
