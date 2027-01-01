package ru.hollowhorizon.hollowengine.common.utils

import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.*
import net.minecraft.server.packs.repository.PackSource
import net.minecraft.server.packs.resources.MultiPackResourceManager
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.ui.ide.asset.*
import ru.hollowhorizon.hollowengine.common.data.HOLLOW_ENGINE_FOLDER_PACK_ID
import java.nio.file.Files
import java.nio.file.Path
import java.util.Optional
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals

class PackDiscoveryTest {
    private fun info(name: String) = PackLocationInfo(name, Component.literal(name), PackSource.DEFAULT, Optional.empty())

    @Test
    fun `vanilla namespace roots contain direct files and nested data pack paths`(@TempDir root: Path) {
        val assets = Files.createDirectories(root.resolve("assets/minecraft"))
        Files.writeString(assets.resolve("gpu_warnlist.json"), "{}")
        val nested = Files.createDirectories(root.resolve("data/minecraft/datapacks/example/data/example/recipe"))
        Files.writeString(nested.resolve("sample.json"), "{}")
        val vanilla = VanillaPackResourcesBuilder().pushUniversalPath(root).exposeNamespace("minecraft").build(info("vanilla"))
        vanilla.use {
            val client = it.listResourceLocations(PackType.CLIENT_RESOURCES, "minecraft")
            val server = it.listResourceLocations(PackType.SERVER_DATA, "minecraft")
            assertEquals("gpu_warnlist.json", client.single().path)
            assertEquals("datapacks/example/data/example/recipe/sample.json", server.single().path)
        }
    }

    @Test
    fun `a local file is only an override or hide marker when an original exists`(@TempDir root: Path) {
        val folder = Files.createDirectories(root.resolve("assets/example"))
        val file = Files.createFile(folder.resolve("new.txt"))
        val entry = PackResourceEntry(ResourceLocation.parse("example:new.txt"), HOLLOW_ENGINE_FOLDER_PACK_ID)
        val override = entry.copy(lowerPackIds = listOf("base"))
        assertEquals(AssetResourceState.PROJECT, entry.localState(AssetResourceScope.CLIENT, root))
        assertEquals(AssetResourceState.HIDDEN, override.localState(AssetResourceScope.CLIENT, root))
        Files.writeString(file, "project content")
        assertEquals(AssetResourceState.PROJECT, entry.localState(AssetResourceScope.CLIENT, root))
        assertEquals(AssetResourceState.OVERRIDDEN, override.localState(AssetResourceScope.CLIENT, root))
    }

    @Test
    fun `unknown roots and direct namespace files survive mixed directory and zip layers`(@TempDir root: Path) {
        val folder = Files.createDirectories(root.resolve("assets/example/custom/nested"))
        Files.writeString(folder.resolve("file.txt"), "base")
        Files.writeString(root.resolve("assets/example/direct.json"), "{}")
        val archive = root.resolve("pack.zip")
        ZipOutputStream(Files.newOutputStream(archive)).use { zip ->
            for (file in listOf("custom/nested/file.txt", "archive-only.json", "other/sub/test.dat")) {
                zip.putNextEntry(ZipEntry("assets/example/$file"))
                zip.write(1)
                zip.closeEntry()
            }
        }
        val packs = listOf(
            PathPackResources(info("base"), root),
            FilePackResources.FileResourcesSupplier(archive.toFile()).openPrimary(info("zip")),
        )
        MultiPackResourceManager(PackType.CLIENT_RESOURCES, packs).use { manager ->
            val files = manager.listPackResources(PackType.CLIENT_RESOURCES).associateBy { it.location.path }
            assertEquals(setOf("direct.json", "archive-only.json", "custom/nested/file.txt", "other/sub/test.dat"), files.keys)
            assertEquals("zip", files.getValue("custom/nested/file.txt").sourcePackId)
            assertEquals(listOf("base"), files.getValue("custom/nested/file.txt").lowerPackIds)
        }
    }
}
