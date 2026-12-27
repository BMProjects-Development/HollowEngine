import kotlinx.coroutines.flow.MutableStateFlow
import net.minecraft.network.chat.Component
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.PathPackResources
import net.minecraft.server.packs.repository.PackSource
import net.minecraft.server.packs.resources.MultiPackResourceManager
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.models.internal.*
import ru.hollowhorizon.hollowengine.client.models.internal.manager.ModelResourceCatalog
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resolve
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resolveMaterial
import ru.hollowhorizon.hollowengine.client.scene.mountModelFlow
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryAssetSource
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.ModelAssetProvider
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.ModelMetadata
import ru.hollowhorizon.hollowengine.common.models.PlayerSkinPart
import ru.hollowhorizon.hollowengine.common.models.PlayerTexturePreset
import ru.hollowhorizon.hollowengine.common.models.TexturePresets
import ru.hollowhorizon.hollowengine.common.scene.PrefabOp
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.TestComponentTypes
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.resetMaterials
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.setMaterial
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.nio.file.Path
import java.util.Optional
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*
import ru.hollowhorizon.hollowengine.common.models.Mesh as SceneMesh

class ModelMaterialTests {
    @Test
    fun `a material declared once and used by a mesh is listed once`() {
        val shared = PbrMaterial(name = "Body")
        val model = modelWith(listOf(shared), listOf(shared, PbrMaterial(name = "Eyes")))

        assertEquals(listOf("Body", "Eyes"), model.allMaterials().map(PbrMaterial::name))
    }

    @Test
    fun `metadata renames the materials it names and leaves the rest alone`() {
        val model = modelWith(listOf(PbrMaterial(name = "Body"), PbrMaterial(name = "material_1")))

        val metadata = ModelMetadata(materials = mapOf("skin" to "Body", "cape" to "material_1"))
        assertEquals(listOf("skin", "cape"), model.materialSlots.slots.map { it.create(metadata).name })
        assertEquals(listOf("Body", "material_1"), model.allMaterials().map(PbrMaterial::name))
    }

    @Test
    fun `a name no material has changes nothing`() {
        val model = modelWith(listOf(PbrMaterial(name = "Body")))

        val metadata = ModelMetadata(materials = mapOf("skin" to "Torso"))
        assertEquals("Body", model.materialSlots.slots.single().create(metadata).name)
    }

    @Test
    fun `duplicate names keep distinct component addresses while shared primitives use one instance`() {
        val first = PbrMaterial(name = "skin")
        val second = first.copy()
        val slots = modelWith(emptyList(), listOf(first, first, second)).materialSlots
        assertEquals(2, slots.slots.size)
        assertNotEquals(slots[first].id, slots[second].id)
        val rebuilt = modelWith(emptyList(), listOf(first.copy(), second.copy())).materialSlots
        assertEquals(slots.slots.map { it.id }, rebuilt.slots.map { it.id })
    }

    @Test
    fun `a project animation folder does not mask packaged material aliases on either side`(@TempDir root: Path) {
        val project = root.resolve("project")
        val pack = root.resolve("pack")
        val location = "test:models/entity/player.gltf".rl
        val modelFile = pack.resolve(EngineAssets.projectPath(location))
        modelFile.parent.createDirectories()
        modelFile.writeText("{}")
        val legacy = EngineAssets.projectPath(CompanionMeta.legacyMetadataLocation(location))
        pack.resolve(legacy).writeText("preload = true\n[materials]\nskin = \"material_0\"")
        val folder = project.resolve(legacy).createDirectories()
        folder.resolve("roll.anim").writeText("animation")

        val slot = modelWith(listOf(PbrMaterial(name = "material_0"))).materialSlots.slots.single()
        fun verify(alias: String) {
            val packs = listOf(pack, project).map { dir ->
                val name = dir.fileName.toString()
                PathPackResources(PackLocationInfo(name, Component.literal(name), PackSource.DEFAULT, Optional.empty()), dir)
            }
            MultiPackResourceManager(PackType.CLIENT_RESOURCES, packs).use { manager ->
                val catalog = ModelResourceCatalog.read(manager, setOf("gltf"))
                val client = catalog.metadata(location)
                val server = ModelMetadata.read(location, LogicalSide.SERVER)
                assertEquals(alias, slot.create(client).name)
                assertEquals(client, server)
                assertEquals(setOf(location), catalog.preloaded)
            }
        }

        EngineAssets.overrideProjectRoot(project).use {
            EngineAssets.registerSource(DirectoryAssetSource("pack", pack.resolve("assets"))).use {
                verify("skin")
                folder.resolve(CompanionMeta.INDEX_FILE).writeText("preload = true\n[materials]\ncustom = \"material_0\"")
                verify("custom")
            }
        }
    }

