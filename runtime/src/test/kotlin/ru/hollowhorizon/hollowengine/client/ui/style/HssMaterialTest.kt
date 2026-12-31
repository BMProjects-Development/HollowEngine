package ru.hollowhorizon.hollowengine.client.ui.style

import kotlinx.serialization.json.Json
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.ui.scene.SceneStyleModifiers
import ru.hollowhorizon.hollowengine.common.ui.scene.UiBackground
import kotlin.test.*

class HssMaterialTest {
    private val name = "test:materials/paint.post"
    private val graph = ShaderNodeLibrary.defaultPost().copy(properties = listOf(
        ShaderGraphProperty("Strength", default = listOf(0.25f)),
        ShaderGraphProperty("Shift", ShaderType.VEC2, listOf(0f, 1f)),
        ShaderGraphProperty("Tint", ShaderType.COLOR, listOf(0f, 0f, 0f, 1f)),
        ShaderGraphProperty("Noise", ShaderType.TEXTURE, texture = "test:old.png"),
    ))

    @Test
    fun `addon filter shorthand disappears from parsing and completion when unregistered`() {
        val slot = HssSlot("effects", HssValueKind.FILTER)
        val alias = HssFilterAlias("paint-tint", name, listOf("Strength", "Tint"), "0.5, white")
        HssFilterAlias.point.register("test:paint-tint".rl, alias).use {
            assertContains(slot.candidates(), "paint-tint(0.5, white)")
            val effect = assertIs<UiFilterEffect.Shader>(parseFilterChain("paint-tint(0.25, #ffffff)").effects.single())
            assertEquals(0.25f, effect.arguments["Strength"])
            assertEquals(Color.WHITE, effect.colors["Tint"])
        }
        assertFalse("paint-tint(0.5, white)" in slot.candidates())
        assertFailsWith<IllegalArgumentException> { parseFilterChain("paint-tint(0.5)") }
    }

    @Test
    fun `an imported material can paint and filter repeatedly in order`() {
        val document = parseHss("""@import "test:paint.hss";
            .panel { background: ${'$'}paint; filter: ${'$'}paint blur(3px) ${'$'}paint; backdrop-filter: ${'$'}paint; }
        """.trimIndent())
        val scope = HssScope.of(document, HssImportReader {
            """${'$'}amount: 0.75;
                ${'$'}paint: shader("$name", Strength: ${'$'}amount, Shift: vec2(2, 1), Tint: #FFFFFF, Noise: image("test:noise.png"));
            """.trimIndent()
        })
        val result = compileHss(document, scope = scope).rules.single().patch.modifiers().flattenModifiers().toStylePatch().resolve()
        val instance = material(name) {
            float("Strength", 0.75f)
            vec2("Shift", 2f, 1f)
            color("Tint", Color.WHITE)
            texture("Noise", "test:noise.png")
        }
        assertEquals(UiPaint.Shader(instance), result[UiProps.Background])
        assertTrue(instance.problems(graph).isEmpty())
        assertEquals(listOf(instance, UiFilterEffect.Blur(3f), instance), result.filter.effects)
        assertEquals(instance, result.backdropFilter.effects.single())
        assertFailsWith<IllegalArgumentException> { parseMaterial("$name, X: 1, X: 2") }
        assertFailsWith<IllegalArgumentException> { parseMaterial("$name, X: vec3(1,2)") }
    }

    @Test
    fun `transitions fill omissions and keep textures and unlike graphs discrete`() {
        val a = material(name)
        val b = material(name) {
            float("Strength", 0.75f)
            vec2("Shift", 2f, 3f)
            color("Tint", Color.WHITE)
            texture("Noise", "test:other.png")
        }
        val half = interpolateMaterial(a, b, 0.5f, graph)
        assertEquals(0.5f, half.arguments["Strength"])
        assertEquals(listOf(1f, 2f), half.vectors["Shift"])
        assertEquals(Color(0.5f, 0.5f, 0.5f), half.colors["Tint"])
        assertTrue(half.textures.isEmpty())
        assertEquals(b, interpolateMaterial(a, b, 1f, graph))
        assertEquals(a, interpolateMaterial(a, b.copy(name = "other"), 0.5f, graph))
    }

    @Test
    fun `animation addresses round trip escaped keys and bindings stay in memory only`() {
        val shader = material(name) {
            float("Weight") { it * 2f }
            vec2("a.#%2E", 0.5f, 1f)
        }
        assertEquals(0.5f, (shader.bindings.getValue("Weight") as MaterialBinding.Scalar).read(0.25f))
        val decoded = Json.decodeFromString<UiFilterEffect.Shader>(Json.encodeToString(UiFilterEffect.Shader.serializer(), shader))
        assertEquals(shader.copy(bindings = emptyMap()), decoded)
        val component = UiBackground()
        SceneStyleModifiers.write(component, UiProps.Background, UiPaint.Shader(shader))
        val path = "background.material.vectors.a%2E%23%252E#2.0"
        assertTrue(ComponentFields.animatable(component).any { it.name == path }, ComponentFields.animatable(component).map { it.name }.toString())
        assertEquals(0.5f, ComponentFields.read(component, path)?.single())
    }
}
