package ru.hollowhorizon.hollowengine.client.ui.ide

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.*
import ru.hollowhorizon.hollowengine.client.ui.ide.remote.RemoteProjectWorkspace
import ru.hollowhorizon.hollowengine.client.ui.inspector.EditorAssetType
import ru.hollowhorizon.hollowengine.client.ui.inspector.normalizeAssetExtension
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.utils.IconHelper
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.client.utils.langOrDefault

internal const val ExplorerLang = "hollowengine.gui.ide.explorer"

internal enum class ExplorerView(val key: String) {
    TREE("tree"), LIST("list"), TILES("tiles")
}

internal const val MinTileSize = 42f
internal const val MaxTileSize = 176f

internal enum class ExplorerSort(val key: String) {
    NAME("name"), TYPE("type"), PATH("path")
}

internal data class ExplorerOptions(
    val sort: ExplorerSort = ExplorerSort.NAME,
    val descending: Boolean = false,
    val grouped: Boolean = false,
    val type: String? = null,
    val resourceFilter: AssetResourceFilter = AssetResourceFilter.ALL,
    val query: String = "",
) {
    val recursive get() = grouped || type != null || query.isNotBlank()
}

internal sealed interface ExplorerEntry {
    val path: String
    val directory: Boolean
    val location: ResourceLocation? get() = if (directory) null else projectLocation(path)

    class Local(val item: UiTreeItem<HollowIdeFileNode>) : ExplorerEntry {
        override val path get() = item.payload.path
        override val directory get() = item.payload.isDirectory
        override val location get() = if (item.payload.isVirtual) null else super.location
    }

    class Remote(val node: RemoteProjectWorkspace.Node) : ExplorerEntry {
        override val path get() = node.path
        override val directory get() = node.directory
    }

    class Resource(
        val scope: AssetResourceScope,
        val folder: AssetDirectory? = null,
        val file: AssetFile? = null,
        val remote: Boolean = false,
        val hasSubfolders: Boolean = false,
    ) : ExplorerEntry {
        override val path = file?.projectPath(scope) ?: buildList {
            add(scope.directory)
            if (folder != null) {
                add(folder.namespace)
                if (folder.path.isNotEmpty()) add(folder.path)
            }
        }.joinToString("/")
        override val directory get() = file == null
        override val location get() = file?.location
    }

    class Group(override val path: String) : ExplorerEntry {
        override val directory = true
    }
}

internal fun projectLocation(path: String): ResourceLocation? {
    if (!path.startsWith("assets/") && !path.startsWith("data/")) return null
    val relative = path.substringAfter('/')
    if ('/' !in relative) return null
    return ResourceLocation.tryBuild(relative.substringBefore('/'), relative.substringAfter('/'))
}

internal typealias ExplorerRow = UiTreeItem<ExplorerEntry>

internal fun localRow(item: UiTreeItem<HollowIdeFileNode>) = ExplorerRow(
    item.id, item.label, item.depth, ExplorerEntry.Local(item), item.icon,
    item.hasChildren, item.expanded, item.selected, item.tags,
)

internal fun remoteRow(node: RemoteProjectWorkspace.Node) = ExplorerRow(
    "remote:${node.path}", node.label, node.depth, ExplorerEntry.Remote(node),
    IconHelper.forPath(node.path, node.directory, node.expanded).toString(), node.directory, node.expanded,
)

internal fun resourceRoot(scope: AssetResourceScope) = "resources:${scope.name}"

internal fun resourceRows(
    scope: AssetResourceScope,
    resources: ExplorerResources?,
    expanded: Set<String>,
    recursive: Boolean,
): List<ExplorerRow> = buildList {
    val root = resourceRoot(scope)
    fun append(entry: ExplorerEntry.Resource, name: String, depth: Int) {
        val id = when {
            entry.file != null -> "$root:file:${entry.file.location}"
            entry.folder != null -> "$root:folder:${entry.folder.key}"
            else -> root
        }
        val open = id in expanded
        add(ExplorerRow(id, name, depth, entry, IconHelper.forPath(entry.path, entry.directory, open).toString(), entry.directory, open))
        if (resources == null || !entry.directory || (!open && !recursive)) return
        val folder = entry.folder
        if (folder == null) {
            resources.index.rootDirectories.forEach {
                val directory = ExplorerEntry.Resource(
                    scope, it, remote = resources.remote, hasSubfolders = resources.index.hasSubfolders(it),
                )
                append(directory, it.name, depth + 1)
            }
        } else {
            resources.index.children(folder).forEach { child ->
                val payload = when (child) {
                    is AssetEntry.File -> ExplorerEntry.Resource(scope, file = child.file, remote = resources.remote)
                    is AssetEntry.Directory -> ExplorerEntry.Resource(
                        scope, child.directory, remote = resources.remote,
                        hasSubfolders = resources.index.hasSubfolders(child.directory),
                    )
                }
                append(payload, child.name, depth + 1)
            }
        }
    }
    append(ExplorerEntry.Resource(scope, remote = resources?.remote == true), scope.labelKey.lang, 0)
}

private val imageExtensions = setOf("png", "jpg", "jpeg", "gif", "bmp", "webp", "svg")

