package ru.hollowhorizon.hollowengine.client.ui.ide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetRegistry
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.fromReadablePath
import java.io.File
import java.nio.file.Files

internal class HollowIdeFileTree(
    private val resolveFile: (String) -> File = { it.fromReadablePath() },
    private val virtualChildrenProvider: (String) -> List<HollowIdeVirtualSubfiles.VirtualEntry> = HollowIdeVirtualSubfiles::listChildren,
    private val supportsVirtualChildren: (String) -> Boolean = HollowIdeVirtualSubfiles::supportsVirtualChildren,
) {
    val root = HollowIdeFileNode(
        name = "HollowEngine",
        path = "",
        depth = 0,
        isDirectory = true,
        resolveFile = resolveFile,
        virtualChildrenProvider = virtualChildrenProvider,
        supportsVirtualChildren = supportsVirtualChildren,
    ).apply {
        expanded = true
    }
    var revision by mutableStateOf(0L)
        private set

    init {
        refresh()
    }

    fun refresh() {
        root.refresh(root.expandedPaths())
        revision++
    }

    fun toggle(path: String) {
        val node = root.resolve(path) ?: return
        if (!node.hasChildren) return
        node.expanded = !node.expanded
        if (node.expanded) node.refresh()
    }

    /** Opens every folder (and companion parent file) on the way to [path] so the node is visible in the tree. */
    fun expandTo(path: String) {
        expandRoot()
        val ownerPath = CompanionMeta.ownerAssetPathOf(path)
        if (ownerPath != null) {
            expandPathSegments(ownerPath)
            val owner = root.resolve(ownerPath) ?: return
            if (owner.hasChildren && !owner.expanded) {
                owner.expanded = true
                owner.refresh()
            }
            val subRelative = path.removePrefix(CompanionMeta.companionFolderPath(ownerPath) + "/")
            expandUnder(owner, CompanionMeta.companionFolderPath(ownerPath), subRelative)
            return
        }
        expandPathSegments(path)
    }

    private fun expandPathSegments(path: String) {
        var node = root
        var prefix = ""
        for (segment in path.split('/')) {
            if (segment.isEmpty()) continue
            prefix = if (prefix.isEmpty()) segment else "$prefix/$segment"
            node = node.children.firstOrNull { it.path == prefix } ?: return
            if (node.hasChildren && !node.expanded) {
                node.expanded = true
                node.refresh()
            }
        }
    }

    private fun expandUnder(start: HollowIdeFileNode, basePrefix: String, relative: String) {
        var node = start
        var prefix = basePrefix
        for (segment in relative.split('/')) {
            if (segment.isEmpty()) continue
            prefix = "$prefix/$segment"
            node = node.children.firstOrNull { it.path == prefix } ?: return
            if (node.hasChildren && !node.expanded) {
                node.expanded = true
                node.refresh()
            }
        }
    }

    private fun expandRoot() {
        if (!root.expanded) toggle("")
    }

    fun snapshot(): List<HollowIdeFileNode> = root.searchSnapshot().flatten()

    fun visible(filter: String): List<HollowIdeFileNode> {
        val cleanFilter = filter.trim()
        if (cleanFilter.isEmpty()) return root.visible("")
        return root.searchSnapshot().visible(cleanFilter)
    }
}

