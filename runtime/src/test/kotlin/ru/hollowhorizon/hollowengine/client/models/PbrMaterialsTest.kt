package ru.hollowhorizon.hollowengine.client.models

import net.minecraft.network.chat.Component
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.PathPackResources
import net.minecraft.server.packs.repository.PackSource
import net.minecraft.server.packs.resources.MultiPackResourceManager
import net.minecraft.server.packs.resources.ResourceManager
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.manager.PbrMaterials
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.nio.file.Files
import java.util.Optional
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PbrMaterialsTest {
    @AfterTest
    fun reset() {
        PbrMaterials.onResourceManagerReload(ResourceManager.Empty.INSTANCE)
    }

    @Test
    fun `parses full and partial TOML pbr material definitions`() {
        val full = PbrMaterials.parse(
            """
            # Gold ingot surface
            texture = "pack:textures/gold.png"
            normal = "pack:textures/gold_n.png"
            specular = "pack:textures/gold_s.png"
            color = "#ffaa0080"
            blend = "additive"
            double_sided = true
            emissive = true
            """.trimIndent(),
            name = "pack:materials/gold.pbr",
        )

        assertEquals("pack:materials/gold.pbr", full.name)
        assertEquals(ModelTexture.of("pack:textures/gold.png".rl), full.texture)
        assertEquals("pack:textures/gold_n.png".rl, full.normalTexture)
        assertEquals("pack:textures/gold_s.png".rl, full.specularTexture)
        assertEquals(0x80 / 255f, full.color.a, 0.01f)
        assertEquals(1f, full.color.r, 0.01f)
        assertEquals(0xAA / 255f, full.color.g, 0.01f)
        assertEquals(0f, full.color.b, 0.01f)
        assertEquals(PbrMaterial.Blend.ADDITIVE, full.blend)
        assertTrue(full.doubleSided)
        assertTrue(full.emissive)
        assertTrue(full.isTranslucent)

        val minimal = PbrMaterials.parse("texture = \"minecraft:textures/block/stone.png\"")
        assertEquals(ModelTexture.of("minecraft:textures/block/stone.png".rl), minimal.texture)
        assertEquals(PbrMaterial.MISSING_NORMAL, minimal.normalTexture)
        assertEquals(PbrMaterial.MISSING_SPECULAR, minimal.specularTexture)
        assertEquals(PbrMaterial.Blend.OPAQUE, minimal.blend)
        assertFalse(minimal.doubleSided)
        assertFalse(minimal.emissive)
        assertFalse(minimal.isTranslucent)
    }

    @Test
    fun `reloads pbr files from vanilla ResourceManager while ignoring shader graph materials`() {
        val dir = Files.createTempDirectory("pbr-materials-test")
        try {
            val materialsDir = dir.resolve("assets/pack/materials").createDirectories()
            materialsDir.resolve("gold.pbr").writeText(
                """
                texture = "pack:textures/gold.png"
                color = "#ffd700"
                double_sided = true
                """.trimIndent(),
            )
            materialsDir.resolve("nested").createDirectories().resolve("glass.pbr").writeText(
                """
                texture = "pack:textures/glass.png"
                blend = "BLEND"
                """.trimIndent(),
            )
            materialsDir.resolve("vignette.material").writeText(
                """{ "target": "POST", "nodes": [] }""",
            )

            val pack = PathPackResources(
                PackLocationInfo("test-pack", Component.literal("Test"), PackSource.DEFAULT, Optional.empty()),
                dir,
            )
            MultiPackResourceManager(PackType.CLIENT_RESOURCES, listOf(pack)).use { manager ->
                PbrMaterials.onResourceManagerReload(manager)
            }

            val gold = assertNotNull(PbrMaterials["pack:materials/gold.pbr"])
            assertEquals(ModelTexture.of("pack:textures/gold.png".rl), gold.texture)
            assertTrue(gold.doubleSided)
            assertEquals(gold, PbrMaterials["pack:gold.pbr"])
            assertEquals(gold, PbrMaterials["pack:materials/gold"])
            assertEquals(gold, PbrMaterials["pack:gold"])

            val glass = assertNotNull(PbrMaterials["pack:nested/glass"])
            assertEquals(PbrMaterial.Blend.BLEND, glass.blend)

            assertNull(PbrMaterials["pack:vignette"])
            assertNull(PbrMaterials["pack:materials/vignette.material"])

            val overrideId = "pack:gold".rl
            PbrMaterials.register(overrideId, PbrMaterial(color = Color.fromHex("#00ff00"), emissive = true))
            try {
                val overridden = assertNotNull(PbrMaterials["pack:gold"])
                assertTrue(overridden.emissive)
                assertEquals(1f, overridden.color.g, 0.01f)
            } finally {
                PbrMaterials.unregister(overrideId)
            }
            assertFalse(assertNotNull(PbrMaterials["pack:gold"]).emissive)
        } finally {
            dir.toFile().deleteRecursively()
        }
    }
}
