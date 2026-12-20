package ru.hollowhorizon.hollowengine.client.ui.widgets

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.common.scripting.ide.CodeFold

/** Folding owns presentation state only. Copy, save, undo and analysis always use the complete text. */
class TextFieldFolding {
    private var text = ""
    private var regions: List<CodeFold> = emptyList()
    private var sourceRegions: List<CodeFold> = emptyList()
    private var defaultsApplied = false
    private var collapsed by mutableStateOf<Set<Int>>(emptySet())
    internal var onStateChanged: (() -> Unit)? = null
    private data class ProjectionKey(val text: String, val regions: List<CodeFold>, val collapsed: Set<Int>)
    private var cachedProjection: Pair<ProjectionKey, EditableFieldFoldProjection>? = null

    fun update(document: String, next: List<CodeFold>) {
        synchronizeText(document)
        if (next == sourceRegions) return
        val previousCollapsed = collapsed
        val previousKeys = collapsedKeys()
        regions = next.filter { it.start >= 0 && it.end > it.start && it.end <= document.length &&
            it.prefixLength >= 0 && it.prefixLength < it.end - it.start }
            .sortedWith(compareBy<CodeFold> { it.start }.thenByDescending { it.end })
        val keys = foldKeys(document, regions)
        collapsed = regions.indices.filterTo(HashSet()) { index ->
            regions[index].start in previousCollapsed || keys[index] in previousKeys
        }.mapTo(HashSet()) { regions[it].start }
        if (!defaultsApplied && regions.any { it.collapsedByDefault }) {
            collapsed = collapsed + regions.filter { it.collapsedByDefault }.map { it.start }
            defaultsApplied = true
        }
        sourceRegions = next
    }

    fun isCollapsed(fold: CodeFold): Boolean = fold.start in collapsed

    fun toggle(fold: CodeFold) {
        if (fold !in regions) return
        collapsed = if (fold.start in collapsed) collapsed - fold.start else collapsed + fold.start
        onStateChanged?.invoke()
    }

    internal fun collapsedKeys(): Set<EditableFieldFoldKey> =
        foldKeys(text, regions).filterIndexed { index, _ -> regions[index].start in collapsed }.toSet()

    internal fun restoreCollapsed(document: String, folds: List<CodeFold>, keys: Set<EditableFieldFoldKey>) {
        update(document, folds)
        val nextKeys = foldKeys(document, regions)
        collapsed = regions.indices.filterTo(HashSet()) { nextKeys[it] in keys }
            .mapTo(HashSet()) { regions[it].start }
        defaultsApplied = true
    }

    internal fun synchronizeText(document: String) {
        if (document == text) return
        val mapped = shiftCodeFoldsThroughEdit(text, document, regions)
        val mappedCollapsed = shiftCodeFoldsThroughEdit(text, document, regions.filter(::isCollapsed))
        regions = mapped
        collapsed = mappedCollapsed.mapTo(HashSet()) { it.start }
        text = document
    }

    /** Navigation into a hidden section opens every enclosing fold, including nested ones. */
    fun reveal(offset: Int) {
        val next = collapsed - regions.filter { fold ->
            offset > fold.start + fold.prefixLength && offset < fold.end
        }.map { it.start }.toSet()
        if (next != collapsed) {
            collapsed = next
            onStateChanged?.invoke()
        }
    }

    internal fun projection(): EditableFieldFoldProjection {
        val key = ProjectionKey(text, regions, collapsed)
        cachedProjection?.takeIf { it.first == key }?.let { return it.second }
        val lines = editableFieldLines(text)
        val projected = lines.toMutableList()
        val owners = IntArray(lines.size) { it }
        val hidden = HashSet<Int>()
        val hints = ArrayList<UiInlayHint>()
        var previousEnd = -1
        regions.filter(::isCollapsed).forEach { fold ->
            val header = lines.lineIndex(fold.start)
            val start = fold.start + fold.prefixLength
            if (start < previousEnd || start >= fold.end) return@forEach
            val last = lines.lineIndex(fold.end - 1)
            val owner = owners[header]
            projected[owner] = EditableFieldLine(lines[owner].start, text.substring(lines[owner].start, lines[last].end))
            for (index in owner + 1..last) {
                hidden += index
                owners[index] = owner
            }
            hints += UiInlayHint(start, listOf(UiInlayContent.Label(fold.placeholder)), listOf("fold-placeholder"),
                UiInlayAction("fold:${fold.start}"), sourceLength = fold.end - start)
            previousEnd = fold.end
        }
        return EditableFieldFoldProjection(projected, hidden, hints).also { cachedProjection = key to it }
    }

    internal fun activate(action: UiInlayAction): Boolean {
        if (!action.id.startsWith("fold:")) return false
        val offset = action.id.removePrefix("fold:").toIntOrNull() ?: return false
        val fold = regions.firstOrNull { it.start == offset } ?: return false
        toggle(fold)
        return true
    }

    /** Ordinary editor movement treats a replacement as one indivisible symbol. */
    internal fun visibleOffset(offset: Int, previous: Int): Int {
        val fold = regions.firstOrNull { isCollapsed(it) && offset > it.start + it.prefixLength && offset < it.end }
            ?: return offset
        return if (offset >= previous) fold.end else fold.start + fold.prefixLength
    }
}

internal data class EditableFieldFoldKey(
    val header: String,
    val placeholder: String,
    val prefixLength: Int,
    val occurrence: Int,
)

private fun foldKeys(document: String, folds: List<CodeFold>): List<EditableFieldFoldKey> {
    val seen = HashMap<Triple<String, String, Int>, Int>()
    val lines = editableFieldLines(document)
    return folds.map { fold ->
        val lineIndex = lines.lineIndex(fold.start)
        val lineStart = lines[lineIndex].start
        val lineEnd = lines[lineIndex].end
        val declarationLine = if (fold.prefixLength > 0) null else
            (lineIndex downTo (lineIndex - 32).coerceAtLeast(0)).firstOrNull { index ->
                FoldHeaderDeclaration.matches(lines[index].text.trim())
            }
        val header = document.substring(declarationLine?.let { lines[it].start } ?: lineStart, lineEnd).trim()
        val base = Triple(header, fold.placeholder, fold.prefixLength)
        val occurrence = seen.getOrDefault(base, 0)
        seen[base] = occurrence + 1
        EditableFieldFoldKey(header, fold.placeholder, fold.prefixLength, occurrence)
    }
}

private val FoldHeaderDeclaration = Regex(
    """^(?:(?:public|private|protected|internal|open|final|abstract|override|suspend|inline|tailrec|operator|infix|external|data|sealed|enum|annotation|expect|actual)\s+)*(?:fun|class|interface|object|if|when|for|while|try|catch|else|do|init|constructor)\b.*""",
)

internal data class EditableFieldFoldProjection(
    val lines: List<EditableFieldLine>,
    val hiddenLines: Set<Int>,
    val placeholders: List<UiInlayHint>,
)

fun shiftCodeFoldsThroughEdit(original: String, edited: String, folds: List<CodeFold>): List<CodeFold> {
    if (original == edited) return folds
    val edit = uiTextEditSpan(original, edited)
    return folds.mapNotNull { fold ->
        when {
            fold.end <= edit.oldStart -> fold
            fold.start >= edit.oldEnd -> fold.copy(start = fold.start + edit.delta, end = fold.end + edit.delta)
            else -> null
        }
    }
}
