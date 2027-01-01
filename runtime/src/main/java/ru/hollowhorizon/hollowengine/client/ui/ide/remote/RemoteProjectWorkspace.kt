package ru.hollowhorizon.hollowengine.client.ui.ide.remote

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeModel
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeOpenFile
import ru.hollowhorizon.hollowengine.client.ui.ide.isProbablyText
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.addons.project.ProjectProperties
import ru.hollowhorizon.hollowengine.common.addons.project.remote.*
import ru.hollowhorizon.hollowengine.common.scripting.source.ProjectScriptSource

internal class RemoteProjectWorkspace(
    private val model: HollowIdeModel,
    private val openTab: (HollowIdeOpenFile, Boolean) -> Unit,
    private val tabChanged: (HollowIdeOpenFile) -> Unit,
    private val analysisChanged: () -> Unit,
) {
    private val directories = mutableStateMapOf<String, Directory>()
    private val pendingReads = HashMap<String, MutableList<(HollowIdeOpenFile?, RemoteProjectError?) -> Unit>>()
    private var analysis: RemoteProjectAnalysis? = null
    private var recursive = false
    private val pendingIndex = ArrayDeque<String>()
    private var indexing: Directory? = null
    var indexLoading by mutableStateOf(false)
        private set
    private var nextTabId = 0L

    val projectName: String? get() = RemoteProjectConnection.projectName
    var selected by mutableStateOf(false)
        private set
    var selectedPath by mutableStateOf("")

    init {
        RemoteProjectConnection.onReset = ::reset
        RemoteProjectConnection.onChange = ::changed
    }

    fun select(remote: Boolean) {
        selected = remote && projectName != null
        if (selected) expand("") else indexRecursively(false)
    }

    fun expand(path: String) {
        val directory = directories.getOrPut(path, ::Directory)
        directory.expanded = true
        if (!directory.loaded && !directory.loading) load(path, directory)
    }

    fun toggle(path: String) {
        val directory = directories[path]
        if (directory?.expanded != true) {
            expand(path)
            return
        }
        directories.forEach { (candidate, child) ->
            if (projectPathContains(path, candidate)) child.expanded = false
        }
    }

    fun refresh() {
        invalidateAnalysis()
        directories.toMap().forEach { (path, directory) ->
            if (directory.expanded) refreshDirectory(path) else directory.loaded = false
        }
        if (recursive) indexRecursively(true)
        model.files.values.toList().filter { it.remote?.online == true }.forEach(::refreshFile)
    }

    fun indexRecursively(enabled: Boolean) {
        recursive = enabled
        pendingIndex.clear()
        if (enabled) pendingIndex.add("")
        advanceIndex()
    }

    private fun advanceIndex() {
        if (indexing != null) return
        while (recursive && pendingIndex.isNotEmpty()) {
            val path = pendingIndex.removeFirst()
            val directory = directories.getOrPut(path, ::Directory)
            if (directory.loaded) {
                queueChildren(path, directory)
                continue
            }
            indexing = directory
            indexLoading = true
            if (!directory.loading) load(path, directory)
            return
        }
        indexLoading = false
    }

    private fun queueChildren(path: String, directory: Directory) {
        directory.entries.filter { it.directory }.forEach { pendingIndex.add(joinProjectPath(path, it.name)) }
    }

    fun tree(filter: String, recursive: Boolean = false): List<Node> = buildList {
        val name = projectName ?: return@buildList
        val query = filter.trim()
        fun collect(path: String, label: String, depth: Int, isDirectory: Boolean, info: RemoteProjectEntry? = null) {
            val directory = directories[path]
            val index = size
            add(Node(path, label, depth, isDirectory, directory?.expanded == true || query.isNotEmpty(), info))
            if (isDirectory && (recursive || directory?.expanded == true || query.isNotEmpty())) {
                directory?.entries?.forEach { child ->
                    collect(joinProjectPath(path, child.name), child.name, depth + 1, child.directory, child)
                }
            }
            if (size == index + 1 && path.isNotEmpty() && !path.contains(query, ignoreCase = true)) {
                removeAt(index)
            }
        }
        collect("", name, 0, true)
    }

    fun open(path: String, onOpened: (HollowIdeOpenFile) -> Unit = {}) {
        loadFile(path) { file, error ->
            if (file != null) {
                openTab(file, true)
                onOpened(file)
            } else if (error != null && error != RemoteProjectError.DISCONNECTED) notifyRemoteProjectError(error)
        }
    }

    fun openInBackground(path: String, completed: (Boolean) -> Unit) {
        loadFile(path) { file, _ ->
            if (file != null) openTab(file, false)
            completed(file != null)
        }
    }

    private fun loadFile(path: String, completed: (HollowIdeOpenFile?, RemoteProjectError?) -> Unit) {
        if (projectName == null) {
            completed(null, RemoteProjectError.DISCONNECTED)
            return
        }
        val project = analysis ?: RemoteProjectAnalysis(RemoteProjectConnection.session, analysisChanged).also { analysis = it }
        val session = project.session
        model.files.values.firstOrNull { it.remote?.session == session && it.remote.path == path }?.let {
            refreshFile(it)
            completed(it, null)
            return
        }
        pendingReads[path]?.let { callbacks ->
            callbacks += completed
            return
        }
        val callbacks = mutableListOf(completed)
        pendingReads[path] = callbacks
        RemoteProjectConnection.read(path) { snapshot, error ->
            if (pendingReads[path] !== callbacks) return@read
            pendingReads.remove(path)
            if (snapshot == null) {
                callbacks.forEach { it(null, error ?: RemoteProjectError.IO) }
            } else {
                val identity = "remote-project://$session/${++nextTabId}/$path"
                val remote = RemoteProjectDocument(session, path, snapshot.revision)
                val file = model.openRemote(identity, snapshot.bytes, remote, project, ::save)
                callbacks.forEach { it(file, if (file == null) RemoteProjectError.UNSUPPORTED else null) }
            }
        }
    }

    fun showServerVersion(file: HollowIdeOpenFile) {
        val remote = file.remote ?: return
        val text = remote.conflict?.text(remote.path) ?: return
        openTab(model.openReadOnly(
            "remote-project://${remote.session}/server-version/${remote.path}", text, remote.path, file.analysisProject,
        ), true)
    }

    fun openDefinition(project: RemoteProjectAnalysis, path: String, onOpened: (HollowIdeOpenFile) -> Unit) {
        if (analysis !== project || projectName == null) {
            notifyRemoteProjectError(RemoteProjectError.DISCONNECTED)
            return
        }
        open(path, onOpened)
    }

    fun mutate(command: RemoteProjectCommand, completed: () -> Unit = {}) {
        RemoteProjectConnection.request(command) { reply ->
            when (reply) {
                RemoteProjectReply.Done -> completed()
                is RemoteProjectReply.Failure -> notifyRemoteProjectError(reply.error)
                else -> Unit
            }
        }
    }

    fun refreshFile(file: HollowIdeOpenFile) {
        val remote = file.remote ?: return
        if (!remote.online) return
        if (remote.refreshing || remote.saving) {
            remote.refreshAgain = true
            return
        }
        remote.refreshAgain = false
        remote.refreshing = true
        val requestedPath = remote.path
        RemoteProjectConnection.read(requestedPath, priority = true) { snapshot, error ->
            remote.refreshing = false
            if (remote.path == requestedPath && model.files[file.path] === file) {
                when {
                    snapshot != null -> remote.receive(file, snapshot)

                    error != null -> {
                        if (error == RemoteProjectError.MISSING) {
                            remote.missing = true
                            remote.conflict = null
                        }
                        remote.error = error
                    }

                    else -> Unit
                }
            }
            if (remote.refreshAgain) refreshFile(file)
            else if (remote.saveAgain && remote.writable) save(file)
        }
    }

    private fun save(file: HollowIdeOpenFile): Boolean {
        val remote = file.remote ?: return false
        if (file.readOnly || model.files[file.path] !== file) return false
        if (!file.hasUnsavedChanges) {
            remote.saveAgain = false
            return true
        }
        if (remote.saving || remote.refreshing) {
            remote.saveAgain = true
            return false
        }
        remote.saveAgain = false
        if (!remote.writable) return false
        val bytes = try {
            file.encode().copyOf()
        } catch (failure: Exception) {
            HollowEngine.LOGGER.error("Could not encode server file {}", remote.path, failure)
            remote.error = RemoteProjectError.IO
            return false
        }
        if (bytes.size > RemoteProjectFileLimit) {
            remote.error = RemoteProjectError.TOO_LARGE
            return false
        }
        val path = remote.path
        val revision = remote.revision
        remote.saving = true
        remote.error = null

        fun chunk(offset: Int) {
            val end = minOf(offset + RemoteProjectChunkSize, bytes.size)
            val command =
                RemoteProjectCommand.SaveChunk(path, revision, offset, bytes.size, bytes.copyOfRange(offset, end))
            RemoteProjectConnection.request(command, priority = offset > 0) { reply ->
                when (reply) {
                    is RemoteProjectReply.Uploading -> if (reply.nextOffset == end && end < bytes.size) {
                        chunk(end)
                        return@request
                    } else remote.error = RemoteProjectError.IO

                    is RemoteProjectReply.Saved -> {
                        remote.revision = reply.revision
                        runCatching { file.markSavedIfContent(bytes) }.onFailure { failure ->
                            file.markDirty()
                            HollowEngine.LOGGER.error("Could not compare contents of server file {}", path, failure)
                        }
                        invalidateSources(path)
                        tabChanged(file)
                        if (path == ProjectProperties.PATH) RemoteProjectConnection.refreshProjectName()
                    }

                    is RemoteProjectReply.Failure -> {
                        remote.error = reply.error
                        if (reply.error == RemoteProjectError.CONFLICT || reply.error == RemoteProjectError.MISSING) {
                            remote.refreshAgain = true
                        }
                    }

                    else -> remote.error = RemoteProjectError.IO
                }
                remote.saving = false
                if (remote.refreshAgain) refreshFile(file)
                else if (reply is RemoteProjectReply.Saved && remote.saveAgain) save(file)
            }
        }
        chunk(0)
        return false
    }

    private fun changed(change: RemoteProjectChange) {
        val path = change.path
        val destination = change.destination
        invalidateSources(*listOfNotNull(path, destination).toTypedArray())
        if (projectPathContains(path, ProjectProperties.PATH) || destination?.let {
                projectPathContains(
                    it,
                    ProjectProperties.PATH
                )
            } == true) RemoteProjectConnection.refreshProjectName()
        if (change.kind == RemoteProjectChange.Kind.SAVED) {
            refreshDirectory(projectPathParent(path))
        } else {
            directories.keys.filter { projectPathContains(path, it) }.forEach(directories::remove)
            if (change.kind != RemoteProjectChange.Kind.CREATED && projectPathContains(path, selectedPath)) {
                selectedPath = destination?.plus(selectedPath.removePrefix(path)) ?: projectPathParent(path)
            }
            listOfNotNull(projectPathParent(path), destination?.let(::projectPathParent)).distinct()
                .forEach(::refreshDirectory)
        }
        model.files.values.toList().forEach { file ->
            val remote = file.remote?.takeIf { it.online } ?: return@forEach
            when {
                change.kind == RemoteProjectChange.Kind.SAVED && remote.path == path -> refreshFile(file)
                projectPathContains(path, remote.path) && destination != null -> {
                    remote.path = destination + remote.path.removePrefix(path)
                    tabChanged(file)
                    refreshFile(file)
                }

                projectPathContains(path, remote.path) && change.kind == RemoteProjectChange.Kind.DELETED -> {
                    remote.missing = true
                    remote.conflict = null
                }

                projectPathContains(
                    path,
                    remote.path
                ) && change.kind == RemoteProjectChange.Kind.CREATED -> refreshFile(file)
            }
        }
    }

    private fun invalidateSources(vararg paths: String) {
        if (paths.any { path ->
                projectPathContains(path, ProjectProperties.PATH) || projectPathContains(path, "assets") ||
                    projectPathContains("assets", path) || projectPathContains(path, ProjectScriptSource.SCRIPTS_DIRECTORY) ||
                    projectPathContains(ProjectScriptSource.SCRIPTS_DIRECTORY, path)
            }) {
            invalidateAnalysis(*paths)
        }
    }

    private fun invalidateAnalysis(vararg paths: String) {
        analysis?.invalidate(*paths)
        analysisChanged()
    }

    private fun refreshDirectory(path: String) {
        val directory = directories[path] ?: return
        directory.loaded = false
        if (!directory.expanded && !recursive) return
        if (directory.loading) directory.refreshAgain = true else load(path, directory)
    }

    private fun load(path: String, directory: Directory) {
        val entries = mutableListOf<RemoteProjectEntry>()
        directory.loading = true
        fun page(after: String?) {
            RemoteProjectConnection.request(RemoteProjectCommand.ListDirectory(path, after)) { reply ->
                if (directories[path] !== directory) {
                    finishIndex(directory)
                    return@request
                }
                if (reply is RemoteProjectReply.Directory) {
                    entries.addAll(reply.entries)
                    if (reply.next != null && (recursive || directory.expanded) && !directory.refreshAgain) {
                        page(reply.next)
                        return@request
                    }
                    if (reply.next == null) {
                        directory.entries =
                            entries.sortedWith(compareBy({ !it.directory }, { it.name.lowercase() }, { it.name }))
                        directory.loaded = true
                        if (recursive) queueChildren(path, directory)
                    }
                } else if (reply is RemoteProjectReply.Failure && reply.error != RemoteProjectError.DISCONNECTED) {
                    notifyRemoteProjectError(reply.error)
                }
                directory.loading = false
                if (directory.refreshAgain) {
                    directory.refreshAgain = false
                    refreshDirectory(path)
                }
                if (!directory.loading) finishIndex(directory)
            }
        }
        page(null)
    }

    private fun finishIndex(directory: Directory) {
        if (indexing === directory) indexing = null
        advanceIndex()
    }

    private fun reset() {
        indexing = null
        indexRecursively(false)
        selected = false
        selectedPath = ""
        directories.clear()
        val cancelledReads = pendingReads.values.flatten()
        pendingReads.clear()
        val previous = analysis
        previous?.close()
        analysis = null
        analysisChanged()
        if (previous != null) {
            model.files.values.toList().filter { it.analysisProject === previous && !it.hasUnsavedChanges }
                .forEach(model::removeFile)
        }
        cancelledReads.forEach { it(null, RemoteProjectError.DISCONNECTED) }
    }

    data class Node(
        val path: String,
        val label: String,
        val depth: Int,
        val directory: Boolean,
        val expanded: Boolean,
        val info: RemoteProjectEntry? = null,
    ) {
        val parent: String get() = if (directory) path else projectPathParent(path)
    }

    private class Directory {
        var entries by mutableStateOf<List<RemoteProjectEntry>>(emptyList())
        var expanded by mutableStateOf(false)
        var loading = false
        var loaded = false
        var refreshAgain = false
    }
}

internal fun RemoteProjectError.message(): String {
    val key = "hollowengine.gui.ide.remote.error.${name.lowercase()}"
    return if (this == RemoteProjectError.TOO_LARGE) key.lang(RemoteProjectFileLimit / (1024 * 1024)) else key.lang
}

internal fun notifyRemoteProjectError(error: RemoteProjectError) = HollowNotifications.error(error.message())

internal fun RemoteProjectFile.text(path: String): String? {
    if (!bytes.isProbablyText()) return null
    if (path == ProjectProperties.PATH) return bytes.toString(Charsets.ISO_8859_1)
    return try {
        bytes.decodeToString(throwOnInvalidSequence = true)
    } catch (_: CharacterCodingException) {
        null
    }
}
