package ru.hollowhorizon.hollowengine.client.textures

import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.ast.GlslStage
import ru.hollowhorizon.hollowengine.client.render.shaderpatch.pbr.MaterialBakeShader
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.samplerSources
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.*
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSurface
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.*

class MaterialBakeTest {
    @Test
    fun onlyPlainRasterChannelsCanCapThePhysicalSizeOfAHighResolutionRequest() {
        val source = "test:target.png".rl
        val graph = ShaderNodeLibrary.defaultPbr()
        val code = MaterialBakeShader(graph).code
        val target = PbrMaterial(texture = ModelTexture.of(source))
        val job = MaterialBakeQueue.Job(target, code)
        val image = RasterSize(16, 16, nearest = true)
        assertNull(job.rasterSize { null })
        job.demand.request(2560, 2560, BakeChannel.COLOR)
        job.demand.raster = job.rasterSize { if (it == source) image else null }
        assertEquals(image, job.demand.raster, "Inputs ${code.inputs}, outputs ${code.linkedOutputs}, direct ${code.directInputs}")
        BakeAllocation.plan(listOf(job.demand), 8192)
        assertEquals(BakeAllocation(16, 16, setOf(BakeChannel.COLOR), nearest = true), job.demand.allocation)
        assertEquals(2560, job.demand.width)
        val solid = MaterialBakeQueue.Job(PbrMaterial(), code)
        assertEquals(1 to 1, solid.rasterSize { null }?.size)
        val procedural = graph.withNode(ShaderGraphNode("clock", "hollowengine:input/time"))
            .withLink("clock", "Time", "pbr", "Metallic")
        val dynamic = MaterialBakeQueue.Job(target, MaterialBakeShader(procedural).code)
        assertNull(dynamic.rasterSize { image })
    }

