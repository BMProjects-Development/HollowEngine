import kotlinx.coroutines.flow.MutableStateFlow
import net.minecraft.network.chat.Component
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.PathPackResources
import net.minecraft.server.packs.repository.PackSource
import net.minecraft.server.packs.resources.MultiPackResourceManager
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.models.bbmodel.BBTexture
import ru.hollowhorizon.hollowengine.client.models.bbmodel.BlockBenchModel
import ru.hollowhorizon.hollowengine.client.models.bbmodel.BlockBenchModelLoader
import ru.hollowhorizon.hollowengine.client.models.gltf.GltfFile
import ru.hollowhorizon.hollowengine.client.models.gltf.GltfTexture
import ru.hollowhorizon.hollowengine.client.models.internal.*
import ru.hollowhorizon.hollowengine.client.models.internal.manager.ModelResourceCatalog
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resolve
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resolveMaterial
import ru.hollowhorizon.hollowengine.client.scene.mountModelFlow
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.common.animation.ClipClock
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.files.DirectoryAssetSource
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.models.MaterialBlend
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
import ru.hollowhorizon.hollowengine.common.scene.Scene as ComponentScene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.TestComponentTypes
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.resetMaterials
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.setMaterial
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.setMaterialTexture
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import java.util.Base64
import java.util.Optional
import java.util.UUID
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import kotlin.test.*
import ru.hollowhorizon.hollowengine.common.models.Mesh as SceneMesh

