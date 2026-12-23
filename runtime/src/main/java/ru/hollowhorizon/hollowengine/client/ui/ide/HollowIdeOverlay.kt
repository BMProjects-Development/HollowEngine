package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.delay
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ChatScreen
import net.minecraft.resources.ResourceLocation
import org.lwjgl.glfw.GLFW
import org.lwjgl.opengl.GL11
import org.lwjgl.opengl.GL30
import ru.hollowhorizon.hollowengine.client.history.UndoKeys
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.docking.*
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeImageEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeMediaFile
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationEditorPanel
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animator.HollowIdeAnimatorEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.files.shadergraph.ShaderGraphEditor
import ru.hollowhorizon.hollowengine.client.ui.ide.files.sounds.AudioFilePanel
import ru.hollowhorizon.hollowengine.client.ui.ide.history.HistoryDock
import ru.hollowhorizon.hollowengine.client.ui.ide.history.IdeHistories
import ru.hollowhorizon.hollowengine.client.ui.ide.panels.*
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.*
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectEditorStatus
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectPanelController
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectSourceDropdown
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectTokenDialog
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectWorkspace
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.TimelineDock
import ru.hollowhorizon.hollowengine.client.ui.inspector.AssetPickerDialog
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorAssetRequest
import ru.hollowhorizon.hollowengine.client.ui.inspector.LocalInspectorHost
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.ui.style.modal
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.render.MinecraftUiRenderer
import ru.hollowhorizon.hollowengine.client.ui.render.UiRenderTarget
import ru.hollowhorizon.hollowengine.client.ui.style.UiImageFit
import ru.hollowhorizon.hollowengine.client.ui.style.parseColor
import ru.hollowhorizon.hollowengine.client.ui.widgets.*
import ru.hollowhorizon.hollowengine.client.utils.IconHelper
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.config.EditMode
import ru.hollowhorizon.hollowengine.common.config.HollowEngineConfig
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.events.SubscribeEvent
import ru.hollowhorizon.hollowengine.common.events.client.render.RenderTickEvent
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.scripting.ide.*
import ru.hollowhorizon.hollowengine.common.scripting.ide.ui.hssColorLiteralText
import ru.hollowhorizon.hollowengine.common.scripting.source.SandboxScriptSource
import ru.hollowhorizon.hollowengine.common.utils.DesktopUtil
import ru.hollowhorizon.hollowengine.common.utils.isProduction
import ru.hollowhorizon.hollowengine.common.utils.nbt.TagModuleRevision
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds

/** A file dragged out of the project tree; anything that accepts drops can look for this payload. */
data class HollowIdeFileDrag(val path: String, val isDirectory: Boolean = false)

/**
 * How a project path is written inside a script: `assets/<namespace>/...` and `data/<namespace>/...` are
 * resource locations, everything else stays the path it already was.
 */
internal fun projectPathReference(path: String): String {
    val segments = path.split('/')
    if (segments.size < 3) return path
    if (segments[0] != "assets" && segments[0] != "data") return path
    return "${segments[1]}:${segments.drop(2).joinToString("/")}"
}

internal const val ProjectTreeId = "ide-project-tree"
internal const val AssetManagerId = "ide-asset-manager"

internal const val ProjectFilterInputId = "ide-project-filter"
internal const val ConsoleId = "ide-console"
const val TimelineId = "ide-cutscene-timeline"
internal const val SceneId = "ide-scene"
internal const val InspectorId = "ide-inspector"
internal const val GameViewportId = "ide-game-viewport"
internal const val GameViewportNodeId = "game-viewport"
internal const val HistoryId = "ide-history"

private const val LayoutSaveDelayMillis = 600L

internal const val UiProfilerId = "ide-ui-profiler"
internal const val LogoIcon = "hollowengine:textures/gui/logo/logo.svg"
internal const val ProjectIcon = "hollowengine:textures/gui/icons/folder.svg"
internal const val AssetManagerIcon = "hollowengine:textures/gui/icons/folder_assets.svg"
internal const val ConsoleIcon = "hollowengine:textures/gui/icons/console.svg"
internal const val SearchIcon = "hollowengine:textures/gui/icons/search.svg"
internal const val CutsceneIcon = "hollowengine:textures/gui/icons/film.svg"
internal const val OptionsIcon = "hollowengine:textures/gui/icons/options.svg"

@ClientOnly
object HollowIdeOverlay {
    var useHollowUiOverlay: Boolean = true

    private val fileTypes = HollowIdeFileTypeRegistry().apply {
        registerBuiltinFileTypes(
            modelEditor = { file ->
                if (file.isRemote) Text("hollowengine.gui.ide.remote.model_preview_unavailable".lang)
                else ModelEditorPanel(file.projectPath)
            },
            imageEditor = { file -> HollowIdeImageEditor(file, file::save) },
            videoEditor = { file ->
                HollowIdeMediaFile(file) { path ->
                    Video(source = path, fit = UiImageFit.CONTAIN, modifier = Modifier.size(100.percent, 100.percent))
                }
            },
            audioEditor = { file -> HollowIdeMediaFile(file) { AudioFilePanel(it) } },
            animatorEditor = { file -> HollowIdeAnimatorEditor(file) },
            animationEditor = { file -> AnimationEditorPanel(file) },
            shaderGraphEditor = { file -> ShaderGraphEditor(file) },
            textEditor = { file -> FileEditor(file) },
        )
        registerAssetFileTypes(
            imageEditor = { file -> HollowIdeImageEditor(file, file::save) },
            textEditor = { file -> FileEditor(file) },
            jsonModelEditor = { file -> VanillaModelEditorPanel(file.path) },
            audioEditor = { file -> AudioFilePanel(file.path) },
        )
    }
    private val previews = HollowIdePreviewRegistry().apply { registerBuiltinPreviews() }
    private val model = HollowIdeModel(fileTypes)
    private val assetManagerState = AssetManagerState()
    private val dock = DockingState()
    private val surface = HollowUiSurface()
    private var mainSurfaceWindow: Long? = null
    private val renderer = MinecraftUiRenderer()
    private val pipeline = PipelinedUiFrameBuilder()
    private val closeFiles = HollowIdeCloseFiles(model, dock)
    private val doubleShift = DoubleShiftGesture()
    private val navigationMouseButtons = mutableSetOf<Int>()
    private val detachedWindows = HollowIdeDetachedWindows(
        dock = dock,
        beforeInput = pipeline::await,
        beforeClose = { tabs -> closeFiles.confirm(tabs.map(DockItem::id)) },
        onFocus = {
            doubleShift.reset()
            gameCaptureRequested = false
            surface.runtime.unfocus()
        },
        onUnhandledKey = ::historyKey,
        onSearchEverywhere = ::openSearchEverywhere,
        onNavigationMouse = ::handleNavigationMouse,
        onNavigationKey = ::handleNavigationKey,
        cancelInteraction = ::cancelDocumentInteraction,
        onFailure = { HollowNotifications.error(it) },
        mainRuntime = surface.runtime,
        revealMainDock = {
            if (isVisible()) {
                collapsed = false
                true
            } else {
                false
            }
        },
        content = { id, window -> DetachedContent(id, window) },
    )

    private const val PIPELINE_FRAMES = true
    private var initialized = false
    private var activeButton: Int? = null
    private var collapsed by mutableStateOf(true)
    private var hideToolbarConfirmationVisible by mutableStateOf(false)
    private var keymapVisible by mutableStateOf(false)
    private val projectFilter = UiTreeFilterState(ProjectFilterInputId)
    private var openDropdown by mutableStateOf<String?>(null)
    private val project = HollowIdeProjectController(
        model = model,
        focusProjectTree = ::focusProjectTree,
        shortcutsActive = {
            dock.focusedItemId == ProjectTreeId && activeRuntime().focusedKey != ProjectFilterInputId && !packaging.hasOpenDialog
        },
        closeDockItem = { dock.close(it) },
        openFile = { openFileDockItem(it) },
        pointerX = { activeRuntime().mouseX },
        pointerY = { activeRuntime().mouseY },
    )
    private val remoteProject = RemoteProjectWorkspace(
        model, ::openFileDockItem,
        tabChanged = { dock.updateItem(it.dockItem()) },
        analysisChanged = { editorAnalysisRevision++ },
    )
    private val previewDocuments = HollowIdePreviewDocuments(model, remoteProject, ::openFileDockItem) { file, next, label, mergeKey ->
        applyEditorText(file, next, editorState(file).caret, label, mergeKey)
    }
    private val remotePanel = RemoteProjectPanelController(remoteProject, ::focusProjectTree) {
        activeRuntime().let { it.mouseX to it.mouseY }
    }
    private val packaging = HollowIdeProjectPackaging(model)
    private val console = HollowIdeConsole()

    private var activeEditorPath by mutableStateOf<String?>(null)
    private var editorAnalysisRevision by mutableStateOf(0)
    private val editorSessions = mutableMapOf<String, HollowIdeEditorSession>()
    private val editorStates = mutableMapOf<String, TextFieldState>()
    private val restoredDecompiledDocuments = linkedMapOf<String, HollowIdeOpenFile>()
    private val navigationHistory = IdeNavigationHistory()
    private var navigationRequest = 0L
    private var replayingNavigation = false
    private val histories = IdeHistories(model) { file -> editorStates[file.path]?.history }
    private val fileViews = mutableMapOf<String, HollowIdeFileView>()
    private var fileContextMenu by mutableStateOf<FileContextMenu?>(null)
    private var gutterNavigation by mutableStateOf<GutterNavigationMenu?>(null)

    private data class GutterNavigationMenu(val file: HollowIdeOpenFile, val targets: List<GutterNavigationTarget>)
    private val dragAndDrop = UiDragAndDropState()
    private val refreshFilesRequested = AtomicBoolean()
    private val externalFiles = HollowIdeExternalFiles(
        onFocusGained = { refreshFilesRequested.set(true) },
        onMove = { files, x, y -> updateExternalDrag(files, x, y) },
        onLeave = {
            pipeline.await()
            if (dragAndDrop.item?.payload is HollowIdeExternalFileDrag) finishFileDrag()
        },
        onDrop = { files, x, y ->
            try {
                updateExternalDrag(files, x, y) && dragAndDrop.drop()
            } finally {
                finishFileDrag()
            }
        },
        onFocusLost = {
            doubleShift.reset()
            if (dragAndDrop.item?.externalFiles?.isNotEmpty() == true) {
                pipeline.await()
                exportFileDrag()
            }
        },
    )
    private val findStates = mutableStateMapOf<String, HollowIdeFindState>()
    private val search = HollowIdeSearchController()
    private val codeRename = HollowIdeCodeRename(
        model = model,
        sessionOf = ::editorSession,
        editorOf = editorStates::get,
        changed = { dock.updateItem(it.dockItem()) },
    )
    private var colorPicker by mutableStateOf<EditorColorPicker?>(null)
    private val ideContext = object : HollowIdeContext {
        override val focusedFile: HollowIdeOpenFile? get() = this@HollowIdeOverlay.focusedFile()
        override val activeFile: HollowIdeOpenFile?
            get() = focusedFile ?: lastFocusedFilePath?.let { model.files[it] }?.takeIf { dock.contains(it.id) }

        override fun openFile(path: String): Boolean = openPath(path)

        override fun createFile(
            directory: String,
            title: String,
            suggestedName: String,
            extension: String,
            content: (String) -> ByteArray,
        ) {
            require(extension.startsWith('.'))
            project.openCreateFileDialog(directory, IdeFileCreation(title, suggestedName, extension, content))
        }

        override fun openPanel(id: String): Boolean {
            val window = toolWindow(id) ?: return false
            collapsed = false
            dock.openToolWindow(window, model)
            return true
        }

        override fun closePanel(id: String): Boolean = dock.close(id)

        override fun isPanelOpen(id: String): Boolean = dock.contains(id)

        override fun saveAll(): Int = model.saveAll()

        override fun refreshProject() = model.tree.refresh()

        override fun setStatus(message: String) {
            if (message.isNotBlank()) HollowNotifications.info(message)
        }
    }