    @Test
    fun `direct model metadata outside the catalog is captured once and respects newer edits`(@TempDir root: Path) {
        val location = "test:prefabs/hero.gltf".rl
        val file = root.resolve(EngineAssets.projectPath(CompanionMeta.indexLocation(location)))
        file.parent.createDirectories()
        val snapshot = ModelMetadata(materials = mapOf("skin" to "body"))
        file.writeText(ModelMetadata.format(snapshot))
        EngineAssets.overrideProjectRoot(root).use {
            val empty = ModelResourceCatalog.EMPTY
            val loaded = assertNotNull(empty.readUnindexed(location))
            val published = empty.withLoadedMetadata(location, loaded)
            assertEquals(snapshot, published.metadata(location))
            assertNull(published.readUnindexed(location))
            val cleared = empty.withMetadata(location, ModelMetadata.EMPTY)
            assertEquals(ModelMetadata.EMPTY, cleared.withLoadedMetadata(location, loaded).metadata(location))
        }
    }

    @Test
    fun `side-specific metadata can rename a shared slot without changing its address`(@TempDir root: Path) {
        val location = "test:models/skin.gltf".rl
        val file = root.resolve(EngineAssets.projectPath(CompanionMeta.indexLocation(location)))
        file.parent.createDirectories()
        val source = PbrMaterial(name = "Body", texture = ModelTexture.Preset("#skin:Alex"))
        val model = modelWith(listOf(source), listOf(source, source))
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            types.register(SceneMesh::class)
            EngineAssets.overrideProjectRoot(root).use {
                ModelPrefabImporter.setProvider(ModelAssetProvider { model }).use {
                    fun read(side: LogicalSide, alias: String): MaterialRef.Instance {
                        file.writeText(ModelMetadata.format(ModelMetadata(materials = mapOf(alias to "Body"))))
                        val prefab = assertNotNull(ModelPrefabImporter.getOrImport(location, side))
                        val entries = prefab.ops.filterIsInstance<PrefabOp.SetComponent>()
                        val slot = entries.single { it.id == model.materialSlots.slots.single().id }
                        val instance = assertIs<MaterialInstance>(SceneComponentData.readPrefab(slot.component).data)
                        assertEquals(alias, instance.name)
                        assertEquals("#skin:Alex", instance.material.textures["Albedo"])
                        val meshes = entries.filter { it.path.isNotEmpty() }.map {
                            val mesh = assertIs<SceneMesh>(SceneComponentData.readPrefab(it.component).data)
                            assertIs<MaterialRef.Instance>(mesh.material)
                        }
                        assertEquals(2, meshes.size)
                        assertEquals(meshes.first(), meshes.last())
                        assertEquals(slot.id, meshes.first().target.id)
                        return meshes.first()
                    }
                    assertEquals(read(LogicalSide.SERVER, "skin"), read(LogicalSide.CLIENT, "actor"))
                }
            }
        }
    }

    @Test
    fun `named changes survive replacement and reset without touching another model instance`() {
        val source = PbrMaterial(name = "skin", texture = ModelTexture.of("test:original".rl))
        val model = modelWith(listOf(source), listOf(source, source))
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            types.register(SceneMesh::class)
            mountModelFlow(MutableStateFlow(model)).use { first ->
                mountModelFlow(MutableStateFlow(model)).use { second ->
                    val root = first.sceneRoot
                    val meshes = first.nodes.single().components.values.filterIsInstance<SceneMesh>()
                    assertEquals(2, meshes.size)
                    assertEquals(meshes.first().material, meshes.last().material)
                    fun apply(name: String, texture: String) {
                        root.setMaterial(MaterialRef.Inline(MaterialSpec(textures = mapOf("Albedo" to texture))), name)
                    }
                    apply("cape", "test:ignored")
                    assertEquals("test:original", meshes.first().resolveMaterial().texture.reference)
                    apply("skin", "test:replacement")
                    assertTrue(meshes.all { it.resolveMaterial().texture.reference == "test:replacement" })
                    apply("skin", "test:again")
                    assertTrue(meshes.all { it.resolveMaterial().texture.reference == "test:again" })
                    val untouched = second.nodes.single().components.values.filterIsInstance<SceneMesh>()
                    assertTrue(untouched.all { it.resolveMaterial().texture.reference == "test:original" })
                    assertEquals(ModelTexture.of("test:original".rl), source.texture)
                    root.resetMaterials("skin")
                    assertTrue(meshes.all { it.resolveMaterial().texture.reference == "test:original" })
                    assertEquals(1, root.components.values.filterIsInstance<MaterialInstance>().size)
                }
            }
        }
    }

    @Test
    fun `synthetic geometry references the same root material as authored primitives`() {
        val source = PbrMaterial(name = "metal")
        val model = modelWith(listOf(source))
        model.nodes.single().isSynthetic = true
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            types.register(SceneMesh::class)
            mountModelFlow(MutableStateFlow(model)).use { mount ->
                val geometry = mount.scenePoseNodes.getValue(0)
                val mesh = geometry.components.values.filterIsInstance<SceneMesh>().single()
                val instance = assertIs<MaterialRef.Instance>(mesh.material).target.resolve<MaterialInstance>(geometry)
                assertSame(mount.sceneRoot, assertNotNull(instance).owner)
                assertEquals("metal", instance.name)
            }
        }
    }

    @Test
    fun `texture presets parse local and named player skin, cape, and elytra and bind through ModelTexture`() {
        assertEquals(PlayerTexturePreset(PlayerSkinPart.SKIN, null), TexturePresets.parse("#skin"))
        assertEquals(PlayerTexturePreset(PlayerSkinPart.SKIN, "Notch"), TexturePresets.parse("#skin:Notch"))
        assertEquals(PlayerTexturePreset(PlayerSkinPart.CAPE, "Alex"), TexturePresets.parse(" #CAPE:Alex "))
        assertEquals(PlayerTexturePreset(PlayerSkinPart.ELYTRA, null), TexturePresets.parse("#elytra"))
        assertNull(TexturePresets.parse("minecraft:textures/entity/player/wide/steve.png"))
        assertNull(TexturePresets.parse("#unknown:Notch"))

        val parsed = MaterialSpec(textures = mapOf("Albedo" to "#skin:Notch")).resolve(PbrMaterial())
        assertEquals(ModelTexture.Preset("#skin:Notch"), parsed.texture)
        assertEquals("#skin:Notch", parsed.texture.reference)

        val inline = MaterialSpec(textures = mapOf("Albedo" to "#skin")).resolve(PbrMaterial(name = "base"))
        assertEquals(ModelTexture.Preset("#skin"), inline.texture)

        assertEquals(ModelTexture.Resource("test:foo".rl), ModelTexture.parse("test:foo"))
        assertEquals(ModelTexture.MISSING, ModelTexture.of(PbrMaterial.MISSING_TEXTURE))
        assertEquals(ModelTexture.MISSING, parsed.forDraw(1f, wireframe = true).texture)
    }

    private fun modelWith(declared: List<PbrMaterial>, onPrimitives: List<PbrMaterial> = declared): Model {
        val node = NodeDefinition(
            index = 0,
            name = "Root",
            children = mutableListOf(),
            transform = TrsTransformF(),
            mesh = Mesh(onPrimitives.map { Primitive(material = it) }, floatArrayOf()),
        )
        return Model(
            scene = 0,
            scenes = listOf(Scene(listOf(node))),
            materials = declared.toSet(),
        )
    }
}