/** Resolves multipart extensions once per registry change, longest suffix first. */
internal class ExplorerTypes(types: List<EditorAssetType>) {
    private val extensions = buildMap {
        types.forEach { type ->
            type.extensions.forEach { extension -> putIfAbsent(normalizeAssetExtension(extension), type.id) }
        }
        imageExtensions.forEach { putIfAbsent(it, "texture") }
        putIfAbsent("kts", "script")
    }
    val search = extensions.entries.groupBy({ it.value }, { it.key }).mapValues { it.value.joinToString(" ") }

    fun classify(path: String): String {
        val name = path.substringAfterLast('/').lowercase()
        var suffix = name.substringAfter('.', "")
        while (suffix.isNotEmpty()) {
            extensions[suffix]?.let { return it }
            if ('.' !in suffix) return suffix
            suffix = suffix.substringAfter('.')
        }
        return "file"
    }
}

internal fun typeLabel(type: String) = "$ExplorerLang.types.$type".langOrDefault(type.uppercase())

/** Source rows are in preorder. Parents come from the tree, including virtual and companion files. */
internal class ExplorerCatalog(
    rows: List<ExplorerRow>,
    options: ExplorerOptions,
    expanded: Set<String>,
    val typeSearch: Map<String, String> = emptyMap(),
    classify: (String) -> String,
) {
    private val byId = mutableMapOf<String, ExplorerRow>()
    private val parents = mutableMapOf<String, String>()
    private val children = mutableMapOf<String?, MutableList<ExplorerRow>>()
    private val types = mutableMapOf<String, String>()
    fun typeOf(row: ExplorerRow): String = types[row.id] ?: "folder"
    val availableTypes: List<String>
    val tree: List<ExplorerRow>
    val folders: List<ExplorerRow>

    init {
        val ancestors = mutableListOf<ExplorerRow>()
        val query = options.query.trim()
        val matched = mutableSetOf<String>()
        val filtered = options.recursive || options.resourceFilter != AssetResourceFilter.ALL
        fun insert(row: ExplorerRow, parent: String?) {
            byId[row.id] = row
            if (parent != null) parents[row.id] = parent
            children.getOrPut(parent) { mutableListOf() } += row
        }
        for (row in rows) {
            while (ancestors.size > row.depth) ancestors.removeLast()
            val parent = ancestors.lastOrNull()?.id
            val root = ancestors.firstOrNull()
            ancestors += row
            val payload = row.payload
            val type = if (payload.directory) null else classify(payload.path).also { types[row.id] = it }
            val accepts = (options.type == null || options.type == type) &&
                    (query.isEmpty() || row.label.contains(query, true) || payload.path.contains(query, true) ||
                            payload.location?.toString()?.contains(query, true) == true) &&
                    (payload !is ExplorerEntry.Resource || payload.file == null ||
                            options.resourceFilter.accepts(AssetEntry.File(payload.file)))
            if (options.grouped && root != null) {
                if (type == null || !accepts) continue
                val id = "group:${root.id}:$type"
                if (id !in byId) {
                    val group = ExplorerRow(
                        id, typeLabel(type), 1, ExplorerEntry.Group(type),
                        IconHelper.forPath(type, true, id in expanded).toString(), true, id in expanded,
                    )
                    insert(group, root.id)
                }
                insert(row.copy(depth = 2, hasChildren = false, expanded = false), id)
                matched += listOf(root.id, id, row.id)
            } else {
                insert(row, parent)
                if (accepts && filtered) ancestors.forEach { matched += it.id }
            }
        }
        availableTypes = (typeSearch.keys + types.values).distinct().sortedBy { typeLabel(it).lowercase() }
        val order = compareBy<ExplorerRow> {
            when (options.sort) {
                ExplorerSort.NAME -> it.label.lowercase()
                ExplorerSort.TYPE -> types[it.id].orEmpty()
                ExplorerSort.PATH -> it.payload.path.lowercase()
            }
        }.thenBy { it.label.lowercase() }.thenBy { it.id }
        val comparator = compareBy<ExplorerRow> { !it.payload.directory }.then(if (options.descending) order.reversed() else order)
        children.forEach { (parent, siblings) ->
            if (parent != null) {
                if (filtered) siblings.removeAll { it.id !in matched }
                siblings.sortWith(comparator)
            }
        }
        tree = buildList {
            fun visit(row: ExplorerRow) {
                val forced = !options.grouped && (query.isNotEmpty() || options.type != null) && row.id in matched
                add(if (forced && row.hasChildren) row.copy(expanded = true) else row)
                if (row.expanded || forced) contents(row.id).forEach(::visit)
            }
            contents(null).forEach(::visit)
        }
        folders = buildList {
            var skippedDepth = Int.MAX_VALUE
            for (row in tree) {
                if (row.depth > skippedDepth) continue
                if (!row.payload.directory) {
                    skippedDepth = row.depth
                    continue
                }
                skippedDepth = Int.MAX_VALUE
                val entry = row.payload
                val canExpand = when {
                    entry is ExplorerEntry.Group -> false
                    entry is ExplorerEntry.Resource && entry.folder != null && !entry.remote -> entry.hasSubfolders
                    else -> !row.expanded || contents(row.id).any { it.payload.directory }
                }
                add(row.copy(hasChildren = canExpand))
            }
        }
    }

    fun row(id: String?) = id?.let(byId::get)
    fun parent(id: String?) = parents[id]
    fun contents(id: String?): List<ExplorerRow> = children[id].orEmpty()
    fun crumbs(id: String?): List<ExplorerRow> = generateSequence(row(id)) { row(parent(it.id)) }.toList().asReversed()
}