    private var lastFocusedFilePath by mutableStateOf<String?>(null)
    private val contributions = HollowIdeContributions(
        fileTypes,
        model,
        dock,
        ideContext,
        onLanguagesChanged = {
            editorSessions.values.forEach(HollowIdeEditorSession::close)
            editorSessions.clear()
            editorAnalysisRevision++
        },
        onPreviewsChanged = {
            fileViews.values.forEach(HollowIdeFileView::close)
            fileViews.clear()
        },
    )

    private fun editorState(file: HollowIdeOpenFile): TextFieldState = editorStates.getOrPut(file.path) {
        TextFieldState(
            initialText = file.text,
            multiline = true,
            pasteTransformer = KotlinStringPasteTransformer.takeIf { (file.remoteLanguagePath ?: file.path).isKotlinSource() },
        ).also { state ->
            // An undo made away from the text editor, from a preview or the history window, still reaches the file.
            state.onHistoryRestored = { text ->
                model.updateText(file.path, text)
                model.files[file.path]?.let { dock.updateItem(it.dockItem()) }
            }
        }
    }

    private fun editorSession(path: String): HollowIdeEditorSession {
        val file = model.files[path]
        val languagePath = file?.remoteLanguagePath ?: path
        editorSessions[path]?.let { previous ->
            if (previous.path == languagePath) return previous
            previous.close()
        }
        return HollowIdeEditorSession(languagePath, project = file?.analysisProject) {
            editorAnalysisRevision++
        }.also { editorSessions[path] = it }
    }

    private var lastMouseX = 0f
    private var lastMouseY = 0f

    private var gameCaptureRequested = false

    private var gestureOwner: PointerOwner? = null
    private var buttonsDown = 0

    private var pointerFollowsGame = false
    private var blockedMouseGrab = false
    private var cursorWasGrabbed = false

    init {
        initialize()
    }

    /** Registers a new IDE file type. IDs must be unique; higher priorities are matched first. */
    fun registerFileType(type: HollowIdeFileType) {
        fileTypes.register(type)
    }

    fun isVisible(): Boolean = useHollowUiOverlay && isAvailable()

    fun isExpanded(): Boolean = isVisible() && !collapsed

    private var probePointer: UiPointer? = null

    /** Main window only. The caller must finish reading the tree before yielding the render thread. */
    internal fun probeRuntime(): HollowUiRuntime {
        check(isVisible() && !isGameCaptured) { "The IDE must be visible and the game must not own the pointer" }
        check(activeButton == null) { "The IDE is handling a mouse gesture" }
        pipeline.await()
        return surface.runtime
    }

    internal fun setProbePointer(pointer: UiPointer?) {
        probePointer = pointer
    }

    fun collapse() {
        doubleShift.reset()
        collapsed = true
        openDropdown = null
    }

    internal fun showsEditorSurfaces(): Boolean =
        expanded || (detachedWindows.active && useHollowUiOverlay && HollowEngineConfig.editMode != EditMode.DISABLED)

    fun hasFocusedInput(): Boolean = isVisible() && surface.runtime.isAnyFocused

    fun closeFile(file: HollowIdeOpenFile) {
        if (model.files[file.path] === file) closeFiles.close(listOf(file.id))
    }

    fun openPath(path: String, onOpen: (HollowIdeOpenFile) -> Unit): Boolean {
        val result = model.openFile(path)
        if (result !is HollowIdeOpenResult.File) return false
        onOpen(result.file)
        collapsed = false
        openFileDockItem(result.file)
        return true
    }

    fun openPath(path: String): Boolean = openPath(path) {}

    /** Opens [path], starting it from [initial] when there is no such file yet. */
    fun openOrCreate(path: String, initial: () -> ByteArray): Boolean =
        model.createIfMissing(path, initial()) && openPath(path)

    /** Refreshes the IDE project tree (e.g. after companion `.hemeta` files are created on disk). */
    fun refreshProject() = model.tree.refresh()

    internal fun localProjectFiles() = model.files.values.filter { !it.virtual && !it.isRemote }

    internal fun activeProjectPath(): String? = ideContext.activeFile?.projectPath

    internal fun reloadOpenFile(path: String) {
        val opened = model.files.values.firstOrNull { !it.virtual && it.projectPath == path } ?: return
        val diskFile = DirectoryManager.HOLLOW_ENGINE.resolve(path)
        if (!diskFile.toFile().isFile) return
        runCatching { diskFile.toFile().readBytes() }.onSuccess { bytes ->
            opened.refresh(bytes)
        }
    }

    internal fun openVirtualAsset(virtualPath: String, typeId: String, bytes: ByteArray): Boolean {
        val result = model.openVirtual(virtualPath, typeId, bytes)
        if (result !is HollowIdeOpenResult.File) return false
        collapsed = false
        openFileDockItem(result.file)
        return true
    }

    internal fun openResourceAsset(location: ResourceLocation): Boolean {
        val manager = Minecraft.getInstance()?.resourceManager ?: return false
        val resource = manager.getResource(location).orElse(null) ?: return false
        val bytes = runCatching { resource.open().use { it.readAllBytes() } }.getOrNull() ?: return false
        val typeId = fileTypes.find(location.path, bytes)
            ?.takeIf { EditorAssetRegistry.supportsVirtualResourceOpen(location.path) }
            ?.id
            ?: assetFileTypeId(AssetResourceScope.CLIENT, location.path, bytes)
            ?: return false
        val virtualPath = "resource://client/assets/${location.namespace}/${location.path}"
        return openVirtualAsset(virtualPath, typeId, bytes)
    }

    /** While Windows owns the gesture the IDE must not act on the input it keeps receiving. */
    private val nativeFileDragActive: Boolean
        get() = WindowsFileDragSource.active || externalFiles.active

    /** The editor is on screen with its panels, not folded away into the gear button. */
    internal val expanded: Boolean
        get() = isVisible() && !collapsed

    private enum class PointerOwner { EDITOR, GAME }

    val isGameViewportActive: Boolean
        get() = expanded && dock.focusedItemId == GameViewportId && HollowIdeGameViewport.isEmbedded()

    val isGameCaptured: Boolean
        get() = isGameViewportActive && gameCaptureRequested && Minecraft.getInstance().screen == null

    /** Vanilla may hide the cursor while the editor is away, or while the game panel is driving. */
    fun allowMouseGrab(): Boolean {
        val allowed = !expanded || isGameCaptured
        if (!allowed) blockedMouseGrab = true
        return allowed
    }

    private fun viewportFraction(point: HollowIdeOverlayPoint, clamp: Boolean = false): HollowIdeOverlayPoint? {
        if (!expanded) return null
        val image = HollowIdeGameViewport.imageRect() ?: return null
        if (image.width <= 0f || image.height <= 0f) return null
        val fractionX = (point.x - image.x) / image.width
        val fractionY = (point.y - image.y) / image.height
        if (clamp) return HollowIdeOverlayPoint(fractionX.coerceIn(0f, 1f), fractionY.coerceIn(0f, 1f))
        if (fractionX !in 0f..1f || fractionY !in 0f..1f) return null
        return HollowIdeOverlayPoint(fractionX, fractionY)
    }

    private fun gamePanelHit(point: HollowIdeOverlayPoint): Boolean {
        var node = surface.runtime.lastFrame?.hitTest(point.x, point.y)?.node ?: return false
        while (true) {
            if (node.id == GameViewportNodeId) return true
            node = node.layoutState.parentNode ?: return false
        }
    }

    private fun pointerOwnerAt(point: HollowIdeOverlayPoint): PointerOwner = when {
        isGameCaptured -> PointerOwner.GAME
        viewportFraction(point) != null && gamePanelHit(point) -> PointerOwner.GAME
        else -> PointerOwner.EDITOR
    }

    private fun pointerOwner(point: HollowIdeOverlayPoint): PointerOwner = gestureOwner ?: pointerOwnerAt(point)

    private fun beginGesture(owner: PointerOwner): PointerOwner {
        if (buttonsDown == 0) gestureOwner = owner
        buttonsDown++
        return gestureOwner ?: owner
    }

    private fun endGesture(fallback: PointerOwner): PointerOwner {
        val owner = gestureOwner ?: fallback
        buttonsDown = (buttonsDown - 1).coerceAtLeast(0)
        return owner
    }

    private fun settleGesture() {
        if (buttonsDown == 0) gestureOwner = null
    }

    private fun dropAbandonedGesture() {
        if (buttonsDown == 0) return
        val window = Minecraft.getInstance().window.window
        val held = (GLFW.GLFW_MOUSE_BUTTON_1..GLFW.GLFW_MOUSE_BUTTON_3).any { button ->
            GLFW.glfwGetMouseButton(window, button) == GLFW.GLFW_PRESS
        }
        if (!held) forgetGesture()
    }

    private fun forgetGesture() {
        gestureOwner = null
        buttonsDown = 0
    }

    fun holdsPointer(): Boolean {
        if (!isVisible() || isGameCaptured) return false
        if (pointerOwner(HollowIdeOverlayPoint(lastMouseX, lastMouseY)) == PointerOwner.GAME) return false
        return surface.runtime.lastFrame?.hitsVisible(lastMouseX, lastMouseY) ?: false
    }

    internal fun worldPointer(x: Float, y: Float): HollowIdeOverlayPoint? {
        if (!expanded) return HollowIdeOverlayPoint(x, y)
        val point = hollowIdeOverlayPoint(x, y)
        if (pointerOwner(point) == PointerOwner.EDITOR) return null
        val target = Minecraft.getInstance().mainRenderTarget ?: return null
        val fraction =
            viewportFraction(point, clamp = gestureOwner == PointerOwner.GAME) ?: return HollowIdeOverlayPoint(x, y)
        return HollowIdeOverlayPoint(fraction.x * target.width, fraction.y * target.height)
    }

    internal fun gameWindowPointer(x: Float, y: Float): HollowIdeOverlayPoint? {
        if (!expanded || isGameCaptured) return null
        val point = hollowIdeOverlayPoint(x, y)
        val fraction = viewportFraction(point, clamp = gestureOwner == PointerOwner.GAME) ?: return null
        val window = Minecraft.getInstance().window
        return HollowIdeOverlayPoint(fraction.x * window.screenWidth, fraction.y * window.screenHeight)
    }


    fun handleMouseMove(x: Float, y: Float): Boolean {
        if (nativeFileDragActive) return true
        if (!isVisible()) return false
        if (isGameCaptured) return false
        pipeline.await()
        val point = HollowIdePointerWrap.wrap(hollowIdeOverlayPoint(x, y))
        val deltaX = point.x - lastMouseX
        val deltaY = point.y - lastMouseY
        lastMouseX = point.x
        lastMouseY = point.y
        dropAbandonedGesture()
        settleGesture()
        if (pointerOwner(point) == PointerOwner.GAME) {
            routePointerToGame(true)
            return false
        }
        routePointerToGame(false)
        val button = activeButton ?: return expanded
        val handled = surface.runtime.mouseDragged(point.x, point.y, button, deltaX, deltaY, currentUiKeyModifiers())
        if (point.x < 0f || point.y < 0f || point.x >= HollowIdeScale.scaledWidth() || point.y >= HollowIdeScale.scaledHeight()) {
            exportFileDrag()
        }
        return handled || expanded
    }

    fun handleMouseButton(x: Float, y: Float, button: Int, action: Int): Boolean {
        if (action == GLFW.GLFW_RELEASE && navigationMouseButtons.remove(button)) return true
        if (action == GLFW.GLFW_PRESS) doubleShift.reset()
        if (nativeFileDragActive) return true
        if (!isVisible()) return false
        pipeline.await()
        if (action == GLFW.GLFW_PRESS && expanded &&
            handleNavigationMouse(button, currentUiKeyModifiers())
        ) {
            navigationMouseButtons += button
            return true
        }
        val point = HollowIdePointerWrap.wrap(hollowIdeOverlayPoint(x, y))

        settleGesture()
        return when (action) {
            GLFW.GLFW_PRESS -> when (beginGesture(pointerOwnerAt(point))) {
                PointerOwner.GAME -> {
                    focusGamePanel()
                    false
                }

                PointerOwner.EDITOR -> {
                    gameCaptureRequested = false
                    focusDockContentAt(point.x, point.y)
                    val handled = surface.runtime.mouseClicked(point.x, point.y, button, currentUiKeyModifiers())
                    if (handled) activeButton = button
                    handled || expanded
                }
            }

            GLFW.GLFW_RELEASE -> {
                val draggedWindow = dock.draggedWindowId
                val detach =
                    button == GLFW.GLFW_MOUSE_BUTTON_LEFT && activeButton == button && draggedWindow != null && detachedWindows.dropFromMain(
                        draggedWindow
                    )
                activeButton = null
                if (detach) {
                    surface.runtime.cancelPointerInput()
                    dock.finishDraggingWindow()
                    endGesture(PointerOwner.EDITOR)
                    settleGesture()
                    return true
                }
                when (endGesture(pointerOwnerAt(point))) {
                    PointerOwner.GAME -> false
                    PointerOwner.EDITOR -> surface.runtime.mouseReleased(
                        point.x, point.y, button, currentUiKeyModifiers()
                    ) || expanded
                }
            }

            else -> false
        }
    }

