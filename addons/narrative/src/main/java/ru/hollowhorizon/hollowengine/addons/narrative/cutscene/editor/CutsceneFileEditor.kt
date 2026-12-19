package ru.hollowhorizon.hollowengine.addons.narrative.cutscene.editor

import androidx.compose.runtime.*
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.addons.narrative.cutscene.*
import ru.hollowhorizon.hollowengine.client.ui.ide.*
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.PublishTimeline
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineTarget
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.utils.lang

internal const val CutsceneIcon = "hollowengine-narrative:textures/gui/icons/cutscene.svg"
private const val CutsceneExtension = ".${CutsceneStorage.EXTENSION}"

private fun isCutscenePath(path: String): Boolean =
    path.startsWith("${CutsceneStorage.ROOT_READABLE_PATH}/", ignoreCase = true) && path.endsWith(
        CutsceneExtension,
        ignoreCase = true
    )

internal val CutsceneFileType = HollowIdeFileType(
    id = "cutscene",
    priority = 280,
    pathMatcher = ::isCutscenePath,
    matcher = { path, _ -> isCutscenePath(path) },
    loader = { path, bytes ->
        val asset = if (bytes.isEmpty()) CutsceneTemplates.blank() else runCatching { CutsceneStorage.read(bytes, path) }.getOrNull()
        if (asset is CutsceneAsset) CutsceneSceneDocument(path, asset, bytes)
        else CutsceneDocument(path, bytes)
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
    OVERLAY("overlay"), CAMERA("camera_scene"), EXAMPLE("example");

    val label get() = "hollowengine.gui.ide.cutscene.$key".lang

    fun create(placement: CutscenePlacement): CutsceneAsset = when (this) {
        OVERLAY -> CutsceneTemplates.blank()
        EXAMPLE -> CutsceneTemplates.example()
        CAMERA -> {
            val client = Minecraft.getInstance()
            val camera = client.gameRenderer.mainCamera
            if (client.level == null || !camera.isInitialized) CutsceneTemplates.camera()
            else {
                val point = camera.position
                val origin = placement.offset
                val q = camera.rotation()
                CutsceneTemplates.camera(
                    Vec3f((point.x - origin.x).toFloat(), (point.y - origin.y).toFloat(), (point.z - origin.z).toFloat()),
                    QuatF(q.x, q.y, q.z, q.w),
                )
            }
        }
    }
}

internal fun createCutscene(ide: HollowIdeContext, template: CutsceneTemplate = CutsceneTemplate.OVERLAY, directory: String = CutsceneStorage.ROOT_READABLE_PATH) {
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
    val embedded = file.document as? CutsceneSceneDocument
    if (embedded != null) {
        DisposableEffect(embedded) {
            val observation = embedded.observe()
            onDispose { observation.close() }
        }
        val error = embedded.error
        if (error == null) embedded.Editor(file) else CutscenePreviewMessage(CutsceneLang.LOAD_FAILED.lang(error))
        return
    }
    val document = file.document as CutsceneDocument
    val ide = LocalHollowIdeContext.current
    val session = document.session
    val error = document.error
    if (error != null) {
        CutscenePreviewMessage(CutsceneLang.LOAD_FAILED.lang(error))
        return
    }

    val active = ide?.activeFile.let { it == null || it === file }
    if (active) {
        PublishTimeline(file.id, document) {
            TimelineTarget(
                id = file.id,
                controller = session.timeline,
                refresh = session::invalidateUi,
                onCapture = session::captureFrame,
                inspector = { refresh -> CutsceneProperties(session, refresh) },
            )
        }
        CutsceneScene(file, ide, session)
    }

    CutsceneViewport(file, session, showGuides = active, inputActive = ide == null || ide.focusedFile === file)
}

@Composable
private fun CutsceneScene(file: HollowIdeOpenFile, ide: HollowIdeContext?, session: CutsceneEditorSession) {
    var selected by remember(file) { mutableStateOf<String?>(null) }
    PublishScene(file.id, selected) {
        SceneTarget(
            id = file.id,
            items = listOf(
                UiTreeItem(
                    CameraRig.CAMERA_ID,
                    CutsceneLang.CAMERA.lang,
                    0,
                    null,
                    CutsceneIcon,
                    selected = selected == CameraRig.CAMERA_ID
                ),
            ),
            onSelect = { selected = it },
            onToggle = {},
            menu = { id ->
                if (id == null && ide != null) listOf(createCutsceneItem(ide))
                else listOf(
                    UiDropdownItem(
                        CutsceneLang.INSERT_CAMERA_KEY.lang,
                        enabled = Minecraft.getInstance().level != null
                    ) {
                        session.captureCamera(session.timeline.currentTime, session.previewPose)
                    },
                )
            },
            history = session.timeline.history,
        )
    }
}