internal class HollowIdeFileNode(
    val name: String,
    val path: String,
    val depth: Int,
    val isDirectory: Boolean,
    val isVirtual: Boolean = false,
    private var hasCompanionDirectory: Boolean = false,
    private var hasVirtualSubfiles: Boolean = false,
    private val resolveFile: (String) -> File = { it.fromReadablePath() },
    private val virtualChildrenProvider: (String) -> List<HollowIdeVirtualSubfiles.VirtualEntry> = HollowIdeVirtualSubfiles::listChildren,
    private val supportsVirtualChildren: (String) -> Boolean = HollowIdeVirtualSubfiles::supportsVirtualChildren,
) {
    val dropDirectoryPath: String = if (isDirectory) path else path.substringBeforeLast('/', "")
    val canAcceptCompanionDrop: Boolean =
        !isDirectory && !isVirtual && path.startsWith("assets/") && EditorAssetRegistry.supportsCompanionDir(path)
    val companionDropDirectoryPath: String =
        if (canAcceptCompanionDrop) CompanionMeta.companionFolderPath(path) else dropDirectoryPath
    val hasChildren: Boolean get() = isDirectory || hasCompanionDirectory || hasVirtualSubfiles
    val children = mutableStateListOf<HollowIdeFileNode>()
    var expanded by mutableStateOf(false)

    fun refresh(expandedPaths: Set<String> = expandedPaths()) {
        if (isVirtual) return
        if (isDirectory) {
            val files = resolveFile(path).listFiles().orEmpty()
            val siblingFileNames = files.asSequence().filter { it.isFile }.mapTo(HashSet()) { it.name.lowercase() }
            children.clear()
            children += files.filterNot { file ->
                isHiddenCompanionFolder(file, siblingFileNames)
            }.sortedWith(compareBy<File> { it.isFile }.thenBy { it.name.lowercase() }).map { file ->
                val childPath = if (path.isEmpty()) file.name else "$path/${file.name}"
                createChildNode(file, childPath, expandedPaths)
            }
            return
        }

        val file = resolveFile(path)
        val companionDir = CompanionMeta.companionFolder(file).takeIf { it.isDirectory }
        val visibleCompanion = companionDir?.let(::visibleCompanionEntries).orEmpty()
        hasCompanionDirectory = visibleCompanion.isNotEmpty()
        hasVirtualSubfiles = supportsVirtualChildren(path)
        children.clear()
        val companionPhysicalNames = HashSet<String>()
        if (companionDir != null && visibleCompanion.isNotEmpty()) {
            val companionPath = CompanionMeta.companionFolderPath(path)
            visibleCompanion.asSequence().filter { it.isFile }.mapTo(companionPhysicalNames) { it.name.lowercase() }
            children += visibleCompanion.map { entry ->
                createChildNode(entry, "$companionPath/${entry.name}", expandedPaths)
            }
        }
        if (hasVirtualSubfiles) {
            for (entry in virtualChildrenProvider(path)) {
                if (entry.name.lowercase() in companionPhysicalNames) continue
                children += HollowIdeFileNode(
                    name = entry.name,
                    path = entry.path,
                    depth = depth + 1,
                    isDirectory = false,
                    isVirtual = true,
                    resolveFile = resolveFile,
                    virtualChildrenProvider = virtualChildrenProvider,
                    supportsVirtualChildren = supportsVirtualChildren,
                )
            }
        }
        if (children.size > 1) {
            children.sortWith(compareBy<HollowIdeFileNode> { !it.isDirectory }.thenBy { it.name.lowercase() })
        }
    }

    fun expandedPaths(): Set<String> = buildSet {
        if (expanded) add(path)
        children.forEach { addAll(it.expandedPaths()) }
    }

    fun find(targetPath: String): HollowIdeFileNode? {
        if (path == targetPath) return this
        return children.firstNotNullOfOrNull { it.find(targetPath) }
    }

    fun resolve(targetPath: String): HollowIdeFileNode? {
        if (targetPath.isEmpty()) return this
        val ownerPath = CompanionMeta.ownerAssetPathOf(targetPath)
        if (ownerPath != null) {
            val owner = resolveDirect(ownerPath) ?: return null
            if (owner.children.isEmpty()) owner.refresh()
            val companionPrefix = CompanionMeta.companionFolderPath(ownerPath)
            val rest = targetPath.removePrefix("$companionPrefix/")
            var cursor = owner
            var currentPath = companionPrefix
            for (segment in rest.split('/').filter(String::isNotEmpty)) {
                currentPath = "$currentPath/$segment"
                if (cursor.hasChildren && cursor.children.none { it.path == currentPath }) cursor.refresh()
                cursor = cursor.children.firstOrNull { it.path == currentPath } ?: return null
            }
            return cursor
        }
        if (HollowIdeVirtualSubfiles.isVirtualSubfilePath(targetPath)) {
            val ownerPathPart = targetPath.substringBefore('#')
            val owner = resolveDirect(ownerPathPart) ?: return null
            if (owner.children.isEmpty()) owner.refresh()
            return owner.children.firstOrNull { it.path == targetPath }
        }
        return resolveDirect(targetPath)
    }

    private fun resolveDirect(targetPath: String): HollowIdeFileNode? {
        var node = this
        var currentPath = ""
        for (segment in targetPath.split('/').filter(String::isNotEmpty)) {
            currentPath = if (currentPath.isEmpty()) segment else "$currentPath/$segment"
            if (node.hasChildren && node.children.none { it.path == currentPath }) node.refresh()
            node = node.children.firstOrNull { it.path == currentPath } ?: return null
        }
        return node
    }

    fun searchSnapshot(): HollowIdeFileNode = HollowIdeFileNode(
        name = name,
        path = path,
        depth = depth,
        isDirectory = isDirectory,
        isVirtual = isVirtual,
        hasCompanionDirectory = hasCompanionDirectory,
        hasVirtualSubfiles = hasVirtualSubfiles,
        resolveFile = resolveFile,
        virtualChildrenProvider = virtualChildrenProvider,
        supportsVirtualChildren = supportsVirtualChildren,
    ).also { snapshot ->
        snapshot.expanded = true
        snapshot.refreshRecursively()
    }

    private fun refreshRecursively() {
        refresh()
        children.asSequence().filter { it.isDirectory || it.hasCompanionDirectory }
            .filterNot { Files.isSymbolicLink(resolveFile(it.path).toPath()) }
            .forEach(HollowIdeFileNode::refreshRecursively)
    }

    fun flatten(): List<HollowIdeFileNode> = buildList {
        fun append(node: HollowIdeFileNode) {
            add(node)
            node.children.forEach(::append)
        }
        append(this@HollowIdeFileNode)
    }

    fun visible(filter: String): List<HollowIdeFileNode> {
        if (filter.isNotEmpty() && !matches(filter)) return emptyList()
        val result = mutableListOf(this)
        if (expanded || filter.isNotEmpty()) {
            children.forEach { result += it.visible(filter) }
        }
        return result
    }

    private fun matches(filter: String): Boolean {
        return path.contains(filter, ignoreCase = true) || children.any { it.matches(filter) }
    }

    private fun visibleCompanionEntries(companionDir: File): List<File> {
        val entries = companionDir.listFiles().orEmpty()
        if (entries.isEmpty()) return emptyList()
        val fileNames = entries.asSequence().filter { it.isFile }.mapTo(HashSet()) { it.name.lowercase() }
        return entries.filterNot { entry ->
            (entry.isFile && entry.name.equals(CompanionMeta.INDEX_FILE, ignoreCase = true)) ||
                isHiddenCompanionFolder(entry, fileNames)
        }
    }

    private fun isHiddenCompanionFolder(file: File, siblingFileNames: Set<String>): Boolean {
        return file.isDirectory && CompanionMeta.isCompanionFolderName(file.name) &&
            CompanionMeta.parentFileName(file.name).lowercase() in siblingFileNames
    }

    private fun createChildNode(
        file: File,
        childPath: String,
        expandedPaths: Set<String>,
    ): HollowIdeFileNode {
        val companionDir = if (file.isFile) {
            CompanionMeta.companionFolder(file).takeIf { it.isDirectory }?.let { visibleCompanionEntries(it).isNotEmpty() } == true
        } else false
        val virtualChildren = file.isFile && supportsVirtualChildren(childPath)
        return HollowIdeFileNode(
            name = file.name,
            path = childPath,
            depth = depth + 1,
            isDirectory = file.isDirectory,
            hasCompanionDirectory = companionDir,
            hasVirtualSubfiles = virtualChildren,
            resolveFile = resolveFile,
            virtualChildrenProvider = virtualChildrenProvider,
            supportsVirtualChildren = supportsVirtualChildren,
        ).apply {
            expanded = childPath in expandedPaths && hasChildren
            if (expanded) refresh(expandedPaths)
        }
    }
}