    private fun focusGamePanel() {
        if (!HollowIdeGameViewport.isEmbedded()) return
        gameCaptureRequested = true
        if (dock.focusedItemId == GameViewportId) return
        dock.focus(GameViewportId)
        surface.runtime.unfocus()
    }

    fun handleMouseScroll(x: Float, y: Float, scrollX: Double, scrollY: Double): Boolean {
        doubleShift.reset()
        if (nativeFileDragActive) return true
        if (!isVisible()) return false
        if (isGameCaptured) return false
        pipeline.await()
        val point = hollowIdeOverlayPoint(x, y)
        if (pointerOwner(point) == PointerOwner.GAME) return false
        return surface.runtime.mouseScrolled(
            point.x,
            point.y,
            scrollX.toFloat(),
            scrollY.toFloat(),
            currentUiKeyModifiers(),
        ) || expanded
    }

    private fun cancelDocumentInteraction() = ideContext.activeFile?.document?.cancelInteraction() == true

    fun handleKey(key: Int, scanCode: Int, action: Int, modifiers: Int): Boolean {
        if (nativeFileDragActive || !expanded) {
            doubleShift.reset()
            return nativeFileDragActive
        }
        if (action == GLFW.GLFW_PRESS && handleNavigationKey(key, modifiers)) return true
        if (key == GLFW.GLFW_KEY_ESCAPE && action == GLFW.GLFW_PRESS) {
            pipeline.await()
            if (cancelDocumentInteraction()) return true
        }
        if (isGameViewportActive) {
            doubleShift.reset()
            if (key == GLFW.GLFW_KEY_ESCAPE && action == GLFW.GLFW_PRESS) {
                pipeline.await()
                if (surface.runtime.keyPressed(key, scanCode, modifiers, repeat = false)) return true
            }
            return false
        }
        if (doubleShift.key(key, action, modifiers)) {
            pipeline.await()
            openSearchEverywhere()
            return true
        }
        if (action == GLFW.GLFW_PRESS || action == GLFW.GLFW_REPEAT) {
            pipeline.await()
            val taken = surface.runtime.keyPressed(key, scanCode, modifiers, repeat = action == GLFW.GLFW_REPEAT)
            if (!taken && action == GLFW.GLFW_PRESS) historyKey(key, modifiers)
        }
        return true
    }

    /**
     * A key nothing in the editor took. Undo and redo go to the history of the focused window, or of the one
     * focused before, wherever the focus was left: on the inspector, a toolbar, or nowhere.
     */
    private fun historyKey(key: Int, modifiers: Int) {
        if (UndoKeys.direction(key, modifiers) == null) return
        histories.follow(dock.focusedItemId)
        UndoKeys.handle(histories.resolve(dock.focusedItemId)?.history, key, modifiers)
    }

    fun handleChar(codePoint: Int, modifiers: Int): Boolean {
        if (nativeFileDragActive) return true
        if (!expanded) return false
        if (isGameViewportActive) return false
        pipeline.await()
        surface.runtime.charTyped(codePoint.toChar(), modifiers)
        return true
    }

    private fun routePointerToGame(routed: Boolean) {
        if (routed == pointerFollowsGame) return
        pointerFollowsGame = routed
        if (routed) Minecraft.getInstance().mouseHandler.setIgnoreFirstMove()
    }

    private fun exportFileDrag() {
        val files = dragAndDrop.item?.externalFiles.orEmpty()
        if (files.isEmpty()) return
        if (activeButton == null) return
        if (WindowsFileDragSource.request(files, ::finishFileDrag)) finishFileDrag()
    }

    private fun finishFileDrag() {
        activeButton = null
        dragAndDrop.cancel()
        surface.runtime.cancelPointerInput()
    }

    private fun updateExternalDrag(files: List<File>, x: Float, y: Float): Boolean {
        if (!isVisible() || collapsed) return false
        pipeline.await()
        lastMouseX = x
        lastMouseY = y
        val current = dragAndDrop.item?.payload as? HollowIdeExternalFileDrag
        if (current?.files != files) {
            dragAndDrop.begin(UiDragItem(HollowIdeExternalFileDrag(files)), x, y)
        } else dragAndDrop.move(x, y)
        return dragAndDrop.canDrop
    }

    private fun focusDockContentAt(x: Float, y: Float) {
        var node = surface.runtime.lastFrame?.hitTest(x, y)?.node ?: return
        while (true) {
            val id = node.id
            if (id != null && id.endsWith("-content") && dock.focusContent(id)) return
            node = node.layoutState.parentNode ?: return
        }
    }

    private fun syncMouseGrab(minecraft: Minecraft) {
        val mouse = minecraft.mouseHandler
        if (cursorWasGrabbed != mouse.isMouseGrabbed) {
            cursorWasGrabbed = mouse.isMouseGrabbed
            forgetGesture()
            routePointerToGame(false)
            if (!mouse.isMouseGrabbed) {
                lastMouseX = HollowIdeScale.scaledWidth() * 0.5f
                lastMouseY = HollowIdeScale.scaledHeight() * 0.5f
            }
        }
        if (expanded) {
            if (isGameCaptured) {
                if (!mouse.isMouseGrabbed) mouse.grabMouse()
            } else if (mouse.isMouseGrabbed) {
                mouse.releaseMouse()
            }
            return
        }
        if (!blockedMouseGrab) return
        blockedMouseGrab = false
        if (!mouse.isMouseGrabbed && minecraft.screen == null && minecraft.level != null) mouse.grabMouse()
    }

    @SubscribeEvent
    fun render(event: RenderTickEvent.Blit) {
        val windowHandle = event.minecraft.window.window
        syncMouseGrab(event.minecraft)
        if (closeFiles.needsUpdate) {
            pipeline.await()
            closeFiles.tick()
        }
        if (WindowsFileDragSource.active) {
            pipeline.await()
            WindowsFileDragSource.runPending(windowHandle)
        }
        externalFiles.update(windowHandle, isVisible() && !collapsed)
        if (detachedWindows.active) {
            pipeline.await()
            if (!useHollowUiOverlay || HollowEngineConfig.editMode == EditMode.DISABLED) {
                detachedWindows.close()
                pipeline.reset()
            } else if (detachedWindows.prepare()) {
                pipeline.reset()
            }
        }
        val renderMain = isVisible()
        if (!renderMain && !detachedWindows.active) {
            Snapshot.sendApplyNotifications()
            return
        }
        if (!externalFiles.active && refreshFilesRequested.getAndSet(false)) {
            pipeline.await()
            model.refreshExternalFiles()
        }
        AssetManagerLifecycle.observe(event.minecraft)
        if (renderMain) renderOverlay(currentBlitTarget(), windowHandle)
        detachedWindows.render()
        if (renderMain && PIPELINE_FRAMES) scheduleOverlayFrame()
    }

    internal fun closeDetachedWindows() {
        if (!detachedWindows.active) return
        pipeline.await()
        detachedWindows.close()
    }

    internal fun flushDocumentAutosaves() {
        pipeline.await()
        model.flushDocumentAutosaves()
    }

    private fun initialize() {
        if (initialized) return
        initialized = true
        dock.onTabContextMenu = ::openFileContextMenu
        dock.canCloseItem = { id -> !dock.contains(id) || closeFiles.confirm(listOf(id)) }
        dock.onItemClosed = { id ->
            fileDockItemPath(id)?.let(model.files::get)?.takeIf { it.analysisProject != null }?.let(model::removeFile)
        }
        dock.canDetachItem = { item -> toolWindow(item.id)?.detachable != false }
        dock.onDetachItem = detachedWindows::detach
        dock.onDetachedFocus = detachedWindows::requestFocus
        model.onFileRemoved = ::forgetFile
        registerBuiltinProjectActions()
        contributions.start()
        restoreLayout()
        dock.onFocusChanged = { previous, _ ->
            if (!replayingNavigation && previous != null) navigationPoint(previous)?.let(::recordNavigation)
        }
        surface.pointerWrap = HollowIdePointerWrap
        TagModuleRevision.observe(::rereadFilesSoon)
    }

    @Volatile
    private var rereadPending = false

    /** Reads the open files again once the kinds they are stored as have changed. */
    private fun rereadFilesSoon() {
        if (rereadPending) return
        rereadPending = true
        Minecraft.getInstance().execute {
            rereadPending = false
            model.rereadUnchangedFiles()
        }
    }

    private fun restoreLayout() {
        val stored = HollowIdeLayoutStore.load()
        if (stored != null && dock.restore(stored, ::restoreDockItem)) return
        applyDefaultLayout()
    }

    private fun toolWindow(id: String): HollowIdeToolWindow? =
        HollowIdeToolWindows.byId(id) ?: contributions.toolWindow(id)

    private fun restoreDockItem(itemId: String): DockItem? {
        toolWindow(itemId)?.let { return it.dockItem() }
        val path = fileDockItemPath(itemId) ?: return null
        if (SourceDocumentPath.parse(path) is SourceDocumentPath.Decompiled) return restoreDecompiledDocument(path)
        val opened = model.openFile(path) as? HollowIdeOpenResult.File ?: return null
        return opened.file.dockItem()
    }

    /** The tab comes back at once; its text follows when the class has been decompiled again. */
    private fun restoreDecompiledDocument(path: String): DockItem {
        val file = model.openReadOnly(path, "")
        restoredDecompiledDocuments[path] = file
        return file.dockItem()
    }

    /** Layout decoding runs during mod registration, before the client dispatcher exists. */
    internal fun loadRestoredDocuments() {
        if (restoredDecompiledDocuments.isEmpty()) return
        val restored = restoredDecompiledDocuments.values.toList()
        restoredDecompiledDocuments.clear()
        for (file in restored) {
            if (model.files[file.path] !== file) continue
            editorSession(file.path).loadDocument { text ->
                if (model.files[file.path] !== file) return@loadDocument
                if (text != null) model.openReadOnly(file.path, text) else model.removeFile(file)
            }
        }
    }

    private fun applyDefaultLayout() {
        val project = dock.newStack(listOf(HollowIdeToolWindows.Project.dockItem())) ?: return
        val viewport = dock.newStack(listOf(HollowIdeToolWindows.GameViewport.dockItem())) ?: return
        val console = dock.newStack(listOf(HollowIdeToolWindows.Console.dockItem())) ?: return
        val inspector = dock.newStack(listOf(HollowIdeToolWindows.Inspector.dockItem())) ?: return
        val center = dock.newSplit(DockOrientation.VERTICAL, viewport, console, fraction = 0.62f)
        val withInspector = dock.newSplit(DockOrientation.HORIZONTAL, center, inspector, fraction = 0.78f)
        dock.applyLayout(
            root = dock.newSplit(DockOrientation.HORIZONTAL, project, withInspector, fraction = 0.2f),
            focused = ProjectTreeId,
        )
    }

    private fun insertFileReference(
        file: HollowIdeOpenFile,
        editor: TextFieldState,
        droppedPath: String,
        x: Float,
        y: Float,
    ): Boolean {
        if (file.readOnly) return false
        val offset = editor.offsetAtPoint?.invoke(x, y) ?: editor.caret
        val reference = projectPathReference(droppedPath)
        val text = editor.text
        val at = offset.coerceIn(0, text.length)
        val changed = editor.applyEdit(
            text.substring(0, at) + reference + text.substring(at),
            listOf(UiTextCaret(at + reference.length)),
        )
        if (changed) {
            model.updateText(file.path, editor.text)
            dock.updateItem(file.dockItem())
            HollowNotifications.success(EditorLang.INSERTED.lang(reference))
        }
        surface.runtime.focus("editor-${file.id}")
        return changed
    }

