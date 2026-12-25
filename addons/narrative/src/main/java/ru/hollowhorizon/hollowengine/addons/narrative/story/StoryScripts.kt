package ru.hollowhorizon.hollowengine.addons.narrative.story

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryCallKind
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryFunctionSignature
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryFunctions
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryGraph
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryGraphCompiler
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryNode
import ru.hollowhorizon.hollowengine.addons.narrative.components.ComponentCommands
import ru.hollowhorizon.hollowengine.common.scripting.ScriptContext
import ru.hollowhorizon.hollowengine.common.scripting.ScriptLoader
import ru.hollowhorizon.hollowengine.common.scripting.source.ProjectScriptTranslator
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry

/**
 * The `.story` files as running scripts: each is compiled and kept running while its text stays the same, so that
 * [saved] variables and the stories in it live on through a reload that did not touch it.
 */
internal object StoryScripts : ProjectScriptTranslator {
    const val EXTENSION = ".story"
    private const val MAIN = "main"
    private const val NARRATIVE = "hollowengine-narrative"

    /** A running file: [revision] says what it means, so moving its nodes around does not restart it. */
    private class Loaded(val revision: String, val scope: CoroutineScope)

    private val loaded = HashMap<ScriptId, Loaded>()

    override fun translate(id: ScriptId, text: String, read: (ScriptId) -> String?): String {
        val functions = object : StoryFunctions by StoryActionFunctions {
            private val stories = HashMap<String, StoryGraph?>()

            private fun graph(file: String): StoryGraph? = if (file in stories) stories[file] else {
                read(ScriptId.parse(file, id.namespace))
                    ?.let { runCatching { StoryGraph.decode(it) }.getOrNull() }
                    .also { stories[file] = it }
            }

            override fun storyFunction(file: String, name: String): StoryNode.Function? =
                graph(file)?.functions?.firstOrNull { it.name == name }

            override fun storyImports(file: String): Set<String> = graph(file)?.importedStories().orEmpty()
        }
        val story = StoryGraphCompiler.compile(StoryGraph.decode(text), functions, id.qualified)
        val errors = story.problems.filter { !it.warning }
        if (errors.isEmpty()) return story.code
        val problems = errors.joinToString("; ") { problem ->
            problem.node?.let { "$it: ${problem.message}" } ?: problem.message
        }
        throw StoryException("Story '${id.qualified}' cannot be built: $problems")
    }

    /** Brings the running stories in line with the files. */
    fun reload() {
        val files = ScriptRegistry.list(EXTENSION).toSet()
        (loaded.keys - files).forEach { loaded.remove(it)?.scope?.cancel() }
        files.forEach { id ->
            runCatching { ensure(id) }.onFailure { HollowEngine.LOGGER.error(it.message, it) }
        }
    }

    /** Qualifies the file part of [address] against [context] when no namespace was written. */
    internal fun qualify(address: String, context: ScriptContext): String {
        val file = address.substringBefore('#')
        val fragment = address.substringAfter('#', "")
        val resolved = find(file, context).qualified
        return if (fragment.isEmpty()) resolved else "$resolved#$fragment"
    }

    /** The instance key and the stage [address] names: `path/name.story`, or `path/name.story#stage`. */
    fun resolve(address: String, context: ScriptContext): Pair<String, String> {
        val file = address.substringBefore('#')
        return ensure(find(file, context)) to address.substringAfter('#', MAIN)
    }

    /** Stops everything, as the server that ran it ends. */
    fun stop() {
        loaded.values.forEach { it.scope.cancel() }
        loaded.clear()
    }

    private fun find(file: String, context: ScriptContext): ScriptId {
        val exact = ScriptRegistry.resolve(file, context)
        if (ScriptRegistry.artifacts(exact) != null) return exact
        if (ScriptId.SEPARATOR !in file) {
            val local = ScriptRegistry.listIn(context.namespace, EXTENSION)
                .filter { it.path == file || it.path.endsWith("/$file") }
            if (local.size == 1) return local.single()
            if (local.size > 1) {
                throw StoryException("'$file' names several stories in '${context.namespace}': ${local.joinToString()}")
            }
            if (context.scriptId == null) {
                val global = ScriptRegistry.list(EXTENSION).filter { it.path == file || it.path.endsWith("/$file") }
                if (global.size == 1) return global.single()
                if (global.size > 1) {
                    throw StoryException("'$file' names several stories: ${global.joinToString()}")
                }
            }
        }
        throw StoryException("There is no story '$file' in '${context.namespace}'")
    }

    /** Runs the file of [id] unless it runs already as it is now, and gives its key. */
    private fun ensure(id: ScriptId): String {
        val key = ScriptRegistry.display(id)
        val text = ScriptRegistry.artifacts(id)?.sourceFile?.readText()
        val revision = text?.let { written -> runCatching { StoryGraph.decode(written).revision() }.getOrDefault(written) }
        val current = loaded[id]
        if (current != null && (revision == null || current.revision == revision)) return key
        val instance = ScriptLoader.execute<Any>(id).getOrElse { throw failure(id, it) }
        val scope = CoroutineScope(SupervisorJob())
        StoryInstances.register(instance, scope)
        loaded.put(id, Loaded(revision.orEmpty(), scope))?.scope?.cancel()
        return key
    }

    private fun failure(id: ScriptId, cause: Throwable): StoryException {
        val hint =
            if (NARRATIVE in ScriptRegistry.source(id.namespace)?.dependencies.orEmpty()) "" else " List '$NARRATIVE' in dependsOn of the project it belongs to."
        return StoryException("Story '${ScriptRegistry.display(id)}' failed to load: ${cause.message}$hint", cause)
    }

}

/** The commands of the running game. */
internal object StoryActionFunctions : StoryFunctions {
    private fun command(call: StoryNode.Call) = call.action?.let(ActionCommands::find)?.singleOrNull()

    override fun signature(call: StoryNode.Call): StoryFunctionSignature? =
        StoryFunctions.Builtin.signature(call) ?: ComponentCommands.signature(call.action) ?: command(call)?.signature

    override fun storyFunction(file: String, name: String): StoryNode.Function? = StoryLibrary.function(file, name)

    override fun storyImports(file: String): Set<String> = StoryLibrary.imports(file)

    override fun kind(call: StoryNode.Call): StoryCallKind {
        if (ComponentCommands.isComponent(call.action)) return StoryCallKind.ACTION
        val action = command(call)?.action ?: return StoryCallKind.SUSPENDING
        return when {
            action.reversible -> StoryCallKind.ACTION
            !action.function.isSuspend -> StoryCallKind.INSTANT
            else -> StoryCallKind.SUSPENDING
        }
    }
}
