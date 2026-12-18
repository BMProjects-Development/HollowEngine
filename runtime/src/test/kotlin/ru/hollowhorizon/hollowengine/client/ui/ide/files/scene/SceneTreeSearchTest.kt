package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import ru.hollowhorizon.hollowengine.client.ui.ide.collapseSearchBranches
import ru.hollowhorizon.hollowengine.client.ui.ide.componentLabel
import ru.hollowhorizon.hollowengine.common.models.AnimatorComponent
import ru.hollowhorizon.hollowengine.common.scene.TestComponentTypes
import ru.hollowhorizon.hollowengine.common.scene.addComponent
import ru.hollowhorizon.hollowengine.common.ui.scene.UiBox
import ru.hollowhorizon.hollowengine.common.ui.scene.UiText
import kotlin.test.*

class SceneTreeSearchTest : SceneEditorFixture() {
    @Test
    fun `collapsing a result leaves matching siblings visible and the original tree untouched`() = editor {
        val group = root.create("group")
        group.addComponent<UiBox>()
        group.create("first").addComponent<UiText>()
        root.create("second").addComponent<UiText>()
        val tree = sceneEditorTreeTarget(this, "display")
        val rows = assertNotNull(tree.search)("UiText")
        val collapsed = rows.collapseSearchBranches(setOf(rows[1].id))
        assertEquals(listOf("display", "group", "second"), collapsed.map { it.label })
        assertFalse(collapsed[1].expanded)
        assertTrue(rows[1].expanded)
        assertEquals(listOf("display", "group", "first", "second"), rows.map { it.label })
    }

    @Test
    fun `search finds inline components under collapsed parents without changing expansion`() = editor {
        val group = root.create("group")
        group.addComponent<UiBox>()
        val child = group.create("message")
        child.addComponent<UiText>()
        rootExpanded = false
        expanded.clear()
        val tree = sceneEditorTreeTarget(this, "display")
        val search = assertNotNull(tree.search)
        for (term in listOf("message", "UiText", "hollowengine:ui/text")) {
            val rows = search(term)
            assertEquals(listOf("display", "group", "message"), rows.map { it.label })
            assertEquals(listOf(true, true, false), rows.map { it.expanded })
            tree.onSelect(rows.last().id)
            assertEquals(child.address, selectedAddress)
        }
        assertTrue(search("no-matches").isEmpty())
        assertEquals(tree.items, search(""))
        assertFalse(rootExpanded)
        assertTrue(expanded.isEmpty())
    }

    @Test
    fun `component rows keep distinct ids and are selectable in filtered results`() = editor {
        TestComponentTypes().use { types ->
            types.register(AnimatorComponent::class)
            root.addComponent<AnimatorComponent>()
            val second = root.addComponent<AnimatorComponent>()
            rootExpanded = false
            val tree = sceneEditorTreeTarget(this, "display")
            val search = assertNotNull(tree.search)
            val rows = search("hollowengine:animator")
            assertEquals(3, rows.size)
            assertNotEquals(rows[1].id, rows[2].id)
            tree.onSelect(rows.last().id)
            assertEquals(second.componentId, selectedComponent)
            assertEquals(rows, search(componentLabel(second)))
        }
    }
}