    private fun forgetFile(path: String) {
        val id = fileDockItemId(path)
        dock.closeConfirmed(id)
        editorSessions.remove(path)?.close()
        editorStates.remove(path)
        fileViews.remove(path)?.close()
        if (activeEditorPath == path) activeEditorPath = null
        findStates.remove(path)
        if (colorPicker?.path == path) colorPicker = null
        if (fileContextMenu?.path == path) fileContextMenu = null
    }

    /** Right-click on a tab: builds the menu the file's type declares for it. */
    private fun openFileContextMenu(item: DockItem, event: UiEvent) {
        val file = model.files.values.firstOrNull { it.id == item.id }
        if (file == null) {
            fileContextMenu = null
            return
        }
        val context = fileActionContext(file)
        fileContextMenu = FileContextMenu(
            path = file.path,
            x = event.x,
            y = event.y,
            actions = fileContextMenuActions(context).map { action ->
                FileContextMenuEntry(action, enabled = action.isEnabled(context))
            } + listOfNotNull(
                if (!dock.canDetachItem(item) || dock.isDetached(item.id)) null else FileContextMenuEntry(
                    HollowIdeFileAction(
                        id = "detach",
                        label = DockLang.Detach,
                        separatorBefore = true,
                    ) { detachedWindows.detach(item) },
                    enabled = true,
                ),
            ),
        )
    }

    private fun closeKeymap(): Boolean {
        if (!keymapVisible) return false
        keymapVisible = false
        return true
    }

    private fun closeFileContextMenu(): Boolean {
        if (fileContextMenu == null) return false
        fileContextMenu = null
        return true
    }

    private fun runFileAction(action: HollowIdeFileAction) {
        val path = fileContextMenu?.path
        fileContextMenu = null
        val file = path?.let { model.files[it] } ?: return
        action.run(fileActionContext(file))
    }

    private fun fileActionContext(target: HollowIdeOpenFile): HollowIdeFileActionContext =
        object : HollowIdeFileActionContext {
            override val file: HollowIdeOpenFile = target

            override val canFormat: Boolean
                get() = !target.readOnly && target.textOrNull != null && editorSession(target.path).canFormat

            override fun save(): Boolean {
                val saved = model.save(target.path)
                dock.updateItem(target.dockItem())
                return saved
            }

            override fun close() {
                dock.close(target.id)
            }

            override fun closeOthers() {
                closeFiles.close(model.files.values.map { it.id }.filterNot { it == target.id })
            }

            override fun closeAll() {
                closeFiles.close(model.files.values.map { it.id })
            }

            override fun reformat() {
                formatFile(target)
            }

            override fun revealInProjectView() {
                model.revealPath(target.path)
                dock.focus(ProjectTreeId)
            }

            override fun showInExplorer() {
                DesktopUtil.openInExplorer(target.path.fromReadablePath())
            }

            override fun copyPath() {
                val path = target.remote?.path ?: target.path
                Minecraft.getInstance().keyboardHandler.clipboard = path
                HollowNotifications.success(EditorLang.COPIED.lang(path))
            }

            override fun setStatus(message: String) {
                if (message.isNotBlank()) HollowNotifications.info(message)
            }
        }

    @Composable
    private fun Content(windowHandle: Long) {
        RememberLayout()
        TrackActiveEditor()
        SynchronizeFileTabs()
        WatchSyncedFiles()
        Box(
            id = "ide-root",
            modifier = workspaceModifier(),
        ) {
            CompositionLocalProvider(
                LocalDragAndDrop provides dragAndDrop,
                LocalHollowIdeContext provides ideContext,
                LocalHollowIdeWindow provides windowHandle,
            ) {
                if (collapsed) {
                    GearButton()
                } else {
                    Column(modifier = Modifier.size(100.percent, 100.percent)) {
                        Toolbar()
                        DockSpace(
                            state = dock,
                            id = "ide-dock",
                            modifier = Modifier.size(100.percent, 0.px).grow(1f),
                            tabBarActions = { DockActions(it) },
                            incoming = detachedWindows.incoming(null),
                            content = { item -> DockContent(item) },
                        )
                    }
                    HollowIdeKeymapDialog(keymapVisible) { keymapVisible = false }
                    UiDragGhost(dragAndDrop)
                }
                if (detachedWindows.focusedWindowId == null) WorkspaceDialogs(surface.runtime, expanded = !collapsed)
                HollowIdeHideToolbarDialog(
                    visible = hideToolbarConfirmationVisible,
                    onConfirm = ::hideToolbar,
                    onCancel = { hideToolbarConfirmationVisible = false },
                )
            }
        }
    }

    @Composable
    private fun DetachedContent(id: String, window: HollowIdeNativeWindow) {
        val panel = dock.floatingWindows.firstOrNull { it.id == id && it.detached } ?: return
        Box(id = "ide-root", modifier = workspaceModifier()) {
            CompositionLocalProvider(
                LocalDragAndDrop provides window.dragAndDrop,
                LocalHollowIdeContext provides ideContext,
                LocalHollowIdeWindow provides window.handle,
            ) {
                DetachedDockSpace(
                    panel,
                    dock,
                    tabBarActions = { DockActions(it) },
                    incoming = detachedWindows.incoming(id),
                    onTearOff = if (window.chrome.custom) {
                        { item -> detachedWindows.startNativeDrag(id, DockTransferSource.Tab(item.id)) }
                    } else {
                        null
                    },
                    titleDrag = window.chrome.takeIf { it.custom }?.let { chrome ->
                        windowTitleDrag(chrome) { detachedWindows.startNativeDrag(id, DockTransferSource.Window(id)) }
                    },
                    chrome = { HollowIdeWindowControls(id, window.chrome) { detachedWindows.returnToIde(id) } },
                    resizeHandles = { HollowIdeWindowResizeHandles(id, window.chrome) },
                    content = { DockContent(it) },
                )
                if (detachedWindows.focusedWindowId == id) WorkspaceDialogs(window.surface.runtime, expanded = true)
                UiDragGhost(window.dragAndDrop)
            }
        }
    }

    private fun workspaceModifier(): Modifier =
        Modifier.style("hollowengine:ui/styles/widgets.hss").style("hollowengine:ui/styles/ide.hss")
            .size(100.percent, 100.percent).focusScope().onKeyInput { input ->
                if (!input.repeat && handleWorkspaceKey(input.key, input.modifiers)) input.consume()
            }

    private fun handleWorkspaceKey(key: Int, modifiers: Int): Boolean =
        key == GLFW.GLFW_KEY_ESCAPE && (closeFiles.cancel() || packaging.closeDialogs() || closeFileContextMenu() || closeKeymap()) || handleHollowIdeSearchKey(
            search,
            key,
            modifiers,
            ::openSearchResult
        ) || (!remoteProject.selected && project.handleNameDialogKey(key)) || handleSearchOverlayShortcut(
            key,
            modifiers
        ) || handleProjectFilterShortcut(key, modifiers) || handleProjectShortcut(
            key,
            modifiers
        ) || handleStripeShortcut(key, modifiers) || handleDockShortcut(key, modifiers) || handleEditorShortcut(
            key,
            modifiers
        )

    private fun focusProjectTree() {
        dock.focus(ProjectTreeId)
        val runtime = activeRuntime()
        if (runtime.focusedKey != ProjectFilterInputId) runtime.unfocus()
    }

    private fun handleProjectShortcut(key: Int, modifiers: Int): Boolean {
        if (!remoteProject.selected) return project.handleShortcut(key, modifiers)
        val focused = dock.focusedItemId == ProjectTreeId && activeRuntime().focusedKey != ProjectFilterInputId
        return remotePanel.shortcut(key, modifiers, focused)
    }

    @Composable
    private fun DockActions(item: DockItem) {
        when (item.id) {
            SceneId -> SceneHeaderActions()
            ProjectTreeId -> if (!remoteProject.selected) HollowIdeProjectActions(packaging)
            else -> fileView(item.id)?.let { view -> HollowIdeViewModeSwitch(view, item.id) }
        }
    }

    @Composable
    private fun WorkspaceDialogs(runtime: HollowUiRuntime, expanded: Boolean) {
        closeFiles.Dialog()
        IdeInspectorHost.pending?.let { request -> AssetPickerDialog(request) { IdeInspectorHost.pending = null } }
        codeRename.Dialog()
        if (!expanded) return
        if (remoteTokenDialog) {
            RemoteProjectTokenDialog(
                onUnlocked = {
                    remoteTokenDialog = false
                    selectProjectSource(true)
                },
                onDismiss = { remoteTokenDialog = false },
            )
        }
        HollowIdeFileContextMenu(fileContextMenu, ::runFileAction, onDismiss = { fileContextMenu = null })
        HollowIdeSearchDialog(search, ::openSearchResult)
        HollowIdeProjectDialogs(packaging)
        HollowIdeProjectNameDialog(
            dialog = project.nameDialog,
            onNameChange = project::updateNameDialog,
            onConfirm = project::applyNameDialog,
            onCancel = project::cancelNameDialog,
        )
        EditorColorPickerPopup()
        gutterNavigation?.let { menu ->
            ContextMenu(
                id = "ide-gutter-navigation",
                anchorBounds = UiRect(runtime.mouseX, runtime.mouseY, 0f, 0f),
                items = menu.targets.map { (label, location) ->
                    UiDropdownItem(label = label, onClick = { openDefinition(location, menu.file) })
                },
                onExpandedChange = { if (!it) gutterNavigation = null },
            )
        }
    }

    @Composable
    private fun SynchronizeFileTabs() {
        val items = model.files.values.map(HollowIdeOpenFile::dockItem)
        LaunchedEffect(items) {
            items.forEach(dock::updateItem)
        }
    }

    @Composable
    private fun WatchSyncedFiles() {
        val paths =
            model.files.values.filter { it.fileSync != null }.map { it.path.fromReadablePath().toPath() }.sorted()
        LaunchedEffect(paths) {
            if (paths.isNotEmpty()) watchIdeFiles(paths) { refreshFilesRequested.set(true) }
        }
    }

    @Composable
    private fun RememberLayout() {
        val layout = dock.capture()
        LaunchedEffect(layout) {
            delay(LayoutSaveDelayMillis.milliseconds)
            HollowIdeLayoutStore.save(layout)
        }
    }

    @Composable
    private fun TrackActiveEditor() {
        val focusedFile = focusedFile()
        val focused = focusedFile?.takeIf { it.textOrNull != null }?.path
        LaunchedEffect(focused) {
            if (focused != null) activeEditorPath = focused
        }
        LaunchedEffect(focusedFile) {
            if (focusedFile != null) lastFocusedFilePath = focusedFile.path
        }
        val focusedItem = dock.focusedItemId
        LaunchedEffect(focusedItem) { histories.follow(focusedItem) }
    }

    private fun activeEditorFile(): HollowIdeOpenFile? {
        val file = activeEditorPath?.let { model.files[it] } ?: return null
        return file.takeIf { it.textOrNull != null && dock.contains(it.id) }
    }

    /** Brings up the Problems page on [file], wherever the bottom tool window is parked. */
    private fun showProblems(file: HollowIdeOpenFile) {
        activeEditorPath = file.path
        console.tab = ConsoleTab.PROBLEMS
        dock.openToolWindow(HollowIdeToolWindows.Console, model)
    }

    private fun currentProblems(): HollowIdeProblems {
        val file = activeEditorFile()
        val found = file?.let(::fileView)?.problems.orEmpty()
        editorAnalysisRevision
        val diagnostics = file?.textOrNull?.let { editorSession(file.path).diagnostics(it) }.orEmpty() +
            found.map { it.diagnostic }
        return HollowIdeProblems(file, diagnostics) { diagnostic ->
            if (file != null) {
                openFileDockItem(file)
                found.firstOrNull { it.diagnostic === diagnostic }?.reveal?.invoke() ?: focusEditorAt(
                    file,
                    diagnostic.start
                )
            }
        }
    }

