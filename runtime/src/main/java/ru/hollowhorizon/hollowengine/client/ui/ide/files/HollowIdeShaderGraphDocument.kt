package ru.hollowhorizon.hollowengine.client.ui.ide.files

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.history.SnapshotStep
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.history.UndoLabel
import ru.hollowhorizon.hollowengine.client.history.UndoOwner
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraph
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderGraphFormat
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderTarget
import ru.hollowhorizon.hollowengine.client.shadergraph.sameProgram
import ru.hollowhorizon.hollowengine.client.ui.ChangeSignal
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDocument

class HollowIdeShaderGraphDocument(
    val path: String,
    bytes: ByteArray,
    private val locked: Boolean = false,
) : HollowIdeFileDocument, UndoOwner {
    val target = requireNotNull(ShaderTarget.fromPath(path)) { "Unknown graph extension: $path" }
    var graph by mutableStateOf(ShaderGraph())
        private set

    /** What went wrong reading the file, or null when it read fine. */
    var error by mutableStateOf<String?>(null)
        private set

    private var original: String = ""

    override val readOnly: Boolean get() = locked || error != null

    override var isModified by mutableStateOf(false)
        private set

    private val changes = ChangeSignal()
    val revision: Int get() = changes.version
    private val previewChanges = ChangeSignal()
    internal val previewRevision: Int get() = previewChanges.version

    override val history = UndoHistory()

    /** What the editor keeps while the file stays open, such as where the view was, across tab switches. */
    private var editorState: Any? = null

    init {
        load(bytes)
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> editorState(create: () -> T): T = (editorState as? T) ?: create().also { editorState = it }

    /** Replaces the graph with what [change] makes of it, as a step called [label] in the history. */
    fun edit(label: UndoLabel? = null, change: (ShaderGraph) -> ShaderGraph) {
        if (readOnly) return
        val next = change(graph)
        require(next.target == target) { "Expected $target for $path" }
        if (next == graph) return
        history.record(SnapshotStep(this, label ?: UndoLabel.EDIT, graph, { graph }, ::apply))
        apply(next)
    }

    /** Starts a gesture, such as dragging a node, that should go back in one step. */
    fun beginGesture() = history.begin()

    fun endGesture() = history.commit()

    /** Ends the gesture with the graph as it was when it began. */
    fun cancelGesture() = history.rollback()

    private fun apply(next: ShaderGraph) {
        if (!next.sameProgram(graph, forPreview = true)) previewChanges.markChanged()
        graph = next
        isModified = true
        changes.markChanged()
    }

    override fun encode(): ByteArray =
        if (readOnly) original.toByteArray() else ShaderGraphFormat.write(graph).toByteArray()

    override fun reload(bytes: ByteArray) {
        if (!readOnly && bytes.toString(Charsets.UTF_8) == ShaderGraphFormat.write(graph)) return
        history.clear()
        load(bytes)
        previewChanges.markChanged()
        isModified = false
        changes.markChanged()
    }

    override fun markSaved() {
        isModified = false
    }

    private fun load(bytes: ByteArray) {
        original = bytes.toString(Charsets.UTF_8)
        try {
            graph = ShaderGraphFormat.read(original, path)
            error = null
        } catch (e: Exception) {
            graph = ShaderGraph(target = target)
            error = e.message ?: e::class.simpleName
            HollowEngine.LOGGER.warn("Could not read shader graph {}: {}", path, error)
        }
    }
}
