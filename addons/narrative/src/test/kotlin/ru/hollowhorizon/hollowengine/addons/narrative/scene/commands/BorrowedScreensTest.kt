package ru.hollowhorizon.hollowengine.addons.narrative.scene.commands

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BorrowedScreensTest {
    private val chat = "minecraft:chat"
    private val hotbar = "minecraft:hotbar"
    private val fades = mutableListOf<String>()
    private val cameras = mutableListOf<String>()
    private val hud = mutableListOf<Pair<String, Set<String>>>()
    private val screens = BorrowedScreens<String, Set<String>>(
        clearFade = { fades += it },
        releaseCamera = { cameras += it },
        restoreHud = { player, hidden -> hud += player to hidden },
    )

    @Test
    fun `scene exit releases only the channels borrowed from each recipient`() {
        screens.borrow("a").fade = true
        screens.borrow("b").camera = true
        screens.borrow("c").rememberHud(setOf(chat))

        screens.giveBackAll()
        screens.giveBackAll()

        assertEquals(listOf("a"), fades)
        assertEquals(listOf("b"), cameras)
        assertEquals(listOf("c" to setOf(chat)), hud)
    }

    @Test
    fun `death restores one recipient once and leaves the other until scene exit`() {
        screens.borrow("a").apply {
            fade = true
            camera = true
            rememberHud(emptySet())
        }
        screens.borrow("b").apply {
            fade = true
            rememberHud(setOf(chat))
        }

        screens.giveBack("a")
        screens.giveBack("a")
        assertNull(screens.get("a"))
        assertEquals(listOf("a"), fades)
        assertEquals(listOf("a"), cameras)
        assertEquals(listOf("a" to emptySet()), hud)

        screens.giveBackAll()
        assertEquals(listOf("a", "b"), fades)
        assertEquals(listOf("a"), cameras)
        assertEquals(listOf("a" to emptySet(), "b" to setOf(chat)), hud)
    }

    @Test
    fun `show HUD consumes its first snapshot and later hide takes a new baseline`() {
        val state = screens.borrow("a")
        state.rememberHud(emptySet())
        state.rememberHud(setOf(chat))
        assertEquals(emptySet(), state.takeHud())
        assertNull(state.takeHud())

        state.rememberHud(setOf(hotbar))
        state.rememberHud(setOf(chat))
        screens.giveBackAll()

        assertEquals(listOf("a" to setOf(hotbar)), hud)
        assertEquals(emptyList(), fades)
        assertEquals(emptyList(), cameras)
    }
}
