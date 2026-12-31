package ru.hollowhorizon.hollowengine.common.files

import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileTree
import ru.hollowhorizon.hollowengine.client.ui.ide.bindCompanionAnimationOwner
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationFormat
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import java.io.ByteArrayOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class EngineAssetsAndCompanionTreeTest {
    @Test
    fun `EngineAssets resolves prefabs across arbitrary asset folders and respects project over jar priority`(
        @TempDir temp: Path,
    ) {
        val project = temp.resolve("project")
        val jarFile = temp.resolve("addon.jar").toFile()
        val ns = "unified_test"

        val jarUiPrefab = ScenePrefab.of(base = "$ns:models/base.glb")
        val jarPrefabBytes = ByteArrayOutputStream().also(jarUiPrefab::write).toByteArray()
        ZipOutputStream(jarFile.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("assets/$ns/ui/hud.prefab"))
            zip.write(jarPrefabBytes)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("assets/$ns/models/door.prefab"))
            zip.write(jarPrefabBytes)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("assets/$ns/prefabs/npc.prefab"))
            zip.write(jarPrefabBytes)
            zip.closeEntry()
            zip.putNextEntry(ZipEntry("assets/$ns/prefabs/npc.prefab.hemeta/nested.prefab"))
            zip.write(jarPrefabBytes)
            zip.closeEntry()
        }

        val overridePrefab = ScenePrefab.of(base = "$ns:models/override.glb")
        val localHud = project.resolve("assets/$ns/ui/hud.prefab")
        Files.createDirectories(localHud.parent)
        Files.write(localHud, ByteArrayOutputStream().also(overridePrefab::write).toByteArray())

        EngineAssets.overrideProjectRoot(project).use {
            EngineAssets.registerSource(JarAssetSource("test-addon", jarFile)).use {
                ScenePrefabs.invalidateAll()
                val hudId = ResourceLocation.fromNamespaceAndPath(ns, "ui/hud.prefab")
                val doorId = ResourceLocation.fromNamespaceAndPath(ns, "models/door.prefab")
                val npcId = ResourceLocation.fromNamespaceAndPath(ns, "prefabs/npc.prefab")
                val nestedId = ResourceLocation.fromNamespaceAndPath(ns, "prefabs/npc.prefab.hemeta/nested.prefab")

                val listed = ScenePrefabs.list(namespace = ns, side = LogicalSide.SERVER)
                assertTrue(hudId in listed)
                assertTrue(doorId in listed)
                assertTrue(npcId in listed)
                assertFalse(nestedId in listed)

                assertEquals("$ns:models/override.glb", ScenePrefabs.get(hudId, LogicalSide.SERVER)?.base)
                assertEquals("$ns:models/base.glb", ScenePrefabs.get(doorId, LogicalSide.SERVER)?.base)
                assertEquals("$ns:models/base.glb", ScenePrefabs.get(npcId, LogicalSide.CLIENT)?.base)
            }
        }
    }

    @Test
    fun `EngineAssets revision hashes both asset and its companion hemeta files`(@TempDir project: Path) {
        val ns = "rev_test"
        val owner = project.resolve("assets/$ns/cutscenes/intro.cut")
        val companion = project.resolve("assets/$ns/cutscenes/intro.cut.hemeta/clip.anim")
        Files.createDirectories(companion.parent)
        Files.writeString(owner, "v1")
        Files.writeString(companion, "a")

        EngineAssets.overrideProjectRoot(project).use {
            val id = ResourceLocation.fromNamespaceAndPath(ns, "cutscenes/intro.cut")
            val first = assertNotNull(EngineAssets.revisionOf(id, LogicalSide.SERVER)).second
            Files.writeString(companion, "b")
            val second = assertNotNull(EngineAssets.revisionOf(id, LogicalSide.SERVER)).second
            assertNotEquals(first, second)
        }
    }

    @Test
    fun `empty or index-only hemeta folders do not make owner files expandable in the IDE tree`(
        @TempDir root: Path,
    ) {
        val model = root.resolve("assets/demo/models/hero.gltf")
        val prefab = root.resolve("assets/demo/prefabs/door.prefab")
        val cutscene = root.resolve("assets/demo/cutscenes/intro.cut")
        Files.createDirectories(model.parent)
        Files.createDirectories(prefab.parent)
        Files.createDirectories(cutscene.parent)
        Files.writeString(model, "{}")
        Files.writeString(prefab, "{}")
        Files.writeString(cutscene, "")

        // Empty .hemeta on prefab
        Files.createDirectories(root.resolve("assets/demo/prefabs/door.prefab.hemeta"))
        // index.toml-only .hemeta on model
        val modelMeta = Files.createDirectories(root.resolve("assets/demo/models/hero.gltf.hemeta"))
        Files.writeString(modelMeta.resolve("index.toml"), "scale = 1.0\n")
        // index.toml + real clip on cutscene
        val cutMeta = Files.createDirectories(root.resolve("assets/demo/cutscenes/intro.cut.hemeta"))
        Files.writeString(cutMeta.resolve("index.toml"), "")
        Files.write(cutMeta.resolve("walk.anim"), AnimationFormat.write(AnimationAsset()))

        val tree = HollowIdeFileTree(
            resolveFile = { if (it.isEmpty()) root.toFile() else root.resolve(it).toFile() },
            virtualChildrenProvider = { emptyList() },
            supportsVirtualChildren = { false },
        )
        tree.expandTo("assets/demo/models/hero.gltf")
        tree.expandTo("assets/demo/prefabs/door.prefab")
        tree.expandTo("assets/demo/cutscenes/intro.cut")

        val nodes = tree.visible("").associateBy { it.path }
        assertFalse(assertNotNull(nodes["assets/demo/models/hero.gltf"]).hasChildren)
        assertFalse(assertNotNull(nodes["assets/demo/prefabs/door.prefab"]).hasChildren)
        assertTrue(assertNotNull(nodes["assets/demo/cutscenes/intro.cut"]).hasChildren)

        tree.expandTo("assets/demo/cutscenes/intro.cut.hemeta/walk.anim")
        val expanded = tree.visible("").map { it.path }
        assertTrue("assets/demo/cutscenes/intro.cut.hemeta/walk.anim" in expanded)
        assertFalse("assets/demo/cutscenes/intro.cut.hemeta/index.toml" in expanded)
    }

    @Test
    fun `nesting an animation into a companion hemeta folder binds previewTarget and companionOwner`(
        @TempDir root: Path,
    ) {
        val anim = root.resolve("assets/demo/prefabs/door.prefab.hemeta/open.anim")
        Files.createDirectories(anim.parent)
        Files.write(anim, AnimationFormat.write(AnimationAsset(duration = 2f)))

        assertTrue(bindCompanionAnimationOwner(anim, root))
        val updated = AnimationFormat.read(Files.readAllBytes(anim))
        assertEquals("demo:prefabs/door.prefab", updated.previewTarget)
        assertEquals("demo:prefabs/door.prefab", updated.companionOwner)
        // Idempotent on second call
        assertFalse(bindCompanionAnimationOwner(anim, root))
    }
}
