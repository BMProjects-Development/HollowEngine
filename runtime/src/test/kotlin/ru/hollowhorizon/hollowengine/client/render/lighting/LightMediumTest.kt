package ru.hollowhorizon.hollowengine.client.render.lighting

import org.joml.Matrix4f
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.samplerSources
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentJson
import ru.hollowhorizon.hollowengine.client.ui.inspector.materialSpecOrNull
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.textureSource
import ru.hollowhorizon.hollowengine.common.ui.scene.textureOutputsOf
import kotlin.test.*

class LightMediumTest {
    private val types = TestComponentTypes()

    @BeforeTest
    fun register() {
        types.register(PointLight::class)
        types.register(SpotLight::class)
        types.register(MaterialInstance::class)
        types.register(Mesh::class)
    }

    @AfterTest
    fun unregister() = types.close()

    @Test
    fun `a synchronized medium follows edits and leaves no stale source in a reused light record`() {
        val material = MaterialSpec(DEFAULT_BEAM_MATERIAL, arguments = mapOf("Density" to 0.6f))
        val medium = LightMedium(enabled = true, shared = true, material = MaterialRef.Inline(material))
        val json = ComponentJson.format
        val encoded = json.encodeToJsonElement(LightMedium.serializer(), medium)
        assertEquals(medium, json.decodeFromJsonElement(LightMedium.serializer(), encoded))
        for (lamp in listOf(PointLight(), SpotLight())) {
            Scene(SceneContext.SERVER).use { server ->
                val root = server.create("lamp")
                val id = root.attach(lamp)
                val sync = SceneFieldSync()
                server.onChanged.register { sync.record(it) }
                Scene(ClientSceneContext()).use { client ->
                    val mirror = client.create(root.name)
                    val pool = mutableListOf<SceneLight>()
                    fun sample(): SceneLight {
                        val collector = SceneLightCollector(Vector3d(), Matrix4f(), Matrix4f(), pool)
                        collector.collect(client, SceneWorldSpace.IDENTITY)
                        return collector.finish().single()
                    }
                    sync.baseline(root).applyTo(mirror)
                    val initial = sample()
                    assertNull(initial.volumeSource)
                    val received = assertIs<LightSource>(mirror.component(id))
                    val config = ComponentConfig.snapshot(received).with(LightSource::volume, medium)
                    assertEquals(material, config.materialSpecOrNull())
                    lamp.volume = config[LightSource::volume]
                    assertNotNull(sync.drain(root)).applyTo(mirror)
                    assertSame(received, sample().volumeSource)
                    assertEquals(medium, received.volume)
                    assertContentEquals(floatArrayOf(0.6f), ComponentFields.read(received, "volume.material.material.arguments.Density"))
                    lamp.volume = medium.copy(enabled = false)
                    assertNotNull(sync.drain(root)).applyTo(mirror)
                    val disabled = sample()
                    assertSame(initial, disabled)
                    assertNull(disabled.volumeSource)
                }
            }
        }
    }

    @Test
    fun `medium and projection dependencies survive configuration snapshots alongside all mesh layers`() {
        Scene(SceneContext.SERVER).use { scene ->
            val host = scene.create("host")
            val provider = host.addComponent<MaterialInstance>()
            val color = host.textureSource(provider)
            val emission = host.textureSource(provider, MaterialInstance.EMISSION)
            val normal = host.textureSource(provider, MaterialInstance.NORMAL)
            val shared = MaterialRef.Instance(host.componentAddressOf(provider))
            val inline = MaterialRef.Inline(MaterialSpec(DEFAULT_BEAM_MATERIAL, textures = mapOf("Noise" to emission)))
            val spot = SpotLight(projection = LightProjection(normal), volume = LightMedium(true, material = inline))
            val point = PointLight(volume = LightMedium(true, material = shared))
            val mesh = Mesh(material = shared, layers = listOf(MaterialRef.Resource(DEFAULT_BEAM_MATERIAL), inline, shared))
            for ((component, expected) in listOf(
                spot to listOf(emission, normal), point to listOf(color), mesh to listOf(color, emission, color),
            )) {
                assertEquals(expected, textureOutputsOf(component))
                assertEquals(expected, textureOutputsOf(ComponentConfig.snapshot(component)))
            }
        }
    }

    @Test
    fun `a volume remains referenceable without advertising nonexistent baked images`() {
        val path = "test:lights/atmosphere.material"
        val volume = ShaderNodeLibrary.defaultVolume()
        try {
            ShaderMaterials.changed(path, volume)
            Scene(SceneContext.SERVER_DATA).use { scene ->
                val node = scene.create("root")
                val instance = node.addComponent<MaterialInstance> { material = MaterialSpec(path) }
                val lamp = node.addComponent<PointLight> {
                    this.volume = LightMedium(enabled = true, material = MaterialRef.Instance(node.componentAddressOf(instance)))
                }
                assertTrue(node.samplerSources(node).isEmpty())
                assertEquals(listOf(node.textureSource(instance)), textureOutputsOf(lamp))
                val mixed = volume.withNode(ShaderGraphNode("surface", ShaderNodeLibrary.UNLIT))
                    .withLink("surface", "BSDF", "output", "Surface")
                ShaderMaterials.changed(path, mixed)
                assertEquals(instance.textureOutputs, node.samplerSources(node).map { it.output }.toSet())
            }
        } finally {
            ShaderMaterials.changed(path, null)
        }
    }
}