    @Composable
    private fun GearButton() {
        var popup by remember { mutableStateOf(false) }
        var anchorBounds by remember { mutableStateOf(UiRect.Zero) }
        Box(id = "ide-logo", modifier = Modifier.cursor(UiCursorShape.HAND).onClick { event ->
            if (event.isLeftButton()) {
                collapsed = !collapsed
                openDropdown = null
                event.consume()
            } else if (event.isRightButton()) {
                popup = true
            }
        }.onPlaced {
            anchorBounds = it
        }) {
            Image(LogoIcon, tags = listOf("ide-logo-icon"))
        }
        if (popup) {
            val editMode = HollowEngineConfig.editMode
            ContextMenu(
                "ide-editor-menu", anchorBounds, listOf(
                    UiDropdownItem(
                        "$MenuLang.show_always".lang,
                        mark = UiMenuParts.radio(editMode == EditMode.ENABLED),
                    ) {
                        HollowEngineConfig.editMode = EditMode.ENABLED
                        collapsed = false
                    },
                    UiDropdownItem(
                        "$MenuLang.chat_only".lang,
                        mark = UiMenuParts.radio(editMode == EditMode.CHAT_ONLY),
                    ) {
                        HollowEngineConfig.editMode = EditMode.CHAT_ONLY
                    },
                    UiDropdownItem(
                        if (collapsed) "$MenuLang.expand".lang else "$MenuLang.collapse".lang,
                        separatorBefore = true,
                    ) {
                        collapsed = !collapsed
                    },
                    UiDropdownItem("$MenuLang.hide".lang) {
                        requestToolbarHide()
                    },
                )
            ) { popup = it }
        }
    }

    private fun requestToolbarHide() {
        if (HollowEngineConfig.showToolbarHideConfirmation) {
            hideToolbarConfirmationVisible = true
        } else {
            hideToolbar(false)
        }
    }

    private fun hideToolbar(doNotShowAgain: Boolean) {
        hideToolbarConfirmationVisible = false
        if (doNotShowAgain) HollowEngineConfig.showToolbarHideConfirmation = false
        HollowEngineConfig.editMode = EditMode.DISABLED
    }

    @Composable
    private fun Toolbar() {
        Row(
            id = "ide-toolbar",
            modifier = Modifier.alignItems(vertical = UiAlign.CENTER),
        ) {
            val operator = AssetManagerLifecycle.operator
            GearButton()
            ToolbarMenus(operator)
            if (operator && !isProduction) {
                Box(tags = listOf("ide-toolbar-divider"))
                HollowIdeGizmoSwitcher()
            }
            Box(modifier = Modifier.size(0.px, 100.percent).grow(1f))
            ToolbarIconButton(
                id = "ide-toolbar-search",
                icon = SearchIcon,
                tooltip = HollowKeys.SEARCH.hint("$MenuLang.search".lang) + " / " + SearchLang.DOUBLE_SHIFT.lang,
                onClick = ::openSearch,
            )
        }
    }

    private fun openSearch() {
        search.open(focusedEditorFile()?.let { editorStates[it.path]?.selectedText() })
    }

    private fun openSearchEverywhere() {
        if (search.visible || activeRuntime().lastFrame?.nodes?.any {
                it.resolvedSnapshot.modal && !it.inPassiveSubtree()
            } == true
        ) return
        search.open(focusedEditorFile()?.let { editorStates[it.path]?.selectedText() }, HollowIdeSearchScope.ALL)
    }

    private fun handleNavigationMouse(button: Int, modifiers: Int): Boolean = when {
        HollowKeys.NAVIGATE_BACK.matchesMouse(button, modifiers) -> navigateHistory(IdeNavigationDirection.BACK)
        HollowKeys.NAVIGATE_FORWARD.matchesMouse(button, modifiers) -> navigateHistory(IdeNavigationDirection.FORWARD)
        else -> false
    }

    private fun handleNavigationKey(key: Int, modifiers: Int): Boolean = when {
        HollowKeys.NAVIGATE_BACK.matches(key, modifiers) -> navigateHistory(IdeNavigationDirection.BACK)
        HollowKeys.NAVIGATE_FORWARD.matches(key, modifiers) -> navigateHistory(IdeNavigationDirection.FORWARD)
        else -> false
    }

    private fun navigationPoint(itemId: String?): IdeNavigationPoint? {
        itemId ?: return null
        val path = fileDockItemPath(itemId)
        val editor = path?.let(editorStates::get)
        val file = path?.let(model.files::get)
        val remote = file?.analysisProject?.let { project ->
            file.remoteLanguagePath?.let { remotePath ->
                IdeNavigationPoint.RemoteSource(project, remotePath, file.textOrNull.takeIf { file.remote == null })
            }
        }
        return IdeNavigationPoint(itemId, path, editor?.caret, editor?.scroll?.offset, remote)
    }

    private fun recordNavigation(point: IdeNavigationPoint) {
        navigationRequest++
        navigationHistory.record(point)
    }

    private fun navigateHistory(direction: IdeNavigationDirection): Boolean {
        pipeline.await()
        if (activeRuntime().lastFrame?.nodes?.any { it.resolvedSnapshot.modal && !it.inPassiveSubtree() } == true) return false
        val origin = navigationPoint(dock.focusedItemId)
        val request = ++navigationRequest
        fun next() {
            val target = navigationHistory.target(direction, origin) ?: return
            restoreNavigationPoint(target, request) { restored ->
                if (navigationRequest != request) return@restoreNavigationPoint
                navigationHistory.complete(direction, target, origin, restored)
                if (!restored) next()
            }
        }
        next()
        return true
    }

    private fun restoreNavigationPoint(point: IdeNavigationPoint, request: Long, completed: (Boolean) -> Unit) {
        fun show(file: HollowIdeOpenFile) {
            if (navigationRequest != request) return
            replayingNavigation = true
            try {
                gameCaptureRequested = false
                openFileDockItem(file)
                val runtime = detachedWindows.runtimeForEditor(file.id)
                if (point.caret != null && file.textOrNull != null) {
                    val editor = editorState(file)
                    point.scroll?.let { editor.scroll.jumpTo(it.x, it.y) }
                    editor.moveCaret(point.caret)
                    runtime.requestFocus("editor-${file.id}")
                } else runtime.unfocus()
            } finally {
                replayingNavigation = false
            }
            completed(true)
        }

        val path = point.filePath
        if (path == null) {
            replayingNavigation = true
            val restored = try {
                gameCaptureRequested = false
                if (!dock.focus(point.itemId)) toolWindow(point.itemId)?.let { dock.openToolWindow(it, model) }
                val focused = dock.focusedItemId == point.itemId
                if (focused) detachedWindows.runtimeForEditor(point.itemId).unfocus()
                focused
            } finally {
                replayingNavigation = false
            }
            completed(restored)
            return
        }
        model.files[path]?.let { file ->
            show(file)
            return
        }
        val remote = point.remote
        if (remote != null) {
            if (!remoteProject.isCurrent(remote.project)) {
                completed(false)
            } else if (remote.readOnlyText != null) {
                show(model.openReadOnly(path, remote.readOnlyText, remote.path, remote.project))
            } else remoteProject.loadNavigationFile(remote.project, remote.path) { file ->
                if (file != null) show(file) else completed(false)
            }
            return
        }
        val file = (model.openFile(path) as? HollowIdeOpenResult.File)?.file
        if (file != null) show(file) else completed(false)
    }

    @Composable
    private fun ToolbarMenus(operator: Boolean) {
        UiDropdown(
            id = "ide-file-menu",
            label = "hollowengine.gui.ide.file".lang,
            expanded = openDropdown == "file",
            onExpandedChange = { openDropdown = if (it) "file" else null },
            items = hollowIdeFileMenuItems(
                model = model,
                dock = dock,
                packaging = packaging,
                focusedFile = ::focusedFile,
                canReformat = { file -> fileActionContext(file).canFormat },
                onReformat = ::formatFile,
                onSearch = ::openSearch,
                operator = operator,
            ) + contributions.menuItems(HollowIdeMenu.FILE),
        )
        UiDropdown(
            id = "ide-windows-menu",
            label = "hollowengine.gui.ide.windows".lang,
            expanded = openDropdown == "windows",
            onExpandedChange = { openDropdown = if (it) "windows" else null },
            items = hollowIdeWindowMenuItems(
                model, dock, contributions.windowMenu(), ::applyDefaultLayout
            ) + contributions.menuItems(HollowIdeMenu.WINDOW),
        )
        UiDropdown(
            id = "ide-tools-menu",
            label = "hollowengine.gui.ide.tools".lang,
            expanded = openDropdown == "tools",
            onExpandedChange = { openDropdown = if (it) "tools" else null },
            items = hollowIdeToolMenuItems(model, dock, operator) + contributions.menuItems(HollowIdeMenu.TOOLS),
        )
        if (operator) {
            UiDropdown(
                id = "ide-world-menu",
                label = WorldLang.TITLE.lang,
                expanded = openDropdown == "world",
                onExpandedChange = { expanded ->
                    if (expanded) WorldControlClient.refresh()
                    openDropdown = if (expanded) "world" else null
                },
                items = hollowIdeWorldMenuItems(),
            )
        }
        UiDropdown(
            id = "ide-help-menu",
            label = "hollowengine.gui.ide.help".lang,
            expanded = openDropdown == "help",
            onExpandedChange = { openDropdown = if (it) "help" else null },
            items = hollowIdeHelpMenuItems(onShowKeymap = { keymapVisible = true }) + contributions.menuItems(
                HollowIdeMenu.HELP
            ),
        )
    }

    @Composable
    private fun DockContent(item: DockItem) {
        when (item.id) {
            ProjectTreeId -> ProjectTree()
            AssetManagerId -> AssetManagerPanel(
                state = assetManagerState,
                onOpenFile = ::openAssetFile,
                onOverrideFile = ::overrideAssetFile,
                onHideFile = ::hideAssetFile,
                onRestoreFile = ::restoreAssetFile,
                onFocusFilter = ::requestSurfaceFocus,
            )

            ConsoleId -> HollowIdeConsolePanel(console, currentProblems())
            TimelineId -> TimelineDock(keyboardActive = dock.focusedItemId == TimelineId)

            SceneId -> SceneDock(onFilterOpened = ::requestSurfaceFocus)

            InspectorId -> IdeInspectorDock()

            HistoryId -> HistoryDock(histories, dock.focusedItemId)

            GameViewportId -> GameViewportDock(
                active = isGameViewportActive,
                attached = !dock.isFloating(GameViewportId),
            )

            UiProfilerId -> HollowIdeUiProfilerPanel(surface.runtime.profiler)
            in contributions -> contributions.PanelContent(item.id)
            else -> model.files.values.firstOrNull { it.id == item.id }?.let { file ->
                FileTabBody(file)
            } ?: EmptyEditor()
        }
    }

