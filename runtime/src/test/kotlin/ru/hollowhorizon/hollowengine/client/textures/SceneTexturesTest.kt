package ru.hollowhorizon.hollowengine.client.textures

import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resolveMaterial
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.*
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.*

class SceneTexturesTest {
    @SchemaType
    @TextureOutputs("color", "mask")
    class Source(var frame: Int = 0) : Component(), TextureProvider {
        override fun texture(output: String, context: TextureContext) = "test:${output}_$frame".rl
    }

    @Test
    fun liveOutputsAreScopedToTheMaterialAndSampledBeforeBatching() {
        TestComponentTypes().use { types ->
            types.register("test:provider".rl, Source::class)
            types.register(MaterialInstance::class)
            types.register(Mesh::class)
            Scene(ClientSceneContext()).use { scene ->
                val host = scene.create("host")
                val source = host.addComponent<Source>()
                val spec = MaterialSpec(textures = mapOf(
                    "Albedo" to host.textureSource(source),
                    "EmissionMap" to host.textureSource(source, "mask"),
                ))
                val instance = host.addComponent<MaterialInstance> { material = spec }
                val child = host.create("mesh")
                val mesh = child.addComponent<Mesh> { material = MaterialRef.Instance(child.componentAddressOf(instance)) }
                val material = mesh.resolveMaterial()
                val first = material.forDraw(1f, false)
                assertEquals(ModelTexture.of("test:color_0".rl), first.texture)
                assertEquals(ModelTexture.of("test:mask_0".rl), first.maps["EmissionMap"])
                source.frame = 2
                val next = material.forDraw(1f, false)
                assertEquals(ModelTexture.of("test:color_2".rl), next.texture)
                assertEquals(ModelTexture.of("test:color_0".rl), first.texture)
                assertEquals(TextureSource.Asset("test:mask_2"), SceneTextures.snapshot(host, spec).textures["EmissionMap"])
                host.setComponentEnabled(source.componentId, false)
                assertNull(SceneTextures.resolve(host, spec.textures.getValue("Albedo")))
                host.setComponentEnabled(source.componentId, true)
                assertEquals("test:color_2".rl, SceneTextures.resolve(host, spec.textures.getValue("Albedo")))
                host.detach(source.componentId)
                assertNull(SceneTextures.resolve(host, spec.textures.getValue("Albedo")))
            }
        }
    }

    @Test
    fun assetNamesAndNamedOutputsRoundTripTogether() {
        TestComponentTypes().use { types ->
            types.register("test:provider".rl, Source::class)
            Scene(SceneContext.CLIENT_DATA).use { scene ->
                val node = scene.create("root")
                val provider = node.addComponent<Source>()
                assertEquals(setOf("color", "mask"), provider.cloneConfig().declaredTextureOutputs())
                assertFailsWith<IllegalArgumentException> { node.textureSource(provider, "absent") }
                val material = MaterialSpec(textures = mapOf(
                    "Albedo" to TextureSource.Asset("#skin:Alex"),
                    "Mask" to node.textureSource(provider, "mask"),
                ))
                val encoded = NBTFormat.serialize(MaterialSpec.serializer(), material)
                val decoded = NBTFormat.deserialize(MaterialSpec.serializer(), encoded)
                assertEquals(material, decoded)
                assertSame(provider, (decoded.textures["Mask"] as TextureSource.Output).resolve(node))
            }
        }
    }
}
