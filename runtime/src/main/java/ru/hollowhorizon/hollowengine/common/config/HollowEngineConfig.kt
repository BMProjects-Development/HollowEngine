package ru.hollowhorizon.hollowengine.common.config

import ru.hollowhorizon.hollowengine.client.editor.GizmoEditMode
import ru.hollowhorizon.hollowengine.client.editor.GizmoOrientation

@ConfigName("hollowengine")
object HollowEngineConfig : Config() {
    val debugMode by property(false)

    @PropertyComment("Enables editor button in top left corner")
    @PropertyName("edit_mode")
    var editMode by property(EditMode.ENABLED)

    @PropertyComment("Show a confirmation dialog before hiding the HollowEngine toolbar")
    @PropertyName("show_toolbar_hide_confirmation")
    var showToolbarHideConfirmation by property(true)

    @PropertyComment("Font size used by the Hollow IDE code editor")
    @PropertyName("ide_editor_font_size")
    @PropertyRange(6.0f, 36.0f)
    var ideEditorFontSize by property(12f)

    @PropertyComment("Font size used by the Hollow IDE console")
    @PropertyName("ide_console_font_size")
    @PropertyRange(6.0f, 36.0f)
    var ideConsoleFontSize by property(10f)

    @PropertyComment("Gui Scale used by the Hollow IDE code editor; 0 follows the game, fractions like 1.5 are allowed")
    @PropertyName("ide_gui_scale")
    @PropertyRange(0.0f, 6.0f)
    var ideGuiScale by property(3f)

    @PropertyComment("Turns the world into an editor: clicking something fills the inspector with it")
    @PropertyName("editor_mode")
    var editorMode by property(false)

    @PropertyComment("Draws the transform handles on scene nodes. Independent of editor mode; a development tool")
    @PropertyName("transform_gizmo_enabled")
    var gizmoEnabled by property(false)

    @PropertyComment("Gizmo editing modes shown together, separated by commas: TRANSLATE, ROTATE, SCALE")
    @PropertyName("transform_gizmo_modes")
    var gizmoModes by property(GizmoEditMode.TRANSLATE.name)

    @PropertyComment("Which axes the gizmo's handles follow: GLOBAL (the world's), LOCAL (the object's) or VIEW (the camera's)")
    @PropertyName("transform_gizmo_orientation")
    var gizmoOrientation by property(GizmoOrientation.GLOBAL.name)

    @PropertyComment("Whether the timeline snaps times to frames: keys, the playhead, blocks")
    @PropertyName("timeline_snap")
    var timelineSnap by property(true)

    @PropertyComment("Whether the curve graph shows the handles of every key, not only of the picked ones")
    @PropertyName("timeline_curve_handles")
    var timelineCurveHandles by property(true)

    @PropertyComment("Frames per second the timeline snaps times to")
    @PropertyName("timeline_snap_fps")
    @PropertyRange(1.0f, 240.0f)
    var timelineSnapFps by property(20)

    @PropertyComment("Whether nodes dragged in a graph land on its grid")
    @PropertyName("graph_snap_to_grid")
    var graphSnapToGrid by property(false)

    @PropertyComment("Screen-space reflections on models without a shader pack (OFF, LOW, MEDIUM, HIGH)")
    @PropertyName("screen_space_reflections")
    var screenSpaceReflections by property(ScreenReflectionQuality.DEFAULT)

    @PropertyComment("Shadows cast by local lights (OFF, FAST, NORMAL, DETAILED)")
    @PropertyName("local_shadow_quality")
    var localShadowQuality by property(LocalShadowQuality.DEFAULT)

    @PropertyComment("Resolution of local fog, auras and light shafts (OFF, FAST, NORMAL, DETAILED)")
    @PropertyName("volume_quality")
    var volumeQuality by property(VolumeQuality.DEFAULT)

    @PropertyComment(
        "Characters kept ready before a TrueType font is first drawn. Anything outside this still " +
                "renders, it just appears a frame or two after it is first met, so widen it only for " +
                "alphabets used constantly. Presets joined by '+': ascii, latin, latin-ext, cyrillic, " +
                "greek, hiragana, katakana, punctuation, none; or explicit ranges like U+4E00-U+4EFF. " +
                "A font-family may override this with its own '?charset=' argument."
    )
    @PropertyName("font_preload_charset")
    var fontPreloadCharset by property("latin+latin-ext+cyrillic+punctuation")

    @PropertyComment("Mods that be available inside scripting & compilation")
    @PropertyName("scripting_mods")
    var scriptingMods by list("hollowengine")
}

enum class EditMode {
    DISABLED, ENABLED, CHAT_ONLY
}

/** Requested screen pixels per column, depth samples and longest mesh distance field axis. */
enum class VolumeQuality(val tileSize: Int, val slices: Int, val fieldSize: Int) {
    OFF(0, 0, 0),
    FAST(12, 48, 24),
    NORMAL(8, 64, 40),
    DETAILED(6, 96, 64);

    companion object {
        val DEFAULT = NORMAL
    }
}

enum class ScreenReflectionQuality(val steps: Int, val roughnessLimit: Float) {
    OFF(0, 0f), LOW(12, 0.45f), MEDIUM(24, 0.65f), HIGH(48, 0.75f);

    companion object {
        val DEFAULT = MEDIUM
    }
}

/** Per-view limits. The scheduler completes all faces of a light before checking the time budget. */
enum class LocalShadowQuality(val maxResolution: Int, val atlasMiB: Int, budgetMs: Int) {
    OFF(0, 0, 0),
    FAST(256, 32, 1),
    NORMAL(512, 96, 2),
    DETAILED(1024, 192, 4);

    val budgetNanos = budgetMs * 1_000_000L
    val pixelBudget = 8 * maxResolution * maxResolution

    companion object {
        val DEFAULT = NORMAL
    }
}