    @Composable
    private fun ProjectTree() {
        if (remoteProject.selected) {
            remotePanel.Tree(projectFilter, ::requestSurfaceFocus) { ProjectSourceDropdown() }
            return
        }
        val rootDrop = "ide-project-root-drop"
        val drag = LocalDragAndDrop.current
        val rootHighlighted = drag?.hoveredTargetId == rootDrop && drag.canDrop
        Column(
            tags = listOfNotNull("ide-panel", "project-tree-panel", "drop-target".takeIf { rootHighlighted }),
            modifier = Modifier.size(100.percent, 100.percent).dropTarget(
                id = rootDrop,
                accepts = { (it.payload as? HollowIdeExternalFileDrag)?.canImportInto("".fromReadablePath()) == true },
                onDrop = { item, _, _ ->
                    val files = item.payload as? HollowIdeExternalFileDrag
                    files != null && project.importFiles(files.files, "")
                },
            ),
        ) {
            UiTreeView(
                items = model.visibleTreeItems(projectFilter.query, rootLabel = packaging.properties.displayName),
                onToggle = project::toggle,
                onSelect = project::select,
                fillRowWidth = false,
                reveal = model.treeReveal,
                onRevealed = { model.treeReveal = null },
                filterState = projectFilter,
                filterPlaceholder = "hollowengine.message.filter".lang,
                onFilterOpened = ::requestSurfaceFocus,
                rowTail = { if (it.depth == 0) ProjectSourceDropdown() },
                dragItem = { item ->
                    val node = item.payload
                    node.takeIf { it.path.isNotEmpty() }?.let {
                        UiDragItem(
                            payload = HollowIdeFileDrag(node.path, node.isDirectory),
                            icon = IconHelper.forPath(node.path, node.isDirectory).toString(),
                            label = node.name,
                            externalFiles = if (node.isVirtual) emptyList() else model.exportFiles(model.selectedOr(node.path)),
                        )
                    }
                },
                onDrop = { item, dragged ->
                    when (val file = dragged.payload) {
                        is HollowIdeFileDrag -> project.moveInto(file.path, item.payload.path)
                        is HollowIdeExternalFileDrag -> project.importFiles(file.files, item.payload.dropDirectoryPath)
                        else -> false
                    }
                },
                canDrop = { item, dragged ->
                    when (val payload = dragged.payload) {
                        is HollowIdeExternalFileDrag -> payload.canImportInto(item.payload.dropDirectoryPath.fromReadablePath())
                        is HollowIdeFileDrag -> item.payload.isDirectory && payload.path != item.payload.path && !item.payload.path.startsWith(
                            payload.path + "/"
                        )

                        else -> false
                    }
                },
            )
            HollowIdeProjectContextMenu(
                menu = project.contextMenu,
                onCreateFile = project::openCreateFileDialog,
                onCreateFolder = project::openCreateFolderDialog,
                onCreateScript = project::openCreateScriptDialog,
                onCreateSoundEvents = project::createSoundEvents,
                onRename = project::openRenameDialog,
                onCopy = { project.copy(it, cut = false) },
                onCopyPath = project::copyPath,
                onCut = { project.copy(it, cut = true) },
                onPaste = project::pasteInto,
                onShowInExplorer = project::showInExplorer,
                onDelete = project::delete,
                onDismiss = { project.closePopups() },
                contributedActions = ::projectContextActions,
            )
        }
    }

    private fun projectContextActions(menu: ProjectContextMenu): List<HollowIdeProjectActionEntry> = buildList {
        for (rule in builtInProjectActionRules) {
            rule(menu)?.let(::add)
        }
        if (!menu.path.isVirtualIdePath()) {
            addAll(contributions.projectActions(menu.path, menu.path.fromReadablePath().isDirectory))
        }
    }

    private val builtInProjectActionRules: List<(ProjectContextMenu) -> HollowIdeProjectActionEntry?> = listOf(
        { menu ->
            if (!menu.isVirtual || !HollowIdeVirtualSubfiles.isVirtualSubfilePath(menu.path)) null
            else HollowIdeProjectActionEntry(
                label = "hollowengine.gui.ide.project.override_animation".lang,
                icon = ProjectMenuIcons.NEW_FILE,
                id = "override-animation",
            ) { project.overrideVirtualAnimation(menu.path) }
        },
    )

    @Composable
    private fun ProjectSourceDropdown() {
        RemoteProjectSourceDropdown(remoteProject, { remoteTokenDialog = true }, ::selectProjectSource)
    }

    private var remoteTokenDialog by mutableStateOf(false)

    private fun selectProjectSource(remote: Boolean) {
        project.closePopups()
        remotePanel.closePopups()
        projectFilter.close()
        remoteProject.select(remote)
    }

    @Composable
    private fun FileEditor(file: HollowIdeOpenFile) {
        val remotePath = file.remoteLanguagePath
        val local = remotePath == null
        val editorSession = remember(file.path, remotePath, contributions.revision) { editorSession(file.path) }
        val editorState = editorState(file)
        val analysisRevision = editorAnalysisRevision.toLong() + editorSession.revision
        val diagnostics = editorSession.diagnostics(file.text)
        val structure = editorSession.structure(file.text)
        val preserveGutterCapacity = editorSession.isAnalysisPending(file.text)
        val gutterMarkers = ideGutterMarkers(file, structure, { model.save(file.path) }) { offset ->
            editorSession.resolveGutterTargets(file.text, offset) { targets ->
                if (targets.size == 1) openDefinition(targets.single().location, file)
                else if (targets.isNotEmpty()) gutterNavigation = GutterNavigationMenu(file, targets)
            }
        }
        val fontSize = HollowIdeFontSize.size
        val editorId = "editor-${file.id}"
        val find = findStates[file.path]
        val matches = find?.matches(file.text).orEmpty()
        Column(tags = listOf("ide-editor-shell"), modifier = Modifier.size(100.percent, 100.percent)) {
            if (find != null) {
                HollowIdeFindBar(
                    state = find,
                    matchCount = matches.size,
                    actions = HollowIdeFindActions(
                        onNavigate = { delta -> navigateFind(file, delta) },
                        onReplaceCurrent = { replaceCurrentMatch(file) },
                        onReplaceAll = { replaceAllMatches(file) },
                        onClose = { closeFind(file) },
                    ),
                )
            }
            Box(
                id = "editor-stack-${file.id}",
                tags = listOf("ide-editor-stack"),
                modifier = Modifier.grow(1f).dropTarget(
                    accepts = { local && !file.readOnly && it.payload is HollowIdeFileDrag },
                    onDragOver = { _, x, y ->
                        editorState.previewDropAt(x, y)
                    },
                    onDragExit = editorState::clearDropPreview,
                    onDrop = { item, x, y ->
                        val dropped = item.payload as? HollowIdeFileDrag ?: return@dropTarget false
                        insertFileReference(file, editorState, dropped.path, x, y)
                    },
                ),
            ) {
                UiCodeEditor(
                    value = file.text,
                    onChange = { text ->
                        model.updateText(file.path, text)
                        editorSession.requestAnalysis(text, text.length)
                        dock.updateItem(file.dockItem())
                    },
                    insight = UiCodeInsight(
                        highlighter = editorSession.highlighter,
                        highlightRevision = analysisRevision,
                        completions = editorSession.completions.takeUnless { file.readOnly },
                        signatureHelp = editorSession.signatures,
                        hover = editorSession.hover,
                        diagnostics = diagnostics,
                        inlayHints = editorSession.inlayHints(file.text),
                        onInlayAction = { action -> runInlayAction(file, action) },
                        onDefinitionClick = { offset -> goToDefinition(file, editorState, offset) },
                        completionRevision = analysisRevision,
                        inlayRevision = analysisRevision,
                    ),
                    view = UiCodeView(
                        folds = structure.folds,
                        markers = gutterMarkers,
                        preserveGutterCapacity = preserveGutterCapacity,
                    ),
                    search = UiTextSearch(matches, find?.let { matches.getOrNull(it.currentIndex) }),
                    syntax = KotlinCodeSyntax.takeIf { (remotePath ?: file.path).isKotlinSource() },
                    readOnly = file.readOnly,
                    fontSize = fontSize,
                    state = editorState,
                    id = editorId,
                    attributes = mapOf("analysis-revision" to analysisRevision.toString()),
                    modifier = Modifier.size(100.percent, 100.percent).onFocus {
                        dock.focus(file.id)
                    }.onScroll { event ->
                        if (!event.isCtrlDown()) return@onScroll
                        HollowIdeFontSize.zoom(event.rawScrollY)
                        event.consume()
                    })
                HollowIdeDiagnosticsBadge(file.id, diagnostics) { showProblems(file) }
            }
        }
    }

    /** The file's editor, or its text and preview in the mode the tab bar's switch picked. */
    @Composable
    private fun FileTabBody(file: HollowIdeOpenFile) {
        LaunchedEffect(file, file.externalTextRevision) {
            if (!file.hasUnsavedChanges) {
                val text = file.textOrNull
                if (text != null) editorStates[file.path]?.setText(text, moveCaretToEnd = false)
            }
        }
        Column(modifier = Modifier.size(100.percent, 100.percent)) {
            RemoteProjectEditorStatus(file, remoteProject)
            Box(modifier = Modifier.size(100.percent, 0.px).grow(1f)) {
                FileTabContent(file)
            }
        }
    }

    @Composable
    private fun FileTabContent(file: HollowIdeOpenFile) {
        val view = fileView(file)
        if (view == null) {
            file.type.editor(file)
            return
        }
        val preview = view.preview
        val editor = editorState(file)
        val context = remember(file, view, preview) {
            HollowIdePreviewContext(file, view, preview, editor.history, previewDocuments)
        }
        Box(modifier = Modifier.size(100.percent, 100.percent)) {
            Column(modifier = Modifier.size(100.percent, 100.percent)) {
                HollowIdePreviewNavigation(view, file.id)
                Box(modifier = Modifier.size(100.percent, 0.px).grow(1f)) {
                    HollowIdeFileViewBody(
                        view = view,
                        id = file.id,
                        text = { file.type.editor(file) },
                        preview = {
                            CompositionLocalProvider(LocalInspectorHost provides IdeInspectorHost) {
                                key(preview.id) { preview.content(context) }
                            }
                        },
                    )
                }
            }
            HollowIdeDiagnosticsBadge("${file.id}-preview", view.problems.map { it.diagnostic }) { showProblems(file) }
        }
    }

    private fun fileView(itemId: String): HollowIdeFileView? =
        model.files.values.firstOrNull { it.id == itemId }?.let(::fileView)

    /** Only text files get a preview: it reads and writes the text, whatever type the file has. */
    private fun fileView(file: HollowIdeOpenFile): HollowIdeFileView? {
        contributions.revision
        if (file.textOrNull == null) return null
        val found = previews.find(file.projectPath)
        fileViews[file.path]?.let { previous ->
            if (previous.previews == found) return previous
            fileViews.remove(file.path)?.close()
        }
        if (found.isEmpty()) return null
        return HollowIdeFileView(found).also { fileViews[file.path] = it }
    }

    @Composable
    private fun EmptyEditor() {
        Column(tags = listOf("ide-empty-editor")) {
            Text(EditorLang.EMPTY.lang, tags = listOf("ide-empty-title"))
        }
    }

    private fun openFileDockItem(file: HollowIdeOpenFile, focus: Boolean = true) {
        if (dock.contains(file.id)) {
            dock.updateItem(file.dockItem())
            if (focus) dock.focus(file.id)
            return
        }
        val target = editorTarget(file)
        if (file.type.openBesideGame) dock.focus(GameViewportId)
        dock.open(file.dockItem(), target)
        if (target.placement == DockPlacement.RIGHT && !file.type.openBesideGame) {
            dock.setSplitFractionForItem(ProjectTreeId, file.id, 0.28f)
        }
        file.type.onOpened?.let { onOpened ->
            onOpened(ideContext)
            dock.focus(file.id)
        }
    }

    private fun openAssetFile(
        scope: AssetResourceScope,
        asset: AssetFile,
        remoteBytes: ByteArray?,
        forceText: Boolean,
    ) {
        val manager = assetResourceManager(scope)
        if (manager == null && remoteBytes == null) {
            HollowNotifications.error(AssetManagerLang.SERVER_UNAVAILABLE.lang)
            return
        }
        val modelTypeId = assetFileTypeId(
            scope, asset.location.path, ByteArray(0), forceText
        )?.takeIf { it == AssetJsonModelFileTypeId || it == AssetAudioFileTypeId || it == "model" }
        val bytes = if (modelTypeId != null) {
            ByteArray(0)
        } else {
            runCatching {
                val content = remoteBytes ?: requireNotNull(manager)
                    .getResource(asset.location).orElseThrow().open().use { it.readAllBytes() }
                asset.decodeScene(content)
            }.getOrElse { failure ->
                HollowNotifications.error(AssetManagerLang.CANNOT_READ.lang(asset.location, failure.message.orEmpty()))
                return
            }
        }
        val typeId = modelTypeId ?: assetFileTypeId(scope, asset.location.path, bytes, forceText)
        if (typeId == null) {
            HollowNotifications.warning(AssetManagerLang.NO_PREVIEW.lang(asset.location))
            return
        }
        val path =
            "resource://${scope.name.lowercase()}/${scope.directory}/${asset.location.namespace}/${asset.location.path}"
        when (val result = model.openVirtual(path, typeId, bytes)) {
            HollowIdeOpenResult.Directory -> Unit
            HollowIdeOpenResult.Unsupported -> HollowNotifications.error(AssetManagerLang.CANNOT_OPEN.lang(asset.location))
            is HollowIdeOpenResult.File -> openFileDockItem(result.file)
        }
    }

