package ru.hollowhorizon.hollowengine.addons.narrative.ide

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Assets
import ru.hollowhorizon.hollowengine.addons.narrative.generated.Lang
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryFunctions
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryGraph
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryGraphEdits.edit
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryNode
import ru.hollowhorizon.hollowengine.addons.narrative.ide.graph.StoryGenericBlocks
import ru.hollowhorizon.hollowengine.addons.narrative.ide.graph.StoryRowField
import ru.hollowhorizon.hollowengine.addons.narrative.story.StoryActionFunctions
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.HollowIdePreviewContext
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.HollowIdeTextModel
import ru.hollowhorizon.hollowengine.client.utils.lang

internal const val StoryEditorStylesheet = Assets.HollowengineNarrative.Ui.Styles.STORY_EDITOR_ID

internal fun storyLang(name: String) = "hollowengine.gui.ide.story.$name".lang

internal fun storyLang(name: String, vararg arguments: Any) = "hollowengine.gui.ide.story.$name".lang(*arguments)

/** What the edits of a story are called in the history window. */
internal object StoryUndo {


    val EDIT = UndoLabel(Lang.Hollowengine.Gui.History.Story.EDIT)
    val ADD = UndoLabel(Lang.Hollowengine.Gui.History.Story.ADD)
    val REMOVE = UndoLabel(Lang.Hollowengine.Gui.History.Story.REMOVE)
    val MOVE = UndoLabel(Lang.Hollowengine.Gui.History.Story.MOVE)
    val DUPLICATE = UndoLabel(Lang.Hollowengine.Gui.History.Story.DUPLICATE)
    val LINK = UndoLabel(Lang.Hollowengine.Gui.History.Story.LINK)
}

/** A node of a story, or the branch of it that leaves by [pin]. */
data class StorySelection(val node: String, val pin: String? = null)

/** What the editors of a `.story` share: the file as a graph and what is selected. Every edit is written to the file. */
open class StoryEditorState : AutoCloseable {
    /** The file drawn now; the inspector, drawn elsewhere, reads and writes through it. */
    var context: HollowIdePreviewContext? = null
    internal var projectFunctions by mutableStateOf(StoryProjectFunctions.Empty)
    internal val functions: StoryFunctions
        get() = if (context?.file?.isRemote == true) projectFunctions else StoryActionFunctions

    var insight: StoryInsight.Session? = null

    val model = HollowIdeTextModel(StoryGraph::decode)
    var selected by mutableStateOf<StorySelection?>(null)

    /** The field open in the full editor of Kotlin. */
    var codeField by mutableStateOf<StoryCodeField?>(null)

    /** The field whose color is being picked. */
    var colorField by mutableStateOf<StoryRowField?>(null)

    /** The field whose slot of the inventory is being picked. */
    var slotField by mutableStateOf<StoryRowField?>(null)

    var clips by mutableStateOf(StoryClips.None)

    /** The names of the variables open in the inspector. */
    var openVariables by mutableStateOf(emptySet<String>())

    /** Whether the inspector shows the imports of the story. */
    var showsImports by mutableStateOf(false)

    /** Whether the inspector shows the Kotlin of the story. */
    var showsKotlin by mutableStateOf(false)

    /** The id of the function the editor is inside, or null while it shows the story itself. */
    var scope by mutableStateOf<String?>(null)

    /** The parts of function signatures shown unfolded, by the id of the function and the part; the rest stay folded. */
    var openSections by mutableStateOf(emptySet<String>())
        private set

    fun toggleSection(key: String) {
        openSections = if (key in openSections) openSections - key else openSections + key
    }

    /** The whole file, the functions with their bodies. */
    fun root(): StoryGraph? = context?.let { model.read(it.text).getOrNull() }

    /** What the editor shows: the story, or the body of the function it is inside. */
    fun read(): StoryGraph? = root()?.scope(scope)

    /** The function the editor is inside. */
    fun function(): StoryNode.Function? = scope?.let { root()?.node(it) as? StoryNode.Function }

    /** The function going inside [node] leads to: the function itself, or the one of this story a call is of. */
    fun functionInside(node: StoryNode): String? = when (node) {
        is StoryNode.Function -> node.id
        is StoryNode.Invoke -> if (node.file == null) root()?.functions?.firstOrNull { it.name == node.function }?.id else null
        else -> null
    }

    /**
     * Writes what [change] makes of what the editor shows.
     *
     * @param label what the step is called in the history window.
     * @param mergeKey folds the step into the one just before with the same key, as for the letters typed into a field.
     */
    fun change(label: UndoLabel = StoryUndo.EDIT, mergeKey: String? = null, change: StoryGraph.() -> StoryGraph) {
        val root = root() ?: return
        val shown = root.scope(scope) ?: return
        write(root.withScope(scope, StoryGenericBlocks.settled(shown.change(), this)), label, mergeKey)
    }

    /** Writes what [change] makes of the whole file, wherever the editor is. */
    fun changeRoot(label: UndoLabel = StoryUndo.EDIT, mergeKey: String? = null, change: StoryGraph.() -> StoryGraph) {
        val root = root() ?: return
        write(root.change(), label, mergeKey)
    }

    private class Step(val label: UndoLabel, val key: String, val text: String)

    private var last: Step? = null
    private var steps = 0
    private var settledRevision = -1L

    private fun write(root: StoryGraph, label: UndoLabel, mergeKey: String?) {
        val context = context?.takeUnless { it.readOnly } ?: return
        val key = mergeKey ?: "story-step-${steps++}"
        context.edit(root.encode(), label, key)
        last = Step(label, key, context.text)
    }

    fun settle(revision: Long) {
        if (revision == settledRevision) return
        settledRevision = revision
        val step = last ?: return
        val context = context?.takeUnless { it.readOnly || it.text != step.text } ?: return
        val root = root() ?: return
        val shown = root.scope(scope) ?: return
        val settled = StoryGenericBlocks.settled(shown, this)
        if (settled == shown) return
        context.edit(root.withScope(scope, settled).encode(), step.label, step.key)
        last = Step(step.label, step.key, context.text)
    }

    /** Changes the node [id]; typing into [field] of it is one step of the history. */
    fun editNode(id: String, field: String, change: (StoryNode) -> StoryNode) =
        change(mergeKey = "$id/$field") { edit(id, change) }

    override fun close() {
        insight?.close()
    }
}
