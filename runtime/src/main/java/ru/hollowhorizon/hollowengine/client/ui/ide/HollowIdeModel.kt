package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderMaterials
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectAnalysis
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectDocument
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.client.ui.notification.HollowNotifications
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeReveal
import ru.hollowhorizon.hollowengine.client.utils.IconHelper
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.coroutines.coroutineScope
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import ru.hollowhorizon.hollowengine.common.scripting.ide.SourceDocumentPath
import java.io.File
import java.nio.ByteBuffer
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.CREATE_NEW
import java.nio.file.StandardOpenOption.WRITE
import kotlin.time.Duration.Companion.milliseconds
import ru.hollowhorizon.hollowengine.generated.Lang

private const val AutoSaveDelayMillis = 900L

internal class HollowIdeModel(
    private val fileTypes: HollowIdeFileTypeRegistry,
    val tree: HollowIdeFileTree = HollowIdeFileTree(),
) {
    val files = mutableStateMapOf<String, HollowIdeOpenFile>()
    var onFileRemoved: ((String) -> Unit)? = null
    val selectedTreePaths = mutableStateListOf<String>()
    var selectedTreePath by mutableStateOf("")
        private set

    /** A path the tree should scroll to, set by [revealPath] and dropped once the tree has done it. */
    var treeReveal by mutableStateOf<UiTreeReveal?>(null)
    private var revealRevision = 0
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pasteMutex = Mutex()
    private val pendingSaves = mutableMapOf<String, Job>()

    fun treeItem(node: HollowIdeFileNode, rootLabel: String): UiTreeItem<HollowIdeFileNode> =
        UiTreeItem(
            id = treeItemId(node.path),
            label = if (node.path.isEmpty()) rootLabel else node.name,
            depth = node.depth,
            payload = node,
            icon = (if (node.isDirectory) null else fileTypes.iconForPath(node.path))
                ?: IconHelper.forPath(node.path, node.isDirectory, node.expanded).toString(),
            hasChildren = node.hasChildren,
            expanded = node.expanded,
            tags = if (node.isVirtual) listOf("virtual-file") else emptyList(),
        )

    fun select(node: HollowIdeFileNode, additive: Boolean = false) {
        selectPath(node.path, additive)
    }

    fun focusSelection(node: HollowIdeFileNode) {
        selectedTreePath = node.path
        if (node.path !in selectedTreePaths) {
            selectedTreePaths.clear()
            selectedTreePaths += node.path
        }
    }

    fun selectPath(path: String, additive: Boolean = false) {
        selectedTreePath = path
        if (additive) {
            if (path in selectedTreePaths) selectedTreePaths.remove(path) else selectedTreePaths += path
        } else {
            selectedTreePaths.clear()
            selectedTreePaths += path
        }
    }

    fun toggle(node: HollowIdeFileNode, additive: Boolean = false) {
        select(node, additive)
        tree.toggle(node.path)
    }

    fun revealPath(path: String) {
        tree.expandTo(path)
        selectPath(path)
        treeReveal = UiTreeReveal(treeItemId(path), ++revealRevision)
    }

    private fun treeItemId(path: String): String = "project:$path"

    fun open(node: HollowIdeFileNode, additive: Boolean = false): HollowIdeOpenResult {
        select(node, additive)
        if (node.isDirectory) {
            tree.toggle(node.path)
            return HollowIdeOpenResult.Directory
        }
        if (node.hasChildren && !node.expanded) tree.toggle(node.path)
        return openFile(node.path)
    }

    fun openFile(path: String, selectInTree: Boolean = true): HollowIdeOpenResult {
        files[path]?.takeIf { it.remote != null }?.let { return HollowIdeOpenResult.File(it, created = false) }
        if (selectInTree) selectedTreePath = path
        files[path]?.takeIf { it.readOnly }?.let { return HollowIdeOpenResult.File(it, created = false) }
        SourceDocumentPath.parse(path)?.let(::readSourceDocument)
            ?.let { return HollowIdeOpenResult.File(openReadOnly(path, it), created = true) }
        if (HollowIdeVirtualSubfiles.isVirtualSubfilePath(path)) {
            return openVirtualClip(path)
        }
        if (path.isVirtualIdePath()) return HollowIdeOpenResult.Unsupported
        val file = runCatching { path.fromReadablePath() }.getOrNull() ?: return HollowIdeOpenResult.Unsupported
        if (!file.isFile) return HollowIdeOpenResult.Unsupported
        if (file.isExtractedScript()) {
            val created = path !in files
            return HollowIdeOpenResult.File(openReadOnly(path, file.readText()), created)
        }
        files[path]?.let { opened ->
            if (opened.fileSync != null) refreshExternalFile(opened)
            else if (!opened.dirty && opened.type.requiresContent) opened.refresh(file.readBytes())
            return HollowIdeOpenResult.File(opened, created = false)
        }
        val opened = runCatching {
            fileTypes.open(path, file::readBytes)?.also { opened ->
                opened.attachSaveHandler { save(path) }
            }
        }.getOrNull() ?: return HollowIdeOpenResult.Unsupported
        files[path] = opened
        observeAutosave(opened)
        return HollowIdeOpenResult.File(opened, created = true)
    }

    fun openReadOnly(
        path: String,
        text: String,
        remoteSourcePath: String? = null,
        analysisProject: RemoteProjectAnalysis? = null,
    ): HollowIdeOpenFile {
        files[path]?.let { opened ->
            if (opened.textOrNull != null) {
                opened.refreshReadOnly(text)
                return opened
            }
            files.remove(path)
            opened.close()
        }
        val textType = requireNotNull(fileTypes.find(BuiltinTextFileTypeId)) {
            "The built-in text file type is not registered"
        }
        return HollowIdeOpenFile(
            path, textType, HollowIdeTextDocument(text, readOnly = true),
            remoteSourcePath = remoteSourcePath, analysisProject = analysisProject,
        ).also { opened ->
            opened.attachSaveHandler { save(path) }
            files[path] = opened
        }
    }

    fun openVirtual(path: String, typeId: String, bytes: ByteArray): HollowIdeOpenResult {
        files[path]?.let { opened ->
            if (!opened.dirty) opened.refresh(bytes)
            return HollowIdeOpenResult.File(opened, created = false)
        }
        val type = fileTypes.find(typeId) ?: return HollowIdeOpenResult.Unsupported
        val opened = runCatching { type.open(path, bytes) }.getOrNull() ?: return HollowIdeOpenResult.Unsupported
        if (!opened.readOnly) {
            opened.close()
            return HollowIdeOpenResult.Unsupported
        }
        files[path] = opened
        return HollowIdeOpenResult.File(opened, created = true)
    }

    private fun openVirtualClip(path: String): HollowIdeOpenResult {
        files[path]?.let { return HollowIdeOpenResult.File(it, created = false) }
        val bytes = HollowIdeVirtualSubfiles.readVirtualAnimationBytes(path) ?: return HollowIdeOpenResult.Unsupported
        val type = fileTypes.find("anim") ?: return HollowIdeOpenResult.Unsupported
        val opened = HollowIdeOpenFile(path, type, HollowIdeAnimationDocument(bytes, locked = true), bytes)
        files[path] = opened
        return HollowIdeOpenResult.File(opened, created = true)
    }

    fun updateText(path: String, text: String) {
        val file = files[path]?.takeUnless { it.readOnly } ?: return
        file.update(text)
        scheduleSave(path)
    }

    fun openRemote(
        path: String,
        bytes: ByteArray,
        remote: RemoteProjectDocument,
        analysisProject: RemoteProjectAnalysis,
        save: (HollowIdeOpenFile) -> Boolean,
    ): HollowIdeOpenFile? {
        val opened = runCatching {
            fileTypes.open(remote.path, { bytes }) { type, content ->
                HollowIdeOpenFile(
                    path, type, type.load(remote.path, content), bytes, remote, analysisProject = analysisProject,
                )
            }
        }.onFailure { HollowEngine.LOGGER.error("Could not open server file {}", remote.path, it) }.getOrNull()
            ?: return null
        opened.attachSaveHandler { !opened.readOnly && save(opened) }
        files[path] = opened
        return opened
    }

    internal fun removeFile(file: HollowIdeOpenFile) {
        if (files[file.path] !== file) return
        pendingSaves.remove(file.path)?.cancel()
        files.remove(file.path)
        file.close()
        onFileRemoved?.invoke(file.path)
    }

    fun save(path: String): Boolean {
        val file = files[path]?.takeUnless { it.readOnly } ?: return false
        if (file.remote != null) return file.save()
        pendingSaves.remove(path)?.cancel()
        val saved = runCatching {
            val sync = file.fileSync
            val snapshot = file.document.autosaveSnapshot()
            if (sync != null) {
                if (snapshot != null) sync.invalidatePendingSaves()
                if (refreshExternalFile(file)) return@runCatching false
                if (!file.dirty && !file.autosaveInFlight) return@runCatching true
                val bytes = snapshot?.encode() ?: file.encode()
                if (!sync.save(bytes, sync.revision())) {
                    refreshExternalFile(file)
                    return@runCatching false
                }
                if (snapshot == null) file.markSaved() else file.markSaved(snapshot, bytes)
            } else {
                writeIdeFile(path.fromReadablePath().toPath(), file.encode())
                file.markSaved()
            }
            true
        }.onFailure { error ->
            HollowEngine.LOGGER.error("Could not save {}", path, error)
            HollowNotifications.error(Lang.Hollowengine.Gui.Ide.File.SAVE_FAILED.lang.format(path.substringAfterLast('/')))
        }.getOrDefault(false)
        if (!saved) return false
        tree.refresh()
        return true
    }

    fun selectedOr(path: String): List<String> =
        if (path in selectedTreePaths) selectedTreePaths.toList() else listOf(path)

    /**
     * Writes [bytes] to [path] unless something is already there.
     */
    fun createIfMissing(path: String, bytes: ByteArray): Boolean {
        val file = path.fromReadablePath()
        if (file.isFile) return true

        return runCatching {
            file.parentFile?.mkdirs()
            writeIdeFile(file.toPath(), bytes)
            tree.refresh()
        }.isSuccess
    }

    fun createFile(parentPath: String, name: String, content: String = ""): HollowIdeFileOperationResult =
        createFile(targetDirectory(parentPath), name) { content.toByteArray(Charsets.UTF_8) }

    fun createFileInDirectory(
        directory: String,
        name: String,
        content: (String) -> ByteArray,
    ): HollowIdeFileOperationResult = createFile(directory.fromReadablePath(), name, content)

    private fun createFile(parent: File, name: String, content: (String) -> ByteArray): HollowIdeFileOperationResult {
        val cleanName = name.trim().replace('\\', '/').trim('/')
        if (cleanName.isBlank()) return HollowIdeFileOperationResult.InvalidName
        val target = runCatching {
            parent.resolve(cleanName).toPath().normalizeInsideRoot()
        }.getOrNull() ?: return HollowIdeFileOperationResult.InvalidName
        if (Files.exists(target)) return HollowIdeFileOperationResult.AlreadyExists
        val outcome = runCatching {
            Files.createDirectories(target.parent)
            writeIdeFile(target, content(target.fileName.toString()))
            bindCompanionAnimationOwner(target)
            HollowIdeFileOperationResult.Success
        }.getOrElse { error ->
            if (error is FileAlreadyExistsException) return HollowIdeFileOperationResult.AlreadyExists
            HollowEngine.LOGGER.error("Could not create {}", target, error)
            return HollowIdeFileOperationResult.NotFound
        }
        val createdPath = target.toReadablePathInsideRoot()
        if (ShaderMaterials.isGraph(createdPath)) EditorAssetRegistry.onLocalFileSaved(createdPath)
        tree.refresh()
        if (CompanionMeta.isInsideCompanionFolder(createdPath)) tree.expandTo(createdPath)
        selectPath(createdPath)
        return outcome
    }

    /** Only an existing hide marker may be replaced when importing a resource. */
    fun importResource(path: String, bytes: ByteArray, replaceMarker: Boolean = false): HollowIdeFileOperationResult {
        val target = path.toPathInsideRoot() ?: return HollowIdeFileOperationResult.InvalidName
        if (files[path]?.hasUnsavedChanges == true) return HollowIdeFileOperationResult.AlreadyExists
        return runCatching {
            Files.createDirectories(target.parent)
            if (replaceMarker) {
                Files.newByteChannel(target, WRITE).use { channel ->
                    if (channel.size() != 0L) return HollowIdeFileOperationResult.AlreadyExists
                    val buffer = ByteBuffer.wrap(bytes)
                    while (buffer.hasRemaining()) channel.write(buffer)
                }
            } else {
                Files.write(target, bytes, CREATE_NEW)
            }
            pendingSaves.remove(path)?.cancel()
            files.remove(path)?.close()
            onFileRemoved?.invoke(path)
            if (ShaderMaterials.isGraph(path)) EditorAssetRegistry.onLocalFileSaved(path)
            tree.refresh()
            revealPath(path)
            HollowIdeFileOperationResult.Success
        }.onFailure { error ->
            HollowEngine.LOGGER.warn("Could not import resource into project file '{}'", path, error)
        }.getOrDefault(HollowIdeFileOperationResult.NotFound)
    }

    /** Creates (if missing) and opens a starter `sounds.json` inside [dirPath], for the sounds editor. */
    fun createSoundsFile(dirPath: String): HollowIdeOpenResult {
        val directory = targetDirectory(dirPath)
        val target = File(directory, "sounds.json")
        if (!target.exists()) {
            target.parentFile?.mkdirs()
            target.writeText("{\n}\n")
        }
        tree.refresh()
        val readablePath = if (dirPath.isBlank()) "sounds.json" else "$dirPath/sounds.json"
        selectPath(readablePath)
        return openFile(readablePath)
    }

    fun createFolder(parentPath: String, name: String): HollowIdeFileOperationResult {
        val cleanName = name.trim().replace('\\', '/').trim('/')
        if (cleanName.isBlank()) return HollowIdeFileOperationResult.InvalidName
        val parent = targetDirectory(parentPath)
        val target =
            parent.resolve(cleanName).toPath().normalizeInsideRoot() ?: return HollowIdeFileOperationResult.InvalidName
        if (Files.exists(target)) return HollowIdeFileOperationResult.AlreadyExists
        Files.createDirectories(target)
        tree.refresh()
        selectPath(target.toReadablePathInsideRoot())
        return HollowIdeFileOperationResult.Success
    }

    fun rename(path: String, newName: String): HollowIdeFileOperationResult {
        if (path.isVirtualIdePath()) return HollowIdeFileOperationResult.InvalidName
        val cleanName = newName.trim()
        if (cleanName.isBlank() || cleanName.any { it == '/' || it == '\\' }) return HollowIdeFileOperationResult.InvalidName
        val source = path.toPathInsideRoot() ?: return HollowIdeFileOperationResult.NotFound
        if (!Files.exists(source)) return HollowIdeFileOperationResult.NotFound
        val target =
            source.parent.resolve(cleanName).normalizeInsideRoot() ?: return HollowIdeFileOperationResult.InvalidName
        if (Files.exists(target)) return HollowIdeFileOperationResult.AlreadyExists
        val companionSource =
            if (Files.isRegularFile(source)) CompanionMeta.companionFolder(source).takeIf(Files::isDirectory) else null
        val companionTarget = companionSource?.let { CompanionMeta.companionFolder(target).normalizeInsideRoot() }
        if (companionTarget != null && Files.exists(companionTarget)) return HollowIdeFileOperationResult.AlreadyExists
        val opened = files[path]
        if (opened?.needsSave == true && !save(path)) return HollowIdeFileOperationResult.NotFound
        val companionReadable = companionSource?.toReadablePathInsideRoot()
        val affectedPaths = listOfNotNull(path, companionReadable)
        val children = openFilesUnder(affectedPaths).filter { it !== opened }
        if (!saveModifiedFiles(children.filter { it.documentAutosave != null }.map { it.path })) {
            return HollowIdeFileOperationResult.NotFound
        }
        Files.move(source, target)
        if (companionSource != null && companionTarget != null) {
            Files.move(companionSource, companionTarget)
        }
        children.forEach { closeFile(it.path) }
        val targetPath = target.toReadablePathInsideRoot()
        EditorAssetRegistry.onLocalFileRemoved(path)
        EditorAssetRegistry.onLocalFileSaved(targetPath)
        if (Files.isDirectory(target) || companionSource != null) ShaderMaterials.refreshProject()
        files.remove(path)
        onFileRemoved?.invoke(path)
        if (opened != null) {
            opened.close()
            runCatching {
                fileTypes.open(targetPath) { Files.readAllBytes(target) }?.also { reopened ->
                    reopened.attachSaveHandler { save(targetPath) }
                }
            }.getOrNull()?.let {
                files[targetPath] = it
                observeAutosave(it)
            }
        }
        tree.refresh()
        selectPath(targetPath)
        return HollowIdeFileOperationResult.Success
    }

    fun delete(paths: List<String>): HollowIdeFileOperationResult {
        val rawTargets =
            paths.filterNot(String::isVirtualIdePath).mapNotNull { it.toPathInsideRoot() }.filter { Files.exists(it) }
                .filterNot { it == DirectoryManager.HOLLOW_ENGINE }
        val expanded = buildList {
            for (target in rawTargets) {
                add(target)
                if (Files.isRegularFile(target)) {
                    CompanionMeta.companionFolder(target).takeIf(Files::isDirectory)?.let(::add)
                }
            }
        }
        val targets = expanded.withoutNestedChildren()
        if (targets.isEmpty()) return HollowIdeFileOperationResult.NotFound
        val removedReadable = targets.map { it.toReadablePathInsideRoot() }
        val removed = openFilesUnder(removedReadable)
        removed.forEach { file ->
            pendingSaves.remove(file.path)?.cancel()
            file.fileSync?.invalidatePendingSaves()
        }
        val directory = targets.any(Files::isDirectory)
        targets.forEach { path ->
            path.deleteTree()
            EditorAssetRegistry.onLocalFileRemoved(path.toReadablePathInsideRoot())
        }
        if (directory) ShaderMaterials.refreshProject()
        removed.forEach { closeFile(it.path) }
        tree.refresh()
        selectedTreePaths.clear()
        selectedTreePath = ""
        return HollowIdeFileOperationResult.Success
    }

    fun copyToClipboard(paths: List<String>, cut: Boolean = false): HollowIdeFileOperationResult {
        val files = exportFiles(paths)
        if (files.isEmpty()) return HollowIdeFileOperationResult.NotFound
        return if (HollowIdeFileClipboard.set(files, cut)) HollowIdeFileOperationResult.Success
        else HollowIdeFileOperationResult.NotFound
    }

    /** Flush edited documents before another application can move their files away. */
    fun exportFiles(paths: List<String>): List<File> {
        val physical = paths.filterNot(String::isVirtualIdePath)
        saveModifiedFiles(openFilesUnder(physical).map { it.path })
        return physical.mapNotNull { it.toPathInsideRoot() }.withoutNestedChildren().map { it.toFile() }
            .filter { it.exists() }
    }

    /**
     * Closes every editor under [directories] without saving, for files about to be replaced from
     * outside; a pending autosave would otherwise write the old text back afterwards.
     */
    fun discardFilesUnder(directories: List<String>) {
        openFilesUnder(directories).forEach { closeFile(it.path) }
    }

    private fun openFilesUnder(paths: List<String>): List<HollowIdeOpenFile> =
        files.values.filter { file -> paths.any { file.path == it || file.path.startsWith("$it/") } }

    private fun closeFile(path: String) {
        pendingSaves.remove(path)?.cancel()
        files.remove(path)?.close()
        onFileRemoved?.invoke(path)
    }

    /** Reads every open file without unsaved edits again from disk. */
    fun rereadUnchangedFiles() {
        files.values.toList().filter { !it.dirty && !it.readOnly && !it.virtual && it.type.requiresContent }
            .forEach { file ->
                val source = file.path.fromReadablePath()
                if (!source.isFile) return@forEach
                runCatching {
                    if (file.fileSync != null) refreshExternalFile(file)
                    else file.refresh(source.readBytes())
                }.onFailure {
                    HollowEngine.LOGGER.warn("Could not read '{}' again: {}", file.path, it.message)
                }
            }
    }

    /** Reconcile on a file notification or on return from another application. */
    fun refreshExternalFiles() {
        tree.refresh()
        ShaderMaterials.refreshProject()
        files.values.toList().filter { it.fileSync != null }.forEach { file ->
            if (!file.path.fromReadablePath().isFile) return@forEach
            runCatching { refreshExternalFile(file) }.onFailure { error ->
                HollowEngine.LOGGER.warn("Could not reload IDE file '{}'", file.path, error)
            }
        }
        files.values.toList().filter { !it.readOnly && !it.virtual && !it.path.fromReadablePath().exists() }
            .forEach { file ->
                pendingSaves.remove(file.path)?.cancel()
                if (!file.dirty) {
                    files.remove(file.path)?.close()
                    onFileRemoved?.invoke(file.path)
                }
            }
        selectedTreePaths.removeAll { !it.fromReadablePath().exists() }
        if (selectedTreePath !in selectedTreePaths) selectedTreePath = selectedTreePaths.lastOrNull().orEmpty()
    }

    /** Moves [paths] into the folder [targetPath] names (or the folder holding it, for a file). */
    fun moveInto(paths: List<String>, targetPath: String): HollowIdeFileOperationResult {
        val targetDir = targetDirectory(targetPath).toPath().normalizeInsideRoot()
            ?: return HollowIdeFileOperationResult.InvalidName
        val sources =
            paths.filterNot(String::isVirtualIdePath).mapNotNull { it.toPathInsideRoot() }.filter { Files.exists(it) }
        if (sources.isEmpty()) return HollowIdeFileOperationResult.NotFound
        Files.createDirectories(targetDir)

        var moved = 0
        var lastDestination: String? = null
        sources.forEach { source ->
            if (source.parent == targetDir || targetDir.swallowedBy(source)) return@forEach
            val destination = uniqueDestination(targetDir, source.fileName.toString())
            val companionSource = if (Files.isRegularFile(source)) CompanionMeta.companionFolder(source)
                .takeIf(Files::isDirectory) else null
            val companionDestination =
                companionSource?.let { CompanionMeta.companionFolder(destination).normalizeInsideRoot() }
            val openPaths = listOfNotNull(
                source.toReadablePathInsideRoot(),
                companionSource?.toReadablePathInsideRoot(),
            )
            val affected = openFilesUnder(openPaths)
            if (!saveModifiedFiles(affected.filter { it.documentAutosave != null }.map { it.path })) return@forEach
            runCatching {
                Files.move(source, destination)
                if (companionSource != null && companionDestination != null && !Files.exists(companionDestination)) {
                    Files.move(companionSource, companionDestination)
                }
            }.onSuccess {
                moved++
                bindCompanionAnimationOwner(destination)
                val destPath = destination.toReadablePathInsideRoot()
                lastDestination = destPath
                EditorAssetRegistry.onLocalFileRemoved(source.toReadablePathInsideRoot())
                EditorAssetRegistry.onLocalFileSaved(destPath)
                if (Files.isDirectory(destination) || companionSource != null) ShaderMaterials.refreshProject()
                affected.forEach { closeFile(it.path) }
            }
        }
        if (moved == 0) return HollowIdeFileOperationResult.InvalidName
        tree.refresh()
        val revealTarget = lastDestination?.takeIf(CompanionMeta::isInsideCompanionFolder)
        if (revealTarget != null) {
            tree.expandTo(revealTarget)
            selectPath(revealTarget)
        } else {
            selectPath(targetDir.toReadablePathInsideRoot())
        }
        return HollowIdeFileOperationResult.Success
    }

    fun pasteIntoAsync(
        targetPath: String,
        onComplete: (HollowIdeFileOperationResult) -> Unit,
    ) = transferIntoAsync(targetPath, HollowIdeFileClipboard::pasteInto, onComplete)

    fun importFilesAsync(
        files: List<File>,
        targetPath: String,
        onComplete: (HollowIdeFileOperationResult) -> Unit,
    ) = transferIntoAsync(targetPath, { HollowIdeFileClipboard.importFiles(files, it) }, onComplete)

    private fun transferIntoAsync(
        targetPath: String,
        transfer: (Path) -> Boolean,
        onComplete: (HollowIdeFileOperationResult) -> Unit,
    ) {
        val targetDir = targetDirectory(targetPath).toPath().normalizeInsideRoot()
        if (targetDir == null) {
            onComplete(HollowIdeFileOperationResult.InvalidName)
            return
        }
        ioScope.launch {
            val result = pasteMutex.withLock {
                runCatching {
                    Files.createDirectories(targetDir)
                    if (transfer(targetDir)) {
                        if (CompanionMeta.isCompanionFolderName(targetDir.fileName?.toString().orEmpty())) {
                            runCatching {
                                Files.list(targetDir).use { stream ->
                                    stream.forEach { bindCompanionAnimationOwner(it) }
                                }
                            }
                        }
                        HollowIdeFileOperationResult.Success
                    } else {
                        HollowIdeFileOperationResult.NotFound
                    }
                }.onFailure { error ->
                    HollowEngine.LOGGER.warn("Could not paste clipboard contents into '{}'", targetDir, error)
                }.getOrDefault(HollowIdeFileOperationResult.NotFound)
            }
            Minecraft.getInstance().execute {
                if (result == HollowIdeFileOperationResult.Success) {
                    tree.refresh()
                    ShaderMaterials.refreshProject()
                }
                onComplete(result)
            }
        }
    }

    fun saveAll(): Int {
        var count = 0
        files.values.forEach { file ->
            if (file.needsSave && save(file.path)) count++
        }
        return count
    }

    internal fun saveModifiedFiles(paths: Iterable<String>): Boolean {
        var allSaved = true
        for (path in paths) {
            val file = files[path] ?: continue
            if (!file.needsSave) continue
            if (!save(path)) allSaved = false
        }
        return allSaved
    }

    fun flushDocumentAutosaves() =
        saveModifiedFiles(files.values.filter {
            it.documentAutosave != null && it.needsSave && it.document.autosaveSnapshot() != null
        }.map { it.path })

    private fun observeAutosave(file: HollowIdeOpenFile) {
        val sync = file.fileSync ?: return
        if (file.textOrNull != null) return
        val client = Minecraft.getInstance()
        file.documentAutosave = client.coroutineScope.launch {
            snapshotFlow { if (file.dirty) file.document.autosaveSnapshot() else null }.collectLatest { snapshot ->
                if (snapshot == null) return@collectLatest
                val revision = sync.revision()
                withContext(Dispatchers.IO) { delay(AutoSaveDelayMillis.milliseconds) }
                val context = currentCoroutineContext()
                file.autosaveInFlight = true
                try {
                    withContext(NonCancellable) {
                        val (bytes, saved) = withContext(Dispatchers.IO) {
                            context.ensureActive()
                            val bytes = snapshot.encode()
                            bytes to sync.save(bytes, revision, context::ensureActive)
                        }
                        if (files[file.path] !== file) return@withContext
                        if (saved) {
                            if (sync.isCurrent(bytes)) file.markSaved(snapshot, bytes)
                        } else if (file.path.fromReadablePath().isFile) {
                            refreshExternalFile(file)
                        }
                        tree.refresh()
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    HollowEngine.LOGGER.error("Could not autosave IDE file '{}'", file.path, error)
                    HollowNotifications.error(Lang.Hollowengine.Gui.Ide.File.SAVE_FAILED.lang.format(file.title))
                } finally {
                    file.autosaveInFlight = false
                }
            }
        }
    }

    /** Saves and closes every file opened with [type], whose addon is unloading. */
    fun closeFilesUsing(type: HollowIdeFileType) {
        files.values.filter { file -> file.type === type }.map(HollowIdeOpenFile::path).forEach { path ->
            if (files[path]?.needsSave == true) save(path)
            closeFile(path)
        }
    }

    private fun scheduleSave(path: String) {
        val file = files[path]?.takeIf { it.dirty } ?: return
        val text = file.textOrNull ?: return
        val sync = file.textFileSync ?: return
        val bytes = file.encode()
        val revision = sync.revision()
        pendingSaves.remove(path)?.cancel()
        val job = ioScope.launch(start = CoroutineStart.LAZY) {
            delay(AutoSaveDelayMillis.milliseconds)
            val context = currentCoroutineContext()
            try {
                val saved = sync.save(bytes, revision, context::ensureActive)
                Minecraft.getInstance().execute {
                    if (files[path] !== file || pendingSaves[path] !== context[Job]) return@execute
                    pendingSaves.remove(path)
                    if (saved) file.markSavedIfText(text)
                    else runCatching { refreshExternalFile(file) }.onFailure { error ->
                        HollowEngine.LOGGER.warn("Could not reload IDE file '{}' after autosave", path, error)
                    }
                    tree.refresh()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                HollowEngine.LOGGER.warn("Could not autosave IDE file '{}'", path, error)
            }
        }
        pendingSaves[path] = job
        job.start()
    }

    /** Reloads [file] when it changed on disk; the change wins over unsaved edits, and the user is told they went. */
    private fun refreshExternalFile(file: HollowIdeOpenFile): Boolean {
        val unsaved = file.dirty
        val changed = file.reloadExternal()
        if (!changed) return false
        pendingSaves.remove(file.path)?.cancel()
        if (unsaved) HollowNotifications.warning(Lang.Hollowengine.Gui.Ide.File.EXTERNAL_CHANGE_DISCARDED.lang.format(file.title))
        return true
    }
}

internal sealed interface HollowIdeOpenResult {
    data object Directory : HollowIdeOpenResult
    data object Unsupported : HollowIdeOpenResult
    data class File(val file: HollowIdeOpenFile, val created: Boolean) : HollowIdeOpenResult
}