    private fun overrideAssetFile(scope: AssetResourceScope, asset: AssetFile) {
        val path = asset.projectPath(scope)
        if (asset.state == AssetResourceState.OVERRIDDEN) {
            openProjectAsset(path, asset)
            return
        }
        val manager = assetResourceManager(scope)
        if (manager == null) {
            HollowNotifications.error(AssetManagerLang.SERVER_UNAVAILABLE.lang)
            return
        }
        val bytes = runCatching {
            asset.decodeScene(manager.readAsset(scope, asset, original = asset.state == AssetResourceState.HIDDEN))
        }.getOrElse { failure ->
            HollowNotifications.error(AssetManagerLang.CANNOT_OVERRIDE.lang(asset.location, failure.message.orEmpty()))
            return
        }
        if (model.replaceFile(path, bytes) != HollowIdeFileOperationResult.Success) {
            HollowNotifications.error(AssetManagerLang.CANNOT_OVERRIDE.lang(asset.location, path))
            return
        }
        if (scope == AssetResourceScope.CLIENT) SceneAssetDrop.onLocalFileSaved(path)
        openProjectAsset(path, asset)
    }

    private fun hideAssetFile(scope: AssetResourceScope, asset: AssetFile) {
        val path = asset.projectPath(scope)
        val result = model.replaceFile(path, ByteArray(0))
        if (result != HollowIdeFileOperationResult.Success) {
            HollowNotifications.error(AssetManagerLang.CANNOT_HIDE.lang(asset.location, result.name))
        } else if (scope == AssetResourceScope.CLIENT) {
            SceneAssetDrop.onLocalFileSaved(path)
        }
    }

    private fun restoreAssetFile(scope: AssetResourceScope, asset: AssetFile) {
        val path = asset.projectPath(scope)
        val result = model.delete(listOf(path))
        if (result != HollowIdeFileOperationResult.Success) {
            HollowNotifications.error(AssetManagerLang.CANNOT_RESTORE.lang(asset.location, result.name))
        } else if (scope == AssetResourceScope.CLIENT) {
            SceneAssetDrop.onLocalFileSaved(path)
        }
    }

    private fun openProjectAsset(path: String, asset: AssetFile) {
        when (val result = model.openFile(path)) {
            HollowIdeOpenResult.Directory -> Unit
            HollowIdeOpenResult.Unsupported -> HollowNotifications.error(AssetManagerLang.CANNOT_OPEN.lang(asset.location))
            is HollowIdeOpenResult.File -> openFileDockItem(result.file)
        }
    }

    private fun handleDockShortcut(key: Int, modifiers: Int): Boolean {
        if (!HollowKeys.CLOSE_TAB.matches(key, modifiers)) return false
        val item = dock.focusedItem()?.takeIf(DockItem::closable) ?: return false
        dock.close(item.id)
        return true
    }

    private fun handleStripeShortcut(key: Int, modifiers: Int): Boolean {
        val left = HollowKeys.STRIPE_LEFT.indexOfFirst { it.matches(key, modifiers) }
        val right = HollowKeys.STRIPE_RIGHT.indexOfFirst { it.matches(key, modifiers) }
        val (side, index) = when {
            left >= 0 -> DockSide.LEFT to left
            right >= 0 -> DockSide.RIGHT to right
            else -> return false
        }
        val pinned = dock.pinnedOn(side).getOrNull(index) ?: return false
        dock.togglePinned(pinned.item.id)
        return true
    }

    /** Opens the project-wide search overlay, wherever the focus is. */
    private fun handleSearchOverlayShortcut(key: Int, modifiers: Int): Boolean {
        when {
            HollowKeys.SEARCH_FILES.matches(key, modifiers) -> search.open(null, HollowIdeSearchScope.FILES)
            HollowKeys.SEARCH_TEXT.matches(key, modifiers) -> search.open(
                focusedEditorFile()?.let { editorStates[it.path]?.selectedText() }, HollowIdeSearchScope.TEXT,
            )
            HollowKeys.SEARCH.matches(key, modifiers) -> openSearch()
            else -> return false
        }
        return true
    }

    /** Project filtering must work even when the tree itself does not own keyboard focus. */
    private fun handleProjectFilterShortcut(key: Int, modifiers: Int): Boolean {
        if (dock.focusedItemId != ProjectTreeId || !HollowKeys.FIND.matches(key, modifiers)) return false
        projectFilter.open()
        return true
    }

    /** Moves the keyboard focus to [nodeId] once the pending frame has been built. */
    internal fun focusSurface(nodeId: String) {
        pipeline.await()
        activeRuntime().requestFocus(nodeId)
    }

    private fun activeRuntime(): HollowUiRuntime = detachedWindows.focusedRuntime ?: surface.runtime

    /** Defers focus until the asynchronous composition that created [nodeId] has completed. */
    private fun requestSurfaceFocus(nodeId: String) {
        Minecraft.getInstance().execute { focusSurface(nodeId) }
    }

    /** Editor-wide shortcuts that work wherever the focus sits inside the IDE. */
    private fun handleEditorShortcut(key: Int, modifiers: Int): Boolean = when {
        HollowKeys.NEXT_MATCH.matches(key, modifiers) -> focusedEditorFile()?.let { navigateFind(it, 1) } == true
        HollowKeys.PREVIOUS_MATCH.matches(key, modifiers) -> focusedEditorFile()?.let { navigateFind(it, -1) } == true
        HollowKeys.FORMAT.matches(key, modifiers) -> focusedEditorFile()?.let(::formatFile) == true
        HollowKeys.FIND.matches(key, modifiers) -> openFind(replace = false)
        HollowKeys.REPLACE.matches(key, modifiers) -> openFind(replace = true)
        HollowKeys.SAVE.matches(key, modifiers) -> focusedFile()?.let { file ->
            val saved = model.save(file.path)
            dock.updateItem(file.dockItem())
            saved || file.remote != null
        } == true

        HollowKeys.DEFINITION.matches(key, modifiers) -> goToDefinition()
        HollowKeys.RENAME.matches(key, modifiers) -> focusedEditorFile()?.let { file ->
            if (file.remote != null) return@let false
            val caret = editorStates[file.path]?.caret ?: return@let false
            val runtime = activeRuntime()
            codeRename.start(file, caret, runtime.mouseX, runtime.mouseY)
        } == true

        HollowKeys.KEYMAP.matches(key, modifiers) -> true.also { keymapVisible = true }
        else -> false
    }

    /**
     * Opens find (or find/replace) on the file being edited, seeded with its selection. Bound to the
     * editor rather than to a focused text field, so Ctrl+F never hijacks the project filter.
     */
    private fun openFind(replace: Boolean): Boolean {
        val file = focusedEditorFile() ?: return false
        val editor = editorStates[file.path]
        val state = findStates.getOrPut(file.path) { HollowIdeFindState(file.id) }
        state.open(replace, editor?.selectedText())
        val matches = state.matches(file.text)
        if (matches.isNotEmpty()) state.currentIndex = state.indexFrom(matches, editor?.caret ?: 0)
        return true
    }

    private fun closeFind(file: HollowIdeOpenFile) {
        findStates[file.path]?.close()
        findStates.remove(file.path)
        Minecraft.getInstance().execute {
            pipeline.await()
            surface.runtime.focus("editor-${file.id}")
        }
    }

    /** Moves to the next/previous match and selects it, which also scrolls the editor onto it. */
    private fun navigateFind(file: HollowIdeOpenFile, delta: Int): Boolean {
        val state = findStates[file.path]?.takeIf { it.visible } ?: return false
        val matches = state.matches(file.text)
        if (matches.isEmpty()) return true
        val size = matches.size
        state.currentIndex = ((state.currentIndex + delta) % size + size) % size
        val match = matches[state.currentIndex]
        editorState(file).setSelection(match.first, match.last + 1)
        return true
    }

    private fun replaceCurrentMatch(file: HollowIdeOpenFile) {
        val state = findStates[file.path]?.takeIf { it.visible } ?: return
        if (file.readOnly) {
            HollowNotifications.warning(EditorLang.READ_ONLY.lang(file.title))
            return
        }
        val text = file.text
        val matches = state.matches(text)
        if (matches.isEmpty()) return
        val index = state.currentIndex.coerceIn(0, matches.lastIndex)
        val match = matches[index]
        val replacement = state.expandReplacement(text, match)
        val next = text.substring(0, match.first) + replacement + text.substring(match.last + 1)
        applyEditorText(file, next, match.first + replacement.length)
        state.currentIndex = index.coerceAtMost((state.matches(file.text).size - 1).coerceAtLeast(0))
    }

    private fun replaceAllMatches(file: HollowIdeOpenFile) {
        val state = findStates[file.path]?.takeIf { it.visible } ?: return
        if (file.readOnly) {
            HollowNotifications.warning(EditorLang.READ_ONLY.lang(file.title))
            return
        }
        val text = file.text
        val matches = state.matches(text)
        if (matches.isEmpty()) return
        val next = buildString {
            var cursor = 0
            for (match in matches) {
                append(text, cursor, match.first)
                append(state.expandReplacement(text, match))
                cursor = match.last + 1
            }
            append(text, cursor, text.length)
        }
        applyEditorText(file, next, next.length.coerceAtMost(editorState(file).caret))
        state.currentIndex = 0
        HollowNotifications.success(FindLang.REPLACED.lang(matches.size))
    }

    /** Writes [next] into the editor as one undoable edit and keeps the model and tab in step. */
    private fun applyEditorText(
        file: HollowIdeOpenFile,
        next: String,
        caret: Int,
        label: UndoLabel? = null,
        mergeKey: String? = null,
    ) {
        val editor = editorState(file)
        if (editor.text != file.text) editor.setText(file.text, moveCaretToEnd = false)
        if (!editor.applyEdit(next, listOf(UiTextCaret(caret.coerceIn(0, next.length))), label, mergeKey)) return
        model.updateText(file.path, editor.text)
        dock.updateItem(file.dockItem())
    }

    private fun openSearchResult(result: HollowIdeSearchResult) {
        val frame = activeRuntime().lastFrame
        val popupY = frame?.nodeByIdentifier("ide-search-overlay")?.let { frame.layout[it].rect.y } ?: 0f
        search.close()
        openDefinition(DefinitionLocation(result.path, result.offset), preferredScreenY = popupY)
    }

    /**
     * Reformats a file off the render thread and puts the result back as one undoable edit, with
     * the caret kept on the line it was on.
     */
    private fun formatFile(file: HollowIdeOpenFile): Boolean {
        if (file.readOnly || file.textOrNull == null) return false
        val session = editorSession(file.path)
        if (!session.canFormat) {
            HollowNotifications.warning(EditorLang.NO_FORMATTER.lang(file.title))
            return false
        }
        val editor = editorState(file)
        val text = editor.text
        fileContextMenu = null
        session.format(text) { formatted ->
            when {
                formatted == null -> HollowNotifications.info(EditorLang.ALREADY_FORMATTED.lang(file.title))
                editor.text != text -> HollowNotifications.warning(EditorLang.CHANGED_WHILE_FORMATTING.lang(file.title))
                else -> {
                    val caret = mapCaretThroughFormat(text, formatted, editor.caret)
                    editor.applyEdit(formatted, listOf(UiTextCaret(caret)))
                    model.updateText(file.path, formatted)
                    dock.updateItem(file.dockItem())
                    HollowNotifications.success(EditorLang.REFORMATTED.lang(file.title))
                }
            }
        }
        return true
    }

