package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.*
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Assets
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

internal const val CutsceneIcon = Assets.HollowengineNarrative.Textures.Gui.Icons.CUTSCENE_ID
private const val CutsceneExtension = CutsceneStorage.DOT_EXTENSION

internal fun isCutscenePath(path: String): Boolean =
    path.endsWith(CutsceneExtension, ignoreCase = true) &&
        (path.startsWith("assets/", ignoreCase = true) || path.startsWith("resource://", ignoreCase = true))

internal val CutsceneFileType = HollowIdeFileType(
    id = "cutscene",
    priority = 280,
    pathMatcher = ::isCutscenePath,
    matcher = { path, _ -> isCutscenePath(path) },
    loader = { path, bytes ->
        if (bytes.isEmpty()) CutsceneSceneDocument(path, CutsceneTemplates.blank(), bytes)
        else CutsceneSceneDocument(path, CutsceneAsset(), byteArrayOf()).apply { reload(bytes) }
    },
    editor = ::CutsceneFileEditor,
    icon = CutsceneIcon,
    openBesideGame = true,
    onOpened = { if (!it.isPanelOpen(TimelineId)) it.openPanel(TimelineId) },
    tracksDocumentChanges = true,
)

internal fun createCutsceneItem(ide: HollowIdeContext): UiDropdownItem =
    UiDropdownItem(
        CutsceneLang.CREATE.lang,
        mark = UiMenuParts.icon(CutsceneIcon),
        children = CutsceneTemplate.entries.map { template ->
            UiDropdownItem(template.label) { createCutscene(ide, template) }
        },
    )

internal enum class CutsceneTemplate(private val key: String) {
    OVERLAY("overlay"), CAMERA("camera_scene"), TRANSITION("transition"), EXAMPLE("example");

    val label get() = "hollowengine.gui.ide.cutscene.$key".lang

    fun create(placement: CutscenePlacement): CutsceneAsset = when (this) {
        OVERLAY -> CutsceneTemplates.blank()
        EXAMPLE -> CutsceneTemplates.example()
        CAMERA, TRANSITION -> {
            val client = Minecraft.getInstance()
            val camera = client.gameRenderer.mainCamera
            val build = if (this == CAMERA) CutsceneTemplates::camera else CutsceneTemplates::transition
            if (client.level == null || !camera.isInitialized) build(Vec3f(0f, 1.62f, 0f), QuatF.IDENTITY)
            else {
                val point = camera.position
                val origin = placement.offset
                val q = camera.rotation()
                build(
                    Vec3f((point.x - origin.x).toFloat(), (point.y - origin.y).toFloat(), (point.z - origin.z).toFloat()),
                    QuatF(q.x, q.y, q.z, q.w),
                )
            }
        }
    }
}

internal fun createCutscene(
    ide: HollowIdeContext,
    template: CutsceneTemplate = CutsceneTemplate.OVERLAY,
    directory: String = CutsceneStorage.defaultDirectory(),
) {
    val placement = currentMapPlacement() ?: CutscenePlacement()
    ide.createFile(
        directory = directory,
        title = CutsceneLang.CREATE.lang,
        suggestedName = "cutscene",
        extension = CutsceneExtension,
    ) {
        val scene = template.create(placement)
        CutsceneStorage.encode(scene.copy(placement = placement))
    }
}

@Composable
private fun CutsceneFileEditor(file: HollowIdeOpenFile) {
    val embedded = file.document as CutsceneSceneDocument
    DisposableEffect(embedded) {
        val observation = embedded.observe()
        onDispose { observation.close() }
    }
    val error = embedded.error
    when {
        error != null -> CutscenePreviewMessage(CutsceneLang.LOAD_FAILED.lang(error))
        embedded.bindings.requiresSetup -> BindingPanel(embedded)
        else -> embedded.Editor(file)
    }
    if (error == null) BindingDialogs(embedded)
}

@Composable
private fun CutscenePreviewMessage(message: String) {
    Box(
        modifier = Modifier.size(100.percent, 100.percent).style(Assets.HollowengineNarrative.Ui.Styles.CUTSCENE_ID).inputTransparent(),
    ) {
        Text(
            message,
            tags = listOf("cutscene-preview-message"),
            modifier = Modifier.align(UiAlign.CENTER, UiAlign.CENTER)
        )
    }
}