class ModelMaterialTests {
    private fun Model.imported(metadata: ModelMetadata): List<MaterialInstance> = buildList {
        forEachMaterial(metadata) { _, create -> add(create()) }
    }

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
        assertEquals(listOf("skin", "cape"), model.imported(metadata).map { it.name })
        assertEquals(listOf("Body", "material_1"), model.allMaterials().map(PbrMaterial::name))
    }

    @Test
    fun `a name no material has changes nothing`() {
        val model = modelWith(listOf(PbrMaterial(name = "Body")))

        val metadata = ModelMetadata(materials = mapOf("skin" to "Torso"))
        assertEquals("Body", model.imported(metadata).single().name)
    }

    @Test
    fun `duplicate names keep distinct component addresses while shared primitives use one instance`() {
        val first = PbrMaterial(name = "skin")
        val second = first.copy()
        val model = modelWith(emptyList(), listOf(first, first, second))
        assertEquals(2, model.importedMaterials.size)
        assertNotEquals(model.materialId(first), model.materialId(second))
        val rebuilt = modelWith(emptyList(), listOf(first.copy(), second.copy()))
        assertEquals(model.importedMaterials.keys.toList(), rebuilt.importedMaterials.keys.toList())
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

        val model = modelWith(listOf(PbrMaterial(name = "material_0")))
        fun verify(alias: String) {
            val packs = listOf(pack, project).map { dir ->
                val name = dir.fileName.toString()
                PathPackResources(PackLocationInfo(name, Component.literal(name), PackSource.DEFAULT, Optional.empty()), dir)
            }
            MultiPackResourceManager(PackType.CLIENT_RESOURCES, packs).use { manager ->
                val catalog = ModelResourceCatalog.read(manager, setOf("gltf"))
                val client = catalog.metadata(location)
                val server = ModelMetadata.read(location, LogicalSide.SERVER)
                assertEquals(alias, model.imported(client).single().name)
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
    fun `side-specific metadata can rename a shared component without changing its address`(@TempDir root: Path) {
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
                        val component = entries.single { it.id == model.materialId(source) }
                        val instance = assertIs<MaterialInstance>(SceneComponentData.readPrefab(component.component).data)
                        assertEquals(alias, instance.name)
                        assertEquals(TextureSource.Asset("#skin:Alex"), instance.material.textures["Albedo"])
                        val meshes = entries.filter { it.path.isNotEmpty() }.map {
                            val mesh = assertIs<SceneMesh>(SceneComponentData.readPrefab(it.component).data)
                            assertIs<MaterialRef.Instance>(mesh.material)
                        }
                        assertEquals(2, meshes.size)
                        assertEquals(meshes.first(), meshes.last())
                        assertEquals(component.id, meshes.first().target.id)
                        return meshes.first()
                    }
                    assertEquals(read(LogicalSide.SERVER, "skin"), read(LogicalSide.CLIENT, "actor"))
                }
            }
        }
    }

    @Test
    fun `imported meshes share a draw snapshot until the instance or its asset changes`() {
        fun asset(path: String): Model {
            val source = PbrMaterial(name = "skin", texture = ModelTexture.of(path.rl))
            return modelWith(listOf(source), listOf(source, source))
        }
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            types.register(SceneMesh::class)
            val flow = MutableStateFlow(asset("test:original"))
            mountModelFlow(flow).use { mount ->
                fun snapshot(): PbrMaterial {
                    val meshes = mount.nodes.single().components.values.filterIsInstance<SceneMesh>()
                    val first = meshes.first().resolveMaterial()
                    assertSame(first, meshes.last().resolveMaterial())
                    return first
                }

                val original = snapshot()
                assertSame(original, snapshot())
                val material = mount.sceneRoot.components.values.filterIsInstance<MaterialInstance>().single()
                material.material = material.material.copy(arguments = mapOf("Heat" to 0.5f))
                val edited = snapshot()
                assertNull(original.surface.arguments["Heat"])
                assertEquals(0.5f, edited.surface.arguments["Heat"])
                assertSame(edited, snapshot())

                mount.sceneRoot.resetMaterials()
                assertNull(snapshot().surface.arguments["Heat"])
                flow.value = asset("test:changed")
                mount.ensureReady()
                assertEquals("test:changed", snapshot().texture.reference)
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
                        root.setMaterial(name, MaterialSpec(textures = mapOf("Albedo" to TextureSource.Asset(texture))))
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
    fun `name edits find unreferenced components and preserve unrelated mesh bindings`() {
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            types.register(SceneMesh::class)
            ComponentScene(SceneContext.SERVER).use { scene ->
                val root = scene.create("actor")
                val child = root.create("coat")
                val sibling = scene.create("other")
                val original = MaterialSpec("test:silk.material", arguments = mapOf("Roughness" to 0.6f))
                val first = MaterialInstance("old", original)
                val second = MaterialInstance("paint")
                val untouched = MaterialInstance("paint")
                val firstId = root.attach(first)
                val secondId = child.attach(second)
                sibling.attach(untouched)
                val mesh = SceneMesh(material = MaterialRef.Resource("test:unrelated.material"))
                child.attach(mesh)
                first.name = "paint"

                val replacement = MaterialSpec(
                    "test:metal.material", arguments = mapOf("Metallic" to 1f),
                    textures = mapOf("NormalMap" to TextureSource.Asset("test:normal.png")),
                )
                root.setMaterial("old", replacement)
                assertEquals(original, first.material)
                root.setMaterial("paint", replacement)
                assertEquals(replacement, first.material)
                assertEquals(replacement, second.material)
                assertNotSame(first.material, second.material)
                assertSame(first, root.component(firstId))
                assertSame(second, child.component(secondId))
                assertEquals(MaterialSpec(), untouched.material)

                child.setMaterialTexture("paint", "#skin:Alex")
                assertEquals(replacement, first.material)
                assertEquals(replacement.copy(textures = replacement.textures + ("Albedo" to TextureSource.Asset("#skin:Alex"))), second.material)
                root.resetMaterials()
                assertEquals(original, first.material)
                assertEquals("paint", first.name)
                assertEquals(MaterialSpec(), second.material)
                assertEquals(MaterialRef.Resource("test:unrelated.material"), mesh.material)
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
    fun `only active graph time inputs split batches and queued times remain stable`() {
        val path = "test:materials/clock.material"
        val graph = ShaderNodeLibrary.defaultPbr().withNode(ShaderGraphNode("time", "hollowengine:input/time"))
        val spec = MaterialSpec(graph = path)
        val clock = ClipClock()
        val player = Any()
        try {
            clock.sample(player, 1f)
            ShaderMaterials.changed(path, graph)
            val still = spec.resolve(PbrMaterial(), clock = clock)
            assertSame(still, still.forDraw(1f, false))
            assertEquals(spec.resolve(PbrMaterial(), clock = ClipClock()), still)
            ShaderMaterials.changed(path, graph.withLink("time", "Sine", "pbr", "Roughness"))
            val animated = spec.resolve(PbrMaterial(), clock = clock)
            val first = animated.forDraw(1f, false)
            assertSame(first, animated.forDraw(1f, false))
            clock.sample(player, 2f)
            assertEquals(2f, animated.forDraw(1f, false).clipTime)
            assertEquals(1f, first.clipTime)
            clock.release(player)
            assertNull(animated.forDraw(1f, false).clipTime)
        } finally {
            ShaderMaterials.changed(path, null)
        }
    }

    @Test
    fun `published defaults supersede imported values and reject stale property types`() {
        val path = "test:materials/retyped.material"
        val graph = ShaderGraph(properties = listOf(
            ShaderGraphProperty("Roughness", default = listOf(0.1f)),
            ShaderGraphProperty("Offset", ShaderType.VEC2, listOf(2f, 3f)),
            ShaderGraphProperty("Emission", ShaderType.COLOR, listOf(1f, 0f, 0f, 1f)),
            ShaderGraphProperty("Layer", ShaderType.TEXTURE),
        ))
        val base = PbrMaterial(surface = MaterialSpec(
            arguments = mapOf("Roughness" to 0.9f, "Metallic" to 0.5f),
            colors = mapOf("Emission" to Color.BLACK),
            vectors = mapOf("Offset" to listOf(1f, 2f)),
            textures = mapOf("Layer" to TextureSource.Asset("test:layer.png")),
        ))
        try {
            ShaderMaterials.changed(path, graph)
            val oldVector = listOf(0.7f, 0.8f, 0.9f)
            val stale = MaterialSpec(path, vectors = mapOf("Roughness" to oldVector, "Offset" to oldVector, "Emission" to oldVector))
            val resolved = stale.resolve(base).surface
            assertEquals(0.1f, resolved.arguments["Roughness"])
            assertEquals(0.5f, resolved.arguments["Metallic"])
            assertEquals(listOf(2f, 3f), resolved.vectors["Offset"])
            assertEquals(Color(1f, 0f, 0f), resolved.colors["Emission"])
            assertEquals(TextureSource.Asset("test:layer.png"), resolved.textures["Layer"])
            assertEquals(oldVector, stale.vectors["Roughness"])
            val matching = stale.copy(vectors = mapOf("Roughness" to listOf(0.4f), "Emission" to oldVector + 1f))
            val edited = matching.resolve(base).surface
            assertEquals(0.4f, edited.arguments["Roughness"])
            assertEquals(oldVector + 1f, edited.vectors["Emission"])
            assertFalse("Emission" in edited.colors)
        } finally {
            ShaderMaterials.changed(path, null)
        }
    }

    @Test
    fun `server material data preserves automatic Blockbench transparency on the client`() {
        val image = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB).apply { setRGB(0, 0, 0x7FFFFFFF) }
        val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        val texture = BBTexture(source = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes))
        val model = BlockBenchModel(textures = listOf(texture, texture.copy(renderMode = "additive")))
        val id = "test:models/glass.bbmodel".rl
        val server = BlockBenchModelLoader.convert(model, id, LogicalSide.SERVER)
        val client = BlockBenchModelLoader.convert(model, id, LogicalSide.CLIENT)
        try {
            val spec = server.materials.first().specification()
            val base = client.materials.first()
            assertEquals(spec, base.specification())
            assertEquals(MaterialBlend.BLEND, spec.resolve(base).blend)
            assertEquals(MaterialBlend.OPAQUE, spec.copy(state = spec.state.copy(blend = MaterialBlend.OPAQUE)).resolve(base).blend)
            assertEquals(MaterialBlend.ADDITIVE, server.materials.last().specification().state.blend)
        } finally {
            client.destroy()
        }
    }

    @Test
    fun `embedded gltf textures keep dotted directories and model names in their addresses`() {
        val file = GltfFile.fromJson("""{
            "asset":{"version":"2.0"}, "images":[{"uri":"data:image/png;base64,AA=="}],
            "textures":[{"source":0},{"source":0}]
        }""")
        file.updateReferences()
        fun texture(model: String, index: Int) =
            GltfTexture.Info(index).getTexture(file, model.rl, LogicalSide.SERVER)
        val first = texture("test:models.v2/actor.a.glb", 0)
        assertEquals(first, texture("test:models.v2/actor.a.glb", 1))
        assertNotEquals(first, texture("test:models.v2/actor.b.glb", 0))
        assertNotEquals(first, texture("test:models.v1/actor.a.glb", 0))
        assertNotEquals(first, texture("test:models.v2/actor.a.gltf", 0))
        assertNotEquals(first, texture("test:models.v2/actor.a.glb.gz", 0))
        val old = MaterialSpec(textures = mapOf(ModelProperties.ALBEDO to TextureSource.Asset("test:models/unnamed_texture_0")))
        val imported = PbrMaterial(texture = ModelTexture.of(first))
        assertEquals(first, old.resolve(imported).texture.resourceLocation())
        val alternate = texture("test:models.v2/actor.a.gltf", 0)
        assertEquals(alternate, old.resolve(PbrMaterial(texture = ModelTexture.of(alternate))).texture.resourceLocation())
        assertEquals(TextureSource.Asset("test:models/unnamed_texture_0"), old.textures[ModelProperties.ALBEDO])
    }

    @Test
    fun `texture presets parse local and named player skin, cape, and elytra and bind through ModelTexture`() {
        assertEquals(PlayerTexturePreset(PlayerSkinPart.SKIN, null), TexturePresets.parse("#skin"))
        assertEquals(PlayerTexturePreset(PlayerSkinPart.SKIN, "Notch"), TexturePresets.parse("#skin:Notch"))
        assertEquals(PlayerTexturePreset(PlayerSkinPart.CAPE, "Alex"), TexturePresets.parse(" #CAPE:Alex "))
        assertEquals(PlayerTexturePreset(PlayerSkinPart.ELYTRA, null), TexturePresets.parse("#elytra"))
        assertNull(TexturePresets.parse("minecraft:textures/entity/player/wide/steve.png"))
        assertNull(TexturePresets.parse("#unknown:Notch"))
        val uuid = UUID.randomUUID()
        val byId = assertIs<ModelTexture.Preset>(ModelTexture.parse("#skin:$uuid"))
        assertEquals(uuid, byId.source?.playerId)
        assertNull(ModelTexture.parse("#unknown:$uuid"))

        val parsed = MaterialSpec(textures = mapOf("Albedo" to TextureSource.Asset("#skin:Notch"))).resolve(PbrMaterial())
        assertEquals(ModelTexture.Preset("#skin:Notch"), parsed.texture)
        assertEquals("#skin:Notch", parsed.texture.reference)

        val inline = MaterialSpec(textures = mapOf("Albedo" to TextureSource.Asset("#skin"))).resolve(PbrMaterial(name = "base"))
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
            materials = declared,
        )
    }
}
