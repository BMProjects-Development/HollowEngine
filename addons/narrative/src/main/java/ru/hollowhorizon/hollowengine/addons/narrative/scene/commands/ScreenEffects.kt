package ru.hollowhorizon.hollowengine.addons.narrative.scene.commands

import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryParamTrait
import ru.hollowhorizon.hollowengine.addons.narrative.story.StoryCategory
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.addons.narrative.speech.StoryAudience
import ru.hollowhorizon.hollowengine.addons.narrative.story.*
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.entity.LivingEntityDeathEvent
import ru.hollowhorizon.hollowengine.common.time.sec
import ru.hollowhorizon.hollowengine.common.ui.hud.EngineHudLayers
import ru.hollowhorizon.hollowengine.common.ui.hud.VanillaHudLayers
import ru.hollowhorizon.hollowengine.common.ui.net.hiddenHudLayers
import ru.hollowhorizon.hollowengine.common.ui.net.hideHudLayers
import ru.hollowhorizon.hollowengine.common.ui.net.showAllHudLayers
import java.util.WeakHashMap
import kotlin.time.Duration
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorCategory
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorWidget

/** Covers the screen with [color] and optional formatted [text]. Undo restores the previous fade. */
@EditorCategory(StoryCategory.SCREEN)
@Action("fade-in")
suspend fun ServerPlayer.fadeIn(
    time: Duration = DEFAULT_FADE,
    @EditorWidget(StoryParamTrait.Widget.COLOR) color: String = BLACK,
    text: String = "",
) = action(this, time, color, text) {
    val before = captureOr(emptyList()) { listOfNotNull(ScreenEffects.fadeOf(this@fadeIn)) }.firstOrNull()
    val next = FadeState(parseColor(color), text)
    undo { ScreenEffects.setFade(this@fadeIn, before) }
    fastForward {
        ScreenEffects.borrow(this@fadeIn)?.fade = true
        ScreenEffects.setFade(this@fadeIn, next)
    }
    perform {
        ScreenEffects.borrow(this@fadeIn)?.fade = true
        ScreenEffects.setFade(this@fadeIn, next, time.inWholeMilliseconds)
        delay(time)
    }
}

/** Uncovers the screen; undo restores its previous fade and text. */
@EditorCategory(StoryCategory.SCREEN)
@Action("fade-out")
suspend fun ServerPlayer.fadeOut(time: Duration = DEFAULT_FADE, color: String = BLACK) =
    action(this, time, color) {
        val before = captureOr(listOf(FadeState(parseColor(color), ""))) {
            listOfNotNull(ScreenEffects.fadeOf(this@fadeOut))
        }.firstOrNull()
        undo { ScreenEffects.setFade(this@fadeOut, before) }
        fastForward { ScreenEffects.setFade(this@fadeOut, null) }
        perform {
            ScreenEffects.setFade(this@fadeOut, null, time.inWholeMilliseconds, parseColor(color))
            delay(time)
        }
    }

/**
 * `@hide-hud player` hides the whole HUD, `except=[chat]` keeps what is listed and `only=[crosshair, hotbar]` hides
 * just those; vanilla layers go by their bare names. Undone, the HUD is as it was before.
 */
@EditorCategory(StoryCategory.SCREEN)
@Action("hide-hud")
suspend fun ServerPlayer.hideHud(
    @Suggestions(HudLayerNames::class) only: List<String>? = null,
    @Suggestions(HudLayerNames::class) except: List<String>? = null,
) = action(this, only, except) {
    val before = capture { hiddenHudLayers().map(ResourceLocation::toString) }
    undo { restoreHud(before) }
    perform {
        val layers = (only?.let(::layersOf) ?: ALL_LAYERS) - except?.let(::layersOf).orEmpty()
        ScreenEffects.borrow(this@hideHud)?.rememberHud(hiddenHudLayers())
        hideHudLayers(*layers.toTypedArray())
    }
}

/** Shows the HUD as it was before the scene hid it, or all of it. Undone, the HUD is as it was before. */
@EditorCategory(StoryCategory.SCREEN)
@Action("show-hud")
suspend fun ServerPlayer.showHud() = action(this) {
    val before = capture { hiddenHudLayers().map(ResourceLocation::toString) }
    undo { restoreHud(before) }
    perform { ScreenEffects.giveHudBack(this@showHud, ScreenEffects.borrowed(this@showHud)?.takeHud()) }
}

/**
 * `@camera player [25, 70, -171] [-158, 2] time=1500 fov=60`: moves the camera of [this] to [location] facing
 * [rotation], `[yaw, pitch]` or `[yaw, pitch, roll]` as F3 shows them. Undone, the player has their camera back.
 */
