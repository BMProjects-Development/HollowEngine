package ru.hollowhorizon.hollowengine.client.ui.ide.panels

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import net.minecraft.client.Minecraft
import net.minecraft.core.Direction
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.ClipContext
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.HitResult
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.client.editor.*
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.ui.UiCanvasDrawScope
import ru.hollowhorizon.hollowengine.client.ui.UiDragItem
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneAssetDrop
import ru.hollowhorizon.hollowengine.client.ui.ide.files.sounds.AudioFileExtensions
import ru.hollowhorizon.hollowengine.client.ui.ide.projectPathReference
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.common.colliders.EntityColliders
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scene.PrefabOwner
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.sounds.*
import ru.hollowhorizon.hollowengine.common.utils.PlayerPermissions
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.VfxFormat
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Models, effects, sounds and pictures dragged from the project or the asset manager onto the game panel become world objects. */
internal object GameViewportDrop {
    const val TARGET_ID = "game-viewport-drop"

    /** How far the ray looks for something to stand the object on. */
    private const val REACH = 128.0

    /** Where the object goes when the ray meets nothing: in the air, this far along it. */
    private const val MISS_DISTANCE = 8.0

    /** What becomes a decal: pictures, and videos when the Media addon plays them. */
    private val DecalExtensions = listOf(".png") + Decal.VideoExtensions

    private const val MARKER_RADIUS = 0.4
    private const val MARKER_SEGMENTS = 32

    /** Where the dragged file would land, while it is over the panel. */
    var preview by mutableStateOf<Vec3?>(null)
        private set

    private fun placeableFile(item: UiDragItem): HollowIdeFileDrag? {
        val file = item.payload as? HollowIdeFileDrag ?: return null
        if (file.isDirectory) return null
        if (file.path.endsWith(ScenePrefab.EXTENSION, ignoreCase = true)) return file
        if (!file.path.startsWith("assets/")) return null
        val reference = projectPathReference(file.path)
        return file.takeIf {
            reference.endsWith(VfxFormat.EXTENSION, ignoreCase = true) || HollowModelManager.supports(reference) ||
                    AudioFileExtensions.any { reference.endsWith(it, ignoreCase = true) } ||
                    DecalExtensions.any { reference.endsWith(it, ignoreCase = true) }
        }
    }

    fun accepts(item: UiDragItem): Boolean =
        placeableFile(item) != null && Minecraft.getInstance().player?.hasPermissions(PlayerPermissions.GAMEMASTER) == true

    fun hover(panel: UiRect?, x: Float, y: Float) {
        preview = panel?.let { hitAt(it, x, y) }?.point
    }

    fun drop(item: UiDragItem, panel: UiRect?, x: Float, y: Float): Boolean {
        preview = null
        val file = placeableFile(item) ?: return false
        val hit = panel?.let { hitAt(it, x, y) } ?: return false
        val prefab = runCatching { prefabFor(file.path, hit.face) }.getOrElse { error ->
            HollowNotifications.info("hollowengine.gui.ide.objects.prefab_read_failed".lang(error.message.orEmpty()))
            return false
        }
        WorldObjectEditing.spawn(prefab, hit.point, file.path.substringAfterLast('/').substringBeforeLast('.'))
        return true
    }

    private fun prefabFor(path: String, face: Direction): ScenePrefab {
        if (path.endsWith(VfxFormat.EXTENSION, ignoreCase = true)) {
            val id = requireNotNull(SceneAssetDrop.effectReference(path)) { "hollowengine.gui.ide.objects.effect_needs_asset_path".lang }
            return ScenePrefab.of(base = id.toString())
        }
        SceneAssetDrop.read(path)?.let { prefab ->
            val linked = ScenePrefabs.resourceLocationOf(path)
            if (linked != null && prefab.ownerType == PrefabOwner.SCENE)
                return ScenePrefab.of(base = linked.toString(), ownerType = PrefabOwner.SCENE)
            return prefab
        }
        val asset = projectPathReference(path)
        if (HollowModelManager.supports(asset)) return ScenePrefab.of(base = asset)
        return worldObjectPrefab {
            when {
                AudioFileExtensions.any { asset.endsWith(it, ignoreCase = true) } -> attach(
                    Sound(
                        source = asset,
                        playback = SoundPlayback(repeat = SoundRepeat.Forever, falloff = SoundFalloff(distance = 4f)),
                        areas = listOf(SoundArea.Box(offset = Vec3f(0f, 2f, 0f), size = Vec3f(8f, 4f, 8f))),
                    ),
                )
                else -> create("decal").apply {
                    localTransform.set(decalPoseOf(face))
                    attach(Decal(texture = asset))
                }
            }
        }
    }

    fun clear() {
        preview = null
    }


    /** Where a ray from the panel met the world, and the face of the block it met there; up off any block. */
    private class Hit(val point: Vec3, val face: Direction = Direction.UP)

    /** What lies under ([x], [y]) of the IDE surface, through the game image drawn in [image]. */
    private fun hitAt(image: UiRect, x: Float, y: Float): Hit? {
        if (image.width <= 0f || image.height <= 0f) return null
        val projector = WorldToScreenProjector
        val ray = projector.screenRay(
            (x - image.x) / image.width * projector.width,
            (y - image.y) / image.height * projector.height,
        ) ?: return null
        val minecraft = Minecraft.getInstance()
        val level = minecraft.level ?: return null
        val player = minecraft.player ?: return null

        val start = ray.origin
        val end = start.add(ray.direction.scale(REACH))
        val block = level.clip(ClipContext(start, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player))
        val blockPoint = block.location.takeIf { block.type != HitResult.Type.MISS }
        val blockDistance = blockPoint?.distanceToSqr(start) ?: (REACH * REACH)
        val search = AABB(start, blockPoint ?: end).inflate(1.0)
        val collider = EntityColliders.pick(
            level, player, start, blockPoint ?: end, search, { it !is Player }, blockDistance, null
        ) { true }
        collider?.let { return Hit(it.location) }
        if (blockPoint != null) return Hit(blockPoint, block.direction)
        return Hit(start.add(ray.direction.scale(MISS_DISTANCE)))
    }

    /** A ring on the ground where the object will stand, drawn over the game image laid out in [image]. */
    fun drawMarker(scope: UiCanvasDrawScope, image: UiRect, point: Vec3) {
        val projector = WorldToScreenProjector
        val ring = (0 until MARKER_SEGMENTS).map { index ->
            val angle = index * 2.0 * PI / MARKER_SEGMENTS
            val screen =
                projector.project(point.x + cos(angle) * MARKER_RADIUS, point.y, point.z + sin(angle) * MARKER_RADIUS)
            if (!screen.onScreen) return
            Pt(image.x + screen.x / projector.width * image.width, image.y + screen.y / projector.height * image.height)
        }
        GizmoRenderer.strokeLine(scope, ring, GizmoColors.BOUNDS_ACTIVE, 1.6f, closed = true)
    }
}
