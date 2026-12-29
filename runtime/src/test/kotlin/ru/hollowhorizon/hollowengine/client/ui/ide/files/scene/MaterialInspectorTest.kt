package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import kotlinx.coroutines.runBlocking
import net.minecraft.resources.ResourceLocation
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.inspector.textureReferenceExists
import ru.hollowhorizon.hollowengine.client.ui.inspector.parameterPath
import ru.hollowhorizon.hollowengine.client.ui.inspector.resetParameter
import ru.hollowhorizon.hollowengine.client.ui.inspector.staleMaterialTracks
import ru.hollowhorizon.hollowengine.client.ui.inspector.hasImportedValue
import ru.hollowhorizon.hollowengine.client.ui.style.problems
import ru.hollowhorizon.hollowengine.common.media.VideoPlayerComponent
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.MaterialState
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.util.UUID
import kotlin.test.*

class MaterialInspectorTest {
    @Test
    fun `a prefab texture picker distinguishes players even when both use the same video`() {
        TestComponentTypes().use { types ->
            types.register(VideoPlayerComponent::class)
            Scene(SceneContext.SERVER_DATA).use { scene ->
                val root = scene.create("cinema")
                val screen = root.create("screen")
                val first = root.attach(VideoPlayerComponent("demo:videos/intro.mp4"))
                val second = root.attach(VideoPlayerComponent("demo:videos/intro.mp4"))
                val outputs = screen.samplerSources(root)
                assertEquals(setOf(first, second), outputs.map { it.target.id }.toSet())
                for (choice in outputs) {
                    assertEquals("color", choice.output)
                    assertSame(root.component(choice.target.id), choice.target.resolveComponent(screen))
                }
                root.detach(first)
                assertEquals(second, screen.samplerSources(root).single().target.id)
            }
        }
    }

    @Test
    fun `state tracks are matched against the material even when an override has the same name`() {
        val source = MaterialSpec(state = MaterialState(alphaCutoff = 0.2f))
        val tracks = listOf("material.state.alphaCutoff", "material.state.depthWrite", "material.arguments.alphaCutoff")
        val stale = staleMaterialTracks(source, source.editorValues(), "material", tracks, setOf("alphaCutoff"))
        assertEquals(tracks.drop(1), stale)
    }

    @Test
    fun `virtual images and project files pass validation while unresolved paths still fail`() = runBlocking {
        val embedded = ResourceLocation.parse("test:models/avatar/unnamed_texture_0")
        val file = ResourceLocation.parse("test:textures/skin.png")
        suspend fun valid(path: String, presets: Boolean = false) =
            textureReferenceExists(path, presets, file = { it == file }, registered = { it == embedded })

        assertTrue(valid(embedded.toString()))
        assertTrue(valid(file.toString()))
        assertTrue(valid("#skin:Alex", presets = true))
        assertFalse(valid("#skin:Alex"))
        assertFalse(valid("test:models/avatar/unnamed_texture_1"))
        assertFalse(valid("test:not valid"))
    }

    @Test
    fun `adding and resetting model channels preserves the other overrides and the source material`() {
        val texture = "test:models/avatar/unnamed_texture_0"
        val tint = Color(0.9f, 0.6f, 0.3f, 1f)
        val inherited = MaterialSpec(
            textures = mapOf(ModelProperties.ALBEDO to TextureSource.Asset(texture)),
            colors = mapOf(ModelProperties.TINT to tint),
            arguments = mapOf(ModelProperties.ROUGHNESS to 0.35f),
        )
        val definition = ShaderNodeLibrary.defaultPbr()
        val parameters = definition.modelParameters(ShaderGraphCompiler.compile(definition), inherited).associateBy { it.name }
        val initial = MaterialSpec(arguments = mapOf(ModelProperties.METALLIC to 0.8f)).editorValues()
        val keys = listOf(ModelProperties.ALBEDO, ModelProperties.TINT, ModelProperties.ROUGHNESS)
        val edited = keys.fold(initial) { material, key -> material.withParameter(assertNotNull(parameters[key])) }
        assertTrue(keys.none(initial::overridesParameter))
        assertTrue(keys.all(edited::overridesParameter))
        assertEquals(texture, edited.textures[ModelProperties.ALBEDO])
        assertEquals(tint, edited.colors[ModelProperties.TINT])
        assertEquals(0.35f, edited.arguments[ModelProperties.ROUGHNESS])
        assertEquals(initial, keys.fold(edited) { material, key -> material.withoutParameter(key) })
        assertTrue(definition.properties.isEmpty())
    }

    @Test
    fun `an author supplied default retains its own type and value instead of a built-in channel`() {
        val layer = ShaderGraphProperty(ModelProperties.TINT, ShaderType.VEC3, listOf(0.1f, 0.2f, 0.3f))
        val graph = ShaderNodeLibrary.defaultPbr().withProperty(layer)
        val properties = graph.modelParameters(ShaderGraphCompiler.compile(graph), MaterialSpec(colors = mapOf(ModelProperties.TINT to Color.WHITE)))
        val material = MaterialSpec().editorValues().withParameter(properties.single { it.name == layer.name })
        assertEquals(layer.default, material.vectors[layer.name])
        assertFalse(layer.name in material.colors)
    }