    /**
     * Where a newly opened file goes: in with the files that are already open, else into the main
     * panel the game view sits in, and only failing both of those into a split off the project tree.
     */
    private fun editorTarget(file: HollowIdeOpenFile): DockTarget {
        val game = dock.stackIdOf(GameViewportId)
        if (file.type.openBesideGame && game != null) {
            val sibling = model.files.values.firstNotNullOfOrNull {
                dock.stackIdOf(it.id)?.takeIf { stack -> it.type == file.type && stack != game && !dock.isFloating(it.id) }
            }
            return if (sibling != null) DockTarget(sibling) else DockTarget(game, DockPlacement.RIGHT)
        }
        model.files.values.firstOrNull { dock.contains(it.id) && !it.type.openBesideGame }?.let { dock.stackIdOf(it.id) }
            ?.let { return DockTarget(it) }
        game?.let { return DockTarget(it) }
        dock.stackIdOf(ProjectTreeId)?.let { return DockTarget(it, DockPlacement.RIGHT) }
        return DockTarget.Root
    }

    fun focusedFile(): HollowIdeOpenFile? {
        val focused = dock.focusedItemId ?: return null
        return model.files.values.firstOrNull { it.id == focused }
    }

    private fun goToDefinition(): Boolean {
        val file = focusedEditorFile() ?: return false
        val editorKey = "editor-${file.id}"
        val editor = editorStates[file.path] ?: return false
        val runtime = activeRuntime()
        if (runtime.focusedKey != editorKey) runtime.focus(editorKey)
        goToDefinition(file, editor, editor.caret)
        return true
    }

    private fun goToDefinition(file: HollowIdeOpenFile, editor: TextFieldState, offset: Int) {
        val text = editor.text
        val request = navigationRequest
        val session = editorSession(file.path)
        session.resolveDefinition(text, offset) { definition ->
            if (navigationRequest != request || dock.focusedItemId != file.id ||
                model.files[file.path] !== file || editor.text != text
            ) return@resolveDefinition
            if (definition == null) {
                HollowNotifications.warning(EditorLang.DEFINITION_NOT_FOUND.lang)
                return@resolveDefinition
            }
            openDefinition(definition, file)
        }
    }

    private fun focusedEditorFile(): HollowIdeOpenFile? {
        val runtime = activeRuntime()
        runtime.focusedKey?.removePrefix("editor-")?.takeIf { it != runtime.focusedKey }
            ?.let { editorFileId ->
                model.files.values.firstOrNull { it.id == editorFileId && it.textOrNull != null }?.let { return it }
            }
        return focusedFile()?.takeIf { it.textOrNull != null }
    }

    /** Handles a click on a clickable inlay hint, such as the "open" button on a location. */
    private fun runInlayAction(file: HollowIdeOpenFile, action: UiInlayAction) {
        when (val decoded = InlayAction.decode(action.id)) {
            is InlayAction.OpenResource -> {
                val project = file.analysisProject
                if (project != null) {
                    val path = ResourceLocationTargets.projectTextPath(decoded.location) ?: return
                    openDefinition(DefinitionLocation(path, 0), file)
                    return
                }
                val definition = ResourceLocationTargets.definition(decoded.location)
                if (definition == null) HollowNotifications.error(EditorLang.RESOURCE_NOT_FOUND.lang(decoded.location))
                else openDefinition(definition)
            }

            is InlayAction.PickTexture -> {
                if (file.readOnly) return
                val range = action.range ?: (decoded.start until decoded.end)
                val text = file.text
                if (range.first < 0 || range.last >= text.length || text.substring(range) != decoded.literal) return
                val candidates = IdeInspectorHost.assets(EditorAssetRegistry.dotExtensionsOf("texture"))
                IdeInspectorHost.pickAsset(InspectorAssetRequest("hollowengine.gui.scene_ui.texture".lang, candidates, decoded.literal.drop(1).dropLast(1)) { path ->
                    if (model.files[file.path] === file && file.text == text && !file.readOnly) {
                        val literal = "\"$path\""
                        applyEditorText(file, text.replaceRange(range, literal), range.first + literal.length)
                    }
                })
            }

            is InlayAction.PickColor -> openColorPicker(file, action.range?.let {
                decoded.copy(start = it.first, end = it.last + 1)
            } ?: decoded)

            null -> HollowNotifications.warning(EditorLang.UNSUPPORTED_ACTION.lang)
        }
    }

    private fun openColorPicker(file: HollowIdeOpenFile, action: InlayAction.PickColor) {
        if (file.readOnly) {
            HollowNotifications.warning(EditorLang.READ_ONLY.lang(file.title))
            return
        }
        val text = file.text
        if (action.start < 0 || action.end !in action.start..text.length || text.substring(
                action.start, action.end
            ) != action.literal
        ) {
            HollowNotifications.warning(EditorLang.COLOR_MOVED.lang)
            return
        }
        val color = runCatching { parseColor(action.literal) }.getOrNull() ?: return
        colorPicker = EditorColorPicker(
            path = file.path,
            text = text,
            start = action.start,
            end = action.end,
            color = color,
            x = activeRuntime().mouseX,
            y = surface.runtime.mouseY,
        )
    }

    @Composable
    private fun EditorColorPickerPopup() {
        val picker = colorPicker ?: return
        Popup(
            anchorBounds = UiRect(picker.x, picker.y, 0f, 0f),
            alignment = UiPopupAlignment.Cursor,
            id = "ide-color-picker",
            tags = listOf("dropdown-popup", "ide-color-picker"),
            onDismiss = { colorPicker = null },
        ) {
            ColorPicker(
                value = picker.color,
                onValueChange = { next -> applyPickedColor(next) },
            )
        }
    }

    private fun applyPickedColor(color: UiColor) {
        val picker = colorPicker ?: return
        val file = model.files[picker.path] ?: return
        val text = file.text
        if (text != picker.text) {
            colorPicker = null
            HollowNotifications.warning(EditorLang.COLOR_MOVED.lang)
            return
        }
        val literal = hssColorLiteralText(color.toArgb())
        val next = text.substring(0, picker.start) + literal + text.substring(picker.end)
        applyEditorText(file, next, picker.start + literal.length)
        colorPicker = picker.copy(text = next, end = picker.start + literal.length, color = color)
    }

    private fun openDefinition(location: DefinitionLocation, from: HollowIdeOpenFile? = null, preferredScreenY: Float? = null) {
        val definition = location.withNormalizedLineSeparators()
        val origin = navigationPoint(dock.focusedItemId)
        val request = navigationRequest
        fun reveal(file: HollowIdeOpenFile) {
            if (origin != null && origin.itemId == file.id && origin.caret != null && origin.caret != definition.offset) {
                recordNavigation(origin)
            }
            focusEditorAt(file, definition.offset, preferredScreenY)
        }
        val remote = from?.analysisProject
        if (remote != null && !definition.readOnly && definition.text == null) {
            if (definition.path == from.remoteLanguagePath) {
                openFileDockItem(from)
                reveal(from)
                return
            }
            remoteProject.openDefinition(remote, definition.path, { navigationRequest == request }, ::reveal)
            return
        }
        val file = if (definition.text != null || definition.readOnly) {
            if (remote != null && definition.path.startsWith("${SandboxScriptSource.SCRIPTS_DIRECTORY}/")) {
                model.openReadOnly(
                    "remote-project://${remote.session}/generated/${definition.path}",
                    definition.text.orEmpty(),
                    definition.path,
                    remote,
                )
            } else model.openReadOnly(definition.path, definition.text.orEmpty())
        } else {
            when (val result = model.openFile(definition.path)) {
                HollowIdeOpenResult.Unsupported -> {
                    HollowNotifications.warning(EditorLang.UNSUPPORTED_DEFINITION.lang(definition.path))
                    return
                }

                is HollowIdeOpenResult.File -> result.file
                HollowIdeOpenResult.Directory -> return
            }
        }
        openFileDockItem(file)
        reveal(file)
    }

    private fun focusEditorAt(file: HollowIdeOpenFile, offset: Int, preferredScreenY: Float? = null) {
        Minecraft.getInstance().execute {
            pipeline.await()
            val editorKey = "editor-${file.id}"
            if (file.type.id == BuiltinTextFileTypeId || file.path in editorStates) {
                val editor = editorState(file)
                if (preferredScreenY != null) editor.moveCaretNearTop(offset, preferredScreenY)
                else editor.moveCaret(offset)
            }
            detachedWindows.runtimeForEditor(file.id).requestFocus(editorKey)
        }
    }

    private fun renderOverlay(target: UiRenderTarget, windowHandle: Long) {
        if (mainSurfaceWindow != windowHandle) {
            pipeline.reset()
            surface.setContent { Content(windowHandle) }
            mainSurfaceWindow = windowHandle
        }
        val frameWidth = HollowIdeScale.scaledWidth()
        val frameHeight = HollowIdeScale.scaledHeight()
        val modifiers = mainHoverModifiers(windowHandle)
        val frame = (if (PIPELINE_FRAMES) pipeline.take(frameWidth, frameHeight) else null) ?: surface.frame(
            frameWidth, frameHeight, probePointer?.x ?: lastMouseX, probePointer?.y ?: lastMouseY, System.nanoTime(), modifiers,
        )
        renderer.render(frame, target)
        // Only ask for the cursor while the pointer is actually over the IDE; anywhere else the
        // world and its gizmo are free to have it.
        val overIde = !isGameCaptured && !pointerFollowsGame && surface.runtime.lastFrame?.hitsVisible(
            lastMouseX, lastMouseY
        ) == true
        UiCursorManager.claim(
            window = windowHandle,
            owner = this,
            shape = surface.runtime.cursor.takeIf { overIde },
        )
    }

    private fun scheduleOverlayFrame() {
        val frameWidth = HollowIdeScale.scaledWidth()
        val frameHeight = HollowIdeScale.scaledHeight()
        val mouseX = probePointer?.x ?: lastMouseX
        val mouseY = probePointer?.y ?: lastMouseY
        val modifiers = mainSurfaceWindow?.let(::mainHoverModifiers) ?: 0
        pipeline.schedule(frameWidth, frameHeight) {
            surface.frame(frameWidth, frameHeight, mouseX, mouseY, System.nanoTime(), modifiers)
        }
    }

    private fun mainHoverModifiers(window: Long): Int =
        if (GLFW.glfwGetWindowAttrib(window, GLFW.GLFW_FOCUSED) == GLFW.GLFW_TRUE && !isGameCaptured) {
            currentUiKeyModifiers(window)
        } else 0

    private fun currentBlitTarget(): UiRenderTarget {
        val width = HollowIdeGameViewport.windowWidth()
        val height = HollowIdeGameViewport.windowHeight()
        val logicalWidth = HollowIdeScale.scaledWidth()
        val logicalHeight = HollowIdeScale.scaledHeight()
        return UiRenderTarget(
            framebufferId = GL11.glGetInteger(GL30.GL_DRAW_FRAMEBUFFER_BINDING),
            x = 0,
            y = 0,
            width = width,
            height = height,
            logicalWidth = logicalWidth,
            logicalHeight = logicalHeight,
            scale = width / logicalWidth,
        )
    }

    internal fun isAvailable(): Boolean {
        return when (HollowEngineConfig.editMode) {
            EditMode.DISABLED -> false
            EditMode.CHAT_ONLY -> Minecraft.getInstance()?.screen is ChatScreen
            else -> true
        }
    }

}

internal object EditorLang {
    private const val ROOT = "hollowengine.gui.ide.editor."

    const val COLOR_MOVED = ROOT + "color_moved"
    const val READ_ONLY = ROOT + "read_only"
    const val EMPTY = ROOT + "empty"
    const val INSERTED = ROOT + "status.inserted"
    const val COPIED = ROOT + "status.copied"
    const val NO_FORMATTER = ROOT + "status.no_formatter"
    const val ALREADY_FORMATTED = ROOT + "status.already_formatted"
    const val CHANGED_WHILE_FORMATTING = ROOT + "status.changed_while_formatting"
    const val REFORMATTED = ROOT + "status.reformatted"
    const val DEFINITION_NOT_FOUND = ROOT + "status.definition_not_found"
    const val RESOURCE_NOT_FOUND = ROOT + "status.resource_not_found"
    const val UNSUPPORTED_ACTION = ROOT + "status.unsupported_action"
    const val UNSUPPORTED_DEFINITION = ROOT + "status.unsupported_definition"
}

private data class EditorColorPicker(
    val path: String,
    val text: String,
    val start: Int,
    val end: Int,
    val color: UiColor,
    val x: Float,
    val y: Float,
)
