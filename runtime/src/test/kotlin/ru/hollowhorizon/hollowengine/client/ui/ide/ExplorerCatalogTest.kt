package ru.hollowhorizon.hollowengine.client.ui.ide

import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.*
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.*

class ExplorerCatalogTest {
    private fun row(path: String, depth: Int, folder: Boolean = false): ExplorerRow {
        val file = if (folder) null else AssetFile(ResourceLocation.fromNamespaceAndPath("demo", path), "test")
        val dir = if (folder) AssetDirectory("demo", path) else null
        return UiTreeItem(
            path, path.substringAfterLast('/'), depth, ExplorerEntry.Resource(AssetResourceScope.CLIENT, dir, file),
            hasChildren = folder, expanded = folder,
        )
    }

    private val rows = listOf(
        row("", 0, true), row("b.png", 1), row("icons", 1, true), row("icons/b.png", 2),
        row("icons/c.jpg", 2), row("config.json", 1),
    )

    private fun catalog(options: ExplorerOptions) = ExplorerCatalog(rows, options, emptySet()) {
        if (it.endsWith("json")) "json" else "image"
    }

    @Test
    fun `recursive filters retain only matching branches and resource IDs`() {
        val catalog = catalog(ExplorerOptions(query = "demo:icons/b"))
        assertEquals(listOf("", "icons", "icons/b.png"), catalog.tree.map { it.id })
        assertEquals(listOf("", "icons"), catalog.crumbs("icons").map { it.id })
        assertEquals(listOf("", "config.json"), catalog(ExplorerOptions(type = "json")).tree.map { it.id })
    }

    @Test
    fun `sort reverses siblings without moving folders behind files`() {
        val catalog = catalog(ExplorerOptions(descending = true))
        assertEquals(listOf("icons", "config.json", "b.png"), catalog.contents("").map { it.id })
        assertEquals(listOf("icons/c.jpg", "icons/b.png"), catalog.contents("icons").map { it.id })
    }

    @Test
    fun `type grouping preserves both files with identical names and their physical paths`() {
        val catalog = catalog(ExplorerOptions(grouped = true))
        assertEquals(2, catalog.contents("").size)
        val images = catalog.contents(catalog.parent("b.png"))
        assertEquals(setOf("icons/b.png", "b.png", "icons/c.jpg"), images.map { it.id }.toSet())
        assertSame(rows[3].payload, catalog.row("icons/b.png")?.payload)
    }

    @Test
    fun `project locations reject filesystem names that are not resource IDs`() {
        assertNull(projectLocation("scripts/hello.kts"))
        assertNull(projectLocation("assets/demo/Not Valid.png"))
        assertEquals("demo:recipe/new.json", projectLocation("data/demo/recipe/new.json").toString())
    }

    @Test
    fun `image metadata preserves non square dimensions`() {
        val bytes = ByteArrayOutputStream()
        ImageIO.write(BufferedImage(13, 27, BufferedImage.TYPE_INT_ARGB), "png", bytes)
        assertEquals(13 to 27, imageDimensions(bytes.toByteArray(), false))
        assertNull(imageDimensions(byteArrayOf(1, 2), false))
    }

    @Test
    fun `menu ignores empty conditional sections and nested contributions`() {
        var chosen = false
        val menu = explorerMenu {
            section { submenu("Empty") {} }
            action("Open") {}
            section { submenu("Create") { action("Folder") { chosen = true } } }
        }
        assertFalse(menu.first().separatorBefore)
        assertTrue(menu.last().separatorBefore)
        menu.last().children!!.single().onClick()
        assertTrue(chosen)
    }
}
