package ru.hollowhorizon.hollowengine.addons.narrative.ide.graph

import ru.hollowhorizon.hollowengine.addons.narrative.generated.Lang
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryGraph
import ru.hollowhorizon.hollowengine.addons.narrative.graph.StoryNode
import ru.hollowhorizon.hollowengine.addons.narrative.ide.StoryCatalog
import ru.hollowhorizon.hollowengine.addons.narrative.ide.StoryCategories
import ru.hollowhorizon.hollowengine.addons.narrative.ide.StoryEditorState
import ru.hollowhorizon.hollowengine.addons.narrative.ide.StoryNodeKind
import ru.hollowhorizon.hollowengine.addons.narrative.story.StoryLibrary
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiMenuParts
import ru.hollowhorizon.hollowengine.client.utils.lang
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptRegistry

/**
 * The menu of the functions a story can call: [create], the item declaring a new one, then its own, then those of
 * every other story, a submenu per file.
 */
internal object StoryFunctionItems {
    fun of(state: StoryEditorState, add: (StoryNode) -> Unit, create: UiDropdownItem? = null): UiDropdownItem? {
        val own = state.root()?.functions.orEmpty().sortedBy { it.name }.map { function ->
            item(function.name) { add(StoryNode.Invoke(StoryGraph.newId(), function.name)) }
        }
        val project = state.context?.file
        val remote = state.projectFunctions.takeIf { project?.isRemote == true }
        val here = project?.projectPath?.let { remote?.sourceId(it) ?: runCatching { ScriptRegistry.parse(it).qualified }.getOrNull() }
        val others = (remote?.sources() ?: StoryLibrary.stories()).filter { it != here }.mapNotNull { file ->
            val functions = (remote?.functions(file) ?: StoryLibrary.functions(file))
                .sortedBy { it.name }.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val display = runCatching { ScriptRegistry.display(ScriptRegistry.parse(file)) }.getOrDefault(file)
            UiDropdownItem(
                display,
                mark = UiMenuParts.icon(StoryNodeKind.FUNCTION.icon),
                children = functions.map { function ->
                    item(function.name) { add(StoryNode.Invoke(StoryGraph.newId(), function.name, file)) }
                },
            )
        }
        val sections = listOfNotNull(create?.let(::listOf), own.takeIf { it.isNotEmpty() }, others.takeIf { it.isNotEmpty() })
        if (sections.isEmpty()) return null
        return UiDropdownItem(
            Lang.Hollowengine.Gui.Ide.Story.Add.FUNCTIONS.lang,
            mark = UiMenuParts.icon(StoryNodeKind.FUNCTION.icon, StoryCategories.tint(StoryNodeKind.FUNCTION.color)),
            children = sections.flatMapIndexed { index, items ->
                items.mapIndexed { at, item -> item.copy(separatorBefore = index > 0 && at == 0) }
            },
        )
    }

    private fun item(name: String, onClick: () -> Unit) = StoryCatalog.kindItem(name, StoryNodeKind.INVOKE, onClick)
}