    @Test
    fun `switching graphs preserves overrides and escaped vector track names`() {
        val property = ShaderGraphProperty("layer.1#UV", ShaderType.VEC2, listOf(0.1f, 0.3f))
        val graph = ShaderGraph().withProperty(property)
        val material = MaterialSpec().editorValues().withParameter(property)
        val changed = material.copy(name = "test:plain.material")
        assertEquals(setOf(property.name), changed.problems(ShaderGraph()).keys)
        assertTrue(changed.problems(graph).isEmpty())
        assertEquals("material.material.vectors.layer%2E1%23UV#2", changed.parameterPath("material.material", property))
        assertEquals(property.default, changed.vectors[property.name])
    }

    @Test
    fun `a reset preserves the storage used by a keyed vector exposed as a color`() {
        val property = ShaderGraphProperty("Tint", ShaderType.COLOR, listOf(1f, 0.9f, 0.8f, 1f))
        val original = MaterialSpec(vectors = mapOf(property.name to listOf(1f, 1f, 1f, 1f))).editorValues()
        val reset = original.resetParameter(property, keyed = true)
        assertEquals(property.default, reset.vectors[property.name])
        assertEquals(original.parameterPath("material", property), reset.parameterPath("material", property))
        assertFalse(original.resetParameter(property, keyed = false).overridesParameter(property.name))
    }

    @Test
    fun `editing material textures preserves component outputs and clears only the replaced binding`() {
        val output = TextureSource.Output(ComponentAddress(SceneAddress.self(), UUID.randomUUID()), "color")
        val image = TextureSource.Asset("test:base.png")
        val initial = MaterialSpec(textures = mapOf("Preview" to output, "Albedo" to image))
        val edited = initial.editorValues().withSource("Albedo", output)
        assertEquals(initial.textures, initial.editorValues().editorTextures())
        assertEquals(mapOf("Preview" to output, "Albedo" to output), edited.editorTextures())
        assertEquals(mapOf("Preview" to output, "Albedo" to image), edited.withSource("Albedo", image).editorTextures())
        assertEquals(mapOf("Albedo" to output), edited.withoutParameter("Preview").editorTextures())
    }

    @Test
    fun `map strength follows effective overrides and the original mesh normal fallback`() {
        val source = MaterialSpec(textures = mapOf(
            ModelProperties.NORMAL_MAP to TextureSource.Asset("test:normal.png"),
            ModelProperties.OCCLUSION_MAP to TextureSource.Asset("test:ao.png"),
        ))
        val definition = ShaderNodeLibrary.defaultPbr()
        val code = ShaderGraphCompiler.compile(definition)
        fun missing(key: String, base: MaterialSpec?, overrides: Map<String, TextureSource> = emptyMap()): String? {
            val graph = definition.copy(properties = definition.modelParameters(code, base))
            return graph.missingModelTexture(assertNotNull(graph.property(key)), overrides, base)?.name
        }
        val normal = ModelProperties.NORMAL_SCALE
        val ao = ModelProperties.OCCLUSION_STRENGTH
        assertEquals(ModelProperties.NORMAL_MAP, missing(normal, null))
        assertEquals(ModelProperties.OCCLUSION_MAP, missing(ao, null))
        assertNull(missing(normal, source))
        assertNull(missing(ao, source))
        val empty = TextureSource.Asset("")
        val missingNormal = TextureSource.Asset(PbrMaterial.MISSING_NORMAL.toString())
        val output = TextureSource.Output(ComponentAddress(SceneAddress.self(), UUID.randomUUID()), "color")
        assertNull(missing(normal, null, mapOf(ModelProperties.NORMAL_MAP to output)))
        assertNull(missing(normal, source, mapOf(ModelProperties.NORMAL_MAP to empty)))
        assertEquals(ModelProperties.OCCLUSION_MAP, missing(ao, source, mapOf(ModelProperties.OCCLUSION_MAP to empty)))
        assertEquals(ModelProperties.NORMAL_MAP, missing(normal, source, mapOf(ModelProperties.NORMAL_MAP to missingNormal)))
        assertNull(missing(normal, null, source.textures))
        assertNull(missing(ao, null, source.textures))
    }

    @Test
    fun `editing one channel does not offer resets on unrelated imported values`() {
        val source = MaterialSpec(arguments = mapOf("Metallic" to 0f, "Roughness" to 1f))
        val edited = source.copy(arguments = source.arguments + ("Metallic" to 0.6f))
        assertTrue(edited.hasImportedValue("Roughness", source))
        assertFalse(edited.hasImportedValue("Metallic", source))
        assertFalse(edited.hasImportedValue("Roughness", null))
    }
}