@EditorCategory(StoryCategory.CAMERA)
@Action("camera")
suspend fun ServerPlayer.moveCamera(
    location: Vec3,
    rotation: List<Float>,
    time: Duration = DEFAULT_CAMERA,
    fov: Float = DEFAULT_FOV,
) = action(this, location, rotation, time, fov) {
    require(rotation.size in 2..3) { "camera rotation must be [yaw, pitch] or [yaw, pitch, roll]" }
    fun pose(duration: Duration) = StoryCameraPacket(
        location.x.toFloat(), location.y.toFloat(), location.z.toFloat(),
        pitch = rotation[1], yaw = rotation[0], roll = rotation.getOrElse(2) { 0f },
        fov = fov,
        durationMillis = duration.inWholeMilliseconds,
    )
    undo { StoryReleaseCameraPacket(0L).send(this@moveCamera) }
    fastForward { pose(Duration.ZERO).send(this@moveCamera) }
    perform {
        ScreenEffects.borrow(this@moveCamera)?.camera = true
        pose(time).send(this@moveCamera)
        delay(time)
    }
}

/** Gives the player their camera back over [time]. */
@EditorCategory(StoryCategory.CAMERA)
@SimpleAction("release-camera")
suspend fun ServerPlayer.releaseCamera(time: Duration = DEFAULT_CAMERA) {
    StoryReleaseCameraPacket(time.inWholeMilliseconds).send(this)
    delay(time)
}

/**
 * The screens scenes borrow. A scene that faded the screen out, hid the HUD or took the camera gives them back when it
 * ends for any reason, a crash and a server stop included, and when the player dies: nobody may be left staring at a
 * black screen with no HUD and a camera that is not theirs.
 */
@Serializable
internal data class FadeState(val color: Int, val text: String)

internal object ScreenEffects {
    private val borrowed = WeakHashMap<StoryAudience, BorrowedScreens<ServerPlayer, Set<ResourceLocation>>>()
    private val fades = WeakHashMap<ServerPlayer, FadeState>()

    fun fadeOf(player: ServerPlayer): FadeState? = fades[player]

    fun setFade(player: ServerPlayer, state: FadeState?, duration: Long = 0L, clearColor: Int = 0) {
        if (state == null) {
            fades.remove(player)
            if (duration <= 0L) StoryClearFadePacket.send(player)
            else StoryFadePacket(0f, duration, clearColor).send(player)
        } else {
            fades[player] = state
            StoryFadePacket(1f, duration, state.color, state.text).send(player)
        }
    }

    /** What the current scene borrowed from this player; null outside a scene. */
    suspend fun borrow(player: ServerPlayer): BorrowedScreens.State<Set<ResourceLocation>>? {
        val audience = currentCoroutineContext()[StoryAudience] ?: return null
        return borrowed.getOrPut(audience) {
            BorrowedScreens(
                clearFade = { setFade(it, null) },
                releaseCamera = { StoryReleaseCameraPacket(0L).send(it) },
                restoreHud = ::giveHudBack,
            )
        }.borrow(player)
    }

    suspend fun borrowed(player: ServerPlayer): BorrowedScreens.State<Set<ResourceLocation>>? =
        currentCoroutineContext()[StoryAudience]?.let(borrowed::get)?.get(player)

    /** Gives back what the scene of [audience] borrowed, as it ends. */
    fun giveBack(audience: StoryAudience) {
        borrowed.remove(audience)?.giveBackAll()
    }

    @SubscribeEvent
    fun onPlayerDeath(event: LivingEntityDeathEvent) {
        val player = event.entity as? ServerPlayer ?: return
        borrowed.values.forEach { it.giveBack(player) }
    }

    fun giveHudBack(player: ServerPlayer, before: Set<ResourceLocation>?) {
        if (before.isNullOrEmpty()) player.showAllHudLayers() else player.hideHudLayers(*before.toTypedArray())
    }
}

private fun ServerPlayer.restoreHud(hidden: List<String>) =
    ScreenEffects.giveHudBack(this, hidden.mapNotNull(ResourceLocation::tryParse).toSet())

/** The HUD layers by the names [hideHud] takes: bare for vanilla ones. */
object HudLayerNames : SuggestionSource {
    override val values: List<String>
        get() = ALL_LAYERS.map { if (it.namespace == "minecraft") it.path else it.toString() }.sorted()
}

/** Accepts bare vanilla names (`chat`) and full ids alike. */
private fun layersOf(names: List<String>): Set<ResourceLocation> =
    names.map { EngineHudLayers.parse(it.trim()) }.toSet()

/** `#RRGGBB`, or black when it is not one. */
private fun parseColor(color: String): Int = color.removePrefix("#").toIntOrNull(16) ?: 0x000000

private val ALL_LAYERS: Set<ResourceLocation> get() = (VanillaHudLayers.all + EngineHudLayers.all).toSet()

private val DEFAULT_FADE = 0.5.sec
private val DEFAULT_CAMERA = 1.sec
private const val DEFAULT_FOV = 70f
private const val BLACK = "#000000"
