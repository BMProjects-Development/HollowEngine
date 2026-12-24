package ru.hollowhorizon.hollowengine.client.ui.ide

import ru.hollowhorizon.hollowengine.client.keymap.HollowKeys
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.docking.DockingState
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectWorkspace
import ru.hollowhorizon.hollowengine.client.ui.style.modal
import ru.hollowhorizon.hollowengine.client.ui.widgets.TextFieldState

internal interface IdeNavigationHost {
    fun activeRuntime(): HollowUiRuntime
    fun selectedText(): String?
    fun releaseGame()
    fun showFile(file: HollowIdeOpenFile)
    fun editor(file: HollowIdeOpenFile): TextFieldState
    fun showToolWindow(id: String)
}

internal class IdeNavigationController(
    private val host: IdeNavigationHost,
    private val dock: DockingState,
    private val model: HollowIdeModel,
    private val remoteProject: RemoteProjectWorkspace,
    private val detachedWindows: HollowIdeDetachedWindows,
    private val editorStates: Map<String, TextFieldState>,
    private val search: HollowIdeSearchController,
) {
    private val navigationHistory = IdeNavigationHistory()
    var navigationRequest = 0L
        private set
    private var replayingNavigation = false

    fun focusChanged(previous: String?) {
        if (!replayingNavigation) navigationPoint(previous)?.let(::recordNavigation)
    }

    private fun modalOpen() = host.activeRuntime().lastFrame?.nodes?.any {
        it.resolvedSnapshot.modal && !it.inPassiveSubtree()
    } == true

    fun openSearchEverywhere(): Boolean {
        if (search.visible || modalOpen()) return false
        search.open(host.selectedText(), HollowIdeSearchScope.ALL)
        return true
    }

    fun handleNavigationMouse(button: Int, modifiers: Int): Boolean = when {
        HollowKeys.NAVIGATE_BACK.matchesMouse(button, modifiers) -> navigateHistory(IdeNavigationDirection.BACK)
        HollowKeys.NAVIGATE_FORWARD.matchesMouse(button, modifiers) -> navigateHistory(IdeNavigationDirection.FORWARD)
        else -> false
    }

    fun handleNavigationKey(key: Int, modifiers: Int): Boolean = when {
        HollowKeys.NAVIGATE_BACK.matches(key, modifiers) -> navigateHistory(IdeNavigationDirection.BACK)
        HollowKeys.NAVIGATE_FORWARD.matches(key, modifiers) -> navigateHistory(IdeNavigationDirection.FORWARD)
        else -> false
    }

    fun navigationPoint(itemId: String?): IdeNavigationPoint? {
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

    fun recordNavigation(point: IdeNavigationPoint) {
        navigationRequest++
        navigationHistory.record(point)
    }

    private fun navigateHistory(direction: IdeNavigationDirection): Boolean {
        if (modalOpen()) return false
        val origin = navigationPoint(dock.focusedItemId)
        val first = navigationHistory.target(direction, origin) ?: return false
        val request = ++navigationRequest
        fun next(target: IdeNavigationPoint) {
            restoreNavigationPoint(target, request) { restored ->
                if (navigationRequest != request) return@restoreNavigationPoint
                navigationHistory.complete(direction, target, origin, restored)
                if (!restored) navigationHistory.target(direction, origin)?.let(::next)
            }
        }
        next(first)
        return true
    }

    private fun restoreNavigationPoint(point: IdeNavigationPoint, request: Long, completed: (Boolean) -> Unit) {
        fun show(file: HollowIdeOpenFile) {
            if (navigationRequest != request) return
            replayingNavigation = true
            try {
                host.releaseGame()
                host.showFile(file)
                val runtime = detachedWindows.runtimeForEditor(file.id)
                if (point.caret != null && file.textOrNull != null) {
                    val editor = host.editor(file)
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
                host.releaseGame()
                if (!dock.focus(point.itemId)) host.showToolWindow(point.itemId)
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
}