    @Test
    fun anInstanceAndAnEquivalentInlineSourceShareTheLargestDemandAcrossTheDependencyGraph() {
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            Scene(ClientSceneContext()).use { scene ->
                val host = scene.create("host")
                val shared = MaterialSpec(colors = mapOf("Tint" to Color.WHITE))
                val first = host.addComponent<MaterialInstance> {
                    name = "first"
                    material = shared
                }
                val derived = host.addComponent<MaterialInstance> {
                    material = MaterialSpec(textures = mapOf("Albedo" to host.textureSource(first)))
                }
                val queue = MaterialBakeQueue()
                val code = MaterialBakeShader(ShaderNodeLibrary.defaultPbr()).code
                val normal = queue.texture(first, BakeChannel.NORMAL, 128, 300)
                val color = queue.request(host, MaterialRef.Inline(shared), 192, 90, null)
                val parent = queue.request(host, MaterialRef.Instance(host.componentAddressOf(derived)), 384, 120, null)
                val plan = queue.plan(4096) { code }
                assertEquals(2, plan.size)
                val child = plan.first()
                assertEquals(setOf(normal, color), child.sources.toSet())
                assertEquals(listOf(parent), plan.last().sources)
                assertEquals(384, child.demand.width)
                assertEquals(300, child.demand.height)
                assertEquals(setOf(BakeChannel.COLOR, BakeChannel.NORMAL), child.demand.channels)
                first.material = MaterialSpec(textures = mapOf("Albedo" to host.textureSource(derived)))
                queue.texture(derived, BakeChannel.COLOR, 50, 50)
                assertTrue(queue.plan(4096) { code }.isEmpty())
                first.material = shared
                queue.texture(derived, BakeChannel.COLOR, 50, 50)
                assertEquals(2, queue.plan(4096) { code }.size)
                assertTrue(queue.plan(4096) { code }.isEmpty())
                assertTrue(queue.idle)
            }
        }
    }

    @Test
    fun textureRequestsShareIndependentMaximaAndOnlyReadRequestedImages() {
        val writes = MaterialWrites(MaterialBakeShader(ShaderNodeLibrary.defaultPbr()).code,
            MaterialSpec(arguments = mapOf("Metallic" to 0f)))
        val demand = BakeDemand()
        demand.include(BakeDemand().apply {
            request(80, 320, BakeChannel.NORMAL)
            request(640, 48, BakeChannel.COLOR)
        }, writes)
        assertEquals(setOf(BakeChannel.COLOR, BakeChannel.NORMAL), demand.channels)
        demand.include(BakeDemand().apply { request(128, 480, null) }, writes)
        assertEquals(640, demand.width)
        assertEquals(480, demand.height)
        assertEquals(setOf(BakeChannel.COLOR, BakeChannel.NORMAL, BakeChannel.SURFACE), demand.channels)
        demand.limit(512)
        assertEquals(512, demand.width)
        assertEquals(480, demand.height)
    }

    @Test
    fun directBaseChannelsOnlyReplaceConfiguredValuesIncludingZero() {
        val code = MaterialBakeShader(ShaderNodeLibrary.defaultPbr()).code
        val plain = MaterialWrites(code, MaterialSpec())
        assertFalse(plain.roughness || plain.metallic || plain.color || plain.emission)
        val spec = MaterialSpec(arguments = mapOf("Metallic" to 0f), colors = mapOf("Tint" to Color.WHITE))
        val explicit = MaterialWrites(code, spec)
        assertTrue(explicit.metallic)
        assertTrue(explicit.color)
        assertFalse(explicit.roughness || explicit.emission)
        val packed = MaterialWrites(code, MaterialSpec(textures = mapOf(
            "MetallicRoughnessMap" to TextureSource.Asset("test:metal.png"))))
        assertTrue(packed.metallic && packed.roughness)
        val replaced = ShaderNodeLibrary.defaultPbr().withValue("pbr", "Roughness", listOf(0.5f))
        val authored = MaterialWrites(MaterialBakeShader(replaced).code, MaterialSpec())
        assertTrue(authored.roughness)
        assertFalse(authored.metallic)
    }

    @Test
    fun onlyTimeAffectingTexturesSurvivesAndSceneReadsAreDiagnosed() {
        val graph = ShaderNodeLibrary.defaultPbr()
            .withNode(ShaderGraphNode("clock", "hollowengine:input/time"))
            .withLink("clock", "Time", "output", SurfaceOutputs.VERTEX_OFFSET)
        assertFalse(ShaderInput.TIME in MaterialBakeShader(graph).code.inputs)
        val animated = MaterialBakeShader(graph.withLink("clock", "Time", "pbr", "Metallic"))
        assertTrue(ShaderInput.TIME in animated.code.inputs)
        val stage = GlslStage.parse(animated.fragment)
        assertEquals(1, stage.function("main").calls("he_EvaluateMaterial").size)
        val screen = graph.withNode(ShaderGraphNode("depth", "hollowengine:input/scene_depth"))
            .withLink("depth", "Difference", "pbr", "Metallic")
        assertFailsWith<IllegalArgumentException> { MaterialBakeShader(screen) }
    }

    @SchemaType
    class Video : Component(), TextureProvider {
        override fun texture(output: String, context: TextureContext) = "test:video".rl
        override fun textureSize(output: String) = 320 to 180
    }

    @Test
    fun pickerRejectsDirectAndIndirectCyclesWithoutHidingOtherOutputsOnTheNode() {
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            Scene(SceneContext.SERVER_DATA).use { scene ->
                val host = scene.create("host")
                val first = host.attach(MaterialInstance("first"))
                val dependent = MaterialSpec(textures = mapOf("Albedo" to TextureSource.Output(
                    ComponentAddress(host.addressOf(host), first), "color")))
                val second = host.attach(MaterialInstance("second", dependent))
                val third = host.attach(MaterialInstance("third"))
                val candidates = host.samplerSources(host, first).map { it.target.id }.toSet()
                assertEquals(setOf(third), candidates)
                assertEquals(setOf(first, third), host.samplerSources(host, second).map { it.target.id }.toSet())
            }
        }
    }

    @Test
    fun dimensionsAndNamedOutputsFollowTheInstanceScopeWithoutDrawingOrFollowingCycles() {
        TestComponentTypes().use { types ->
            types.register(MaterialInstance::class)
            types.register("test:video".rl, Video::class)
            Scene(SceneContext.CLIENT_DATA).use { scene ->
                val host = scene.create("host")
                val video = host.addComponent<Video>()
                val material = host.addComponent<MaterialInstance> {
                    this.material = MaterialSpec(textures = mapOf("Albedo" to host.textureSource(video)))
                }
                val panel = host.create("panel")
                val ref = MaterialRef.Instance(panel.componentAddressOf(material))
                assertEquals(320 to 180, SceneTextures.size(panel, ref))
                val channels = material.cloneConfig().declaredTextureOutputs()
                assertEquals(setOf("color", "normal", "surface", "emission"), channels)
                val context = object : TextureContext {
                    override fun surface(surface: UiSurface) = null
                    override fun material(material: MaterialInstance, output: String) = "test:$output".rl
                }
                for (key in channels) {
                    val link = panel.textureSource(material, key)
                    assertEquals("test:$key".rl, link.resolve(panel)?.texture(key, context))
                }
                val self = host.textureSource(material)
                material.material = MaterialSpec(textures = mapOf("Albedo" to self))
                assertNull(SceneTextures.size(panel, ref))
                val unused = MaterialSpec(textures = mapOf("Unused" to self))
                val code = MaterialBakeShader(ShaderNodeLibrary.defaultPbr()).code
                assertTrue(code.sampledImages(unused).isEmpty())
                assertEquals(setOf(self), code.sampledImages(material.material))
            }
        }
    }
}
