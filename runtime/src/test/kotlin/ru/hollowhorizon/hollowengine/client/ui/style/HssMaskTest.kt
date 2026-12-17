package ru.hollowhorizon.hollowengine.client.ui.style

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.ui.flattenModifiers
import ru.hollowhorizon.hollowengine.client.ui.toStylePatch
import kotlin.test.*

/**
 * `mask: linear-gradient(...)` follows CSS closely enough that a recipe copied from the web works,
 * which is only true if the defaults match: top-to-bottom without an angle, and stops without a
 * position spread evenly between the ones that have one.
 */
class HssMaskTest {
    @Test
    fun `application masks follow their own filters through changes to content opacity`() {
        val style = styleOf("""
            filter: masked(grayscale(50%), source-alpha) blur(4px)
                masked(shader("test:ghost.material", Strength: 0.4), image("test:mask.png"), red, invert, 10%, 80%);
            mask: linear-gradient(white, transparent);
            backdrop-filter: masked(blur(8px), radial-gradient(white, transparent));
        """.trimIndent())
        val chain = style.filter
        assertEquals(4, chain.effects.size)
        assertEquals(UiFilterEffect.Grayscale(0.5f), chain.effects.first())
        assertEquals(UiFilterMask.Input.SourceAlpha, chain.masks[0]?.input)
        assertNull(chain.masks[1])
        val image = assertNotNull(chain.masks[2])
        assertEquals(MaskChannel.RED, assertIs<UiFilterMask.Input.Image>(image.input).channel)
        assertTrue(image.inverted)
        assertEquals(0.1f, image.low)
        assertEquals(0.8f, image.high)
        assertNull(chain.masks[3])
        assertTrue(assertIs<UiFilterMask.Input.Gradient>(style.backdropFilter.masks.single()?.input).radial)
    }

    @Test
    fun `invalid ranges and nested application masks are rejected`() {
        assertFailsWith<IllegalArgumentException> { parseFilterChain("masked(blur(1px), source-alpha, 0.7, 0.4)") }
        assertFailsWith<IllegalArgumentException> { parseFilterChain("masked(masked(blur(1px), source-alpha), source-alpha)") }
    }

    private fun styleOf(hss: String) =
        compileHss(".x { $hss }").rules.single().patch.modifiers().flattenModifiers().toStylePatch().resolve()

    private fun mask(gradient: String) = assertNotNull(styleOf("mask: $gradient;").filter.linearMask())

    @Test
    fun `all stops survive parsing and interpolation including a hard edge`() {
        val gradient = mask("linear-gradient(90deg, transparent, white 20%, white 40%, transparent 40%, white 75%, transparent)")
        val other = gradient.copy(stops = gradient.stops.map { it.copy(alpha = 0f) })
        val middle = assertIs<UiFilterEffect.LinearMask>(gradient.interpolate(other, 0.5f))
        assertEquals(listOf(0f, 0.2f, 0.4f, 0.4f, 0.75f, 1f), middle.stops.map { it.position })
        assertEquals(listOf(0f, 0.5f, 0.5f, 0f, 0.5f, 0f), middle.stops.map { it.alpha })
    }

    @Test
    fun `oversized masks are rejected before rendering`() {
        val stops = List(UiFilterEffect.LinearMask.MAX_STOPS + 1) { "white" }.joinToString(",")
        val problem = assertFailsWith<IllegalArgumentException> { parseMask("linear-gradient($stops)") }
        assertContains(problem.message.orEmpty(), UiFilterEffect.LinearMask.MAX_STOPS.toString())
    }

    @Test
    fun `the everyday recipe reads as written`() {
        val gradient = mask("linear-gradient(to bottom, transparent, white 20%, white 80%, transparent)")

        assertEquals(180f, gradient.angle)
        assertEquals(listOf(0f, 0.2f, 0.8f, 1f), gradient.stops.map { it.position })
        assertEquals(listOf(0f, 1f, 1f, 0f), gradient.stops.map { it.alpha })
    }

    @Test
    fun `stops without a position are spread evenly`() {
        val gradient = mask("linear-gradient(transparent, white, white, transparent)")

        assertEquals(listOf(0f, 1f / 3f, 2f / 3f, 1f), gradient.stops.map { it.position })
        // No angle written means top to bottom, as in CSS.
        assertEquals(180f, gradient.angle)
    }

    @Test
    fun `only the alpha of a stop matters`() {
        // Black and white both show; `transparent` and an explicit alpha hide.
        val gradient = mask("linear-gradient(black, #ffffff, rgba(255, 0, 0, 0.25), transparent)")

        assertEquals(listOf(1f, 1f, 0.25f, 0f), gradient.stops.map { it.alpha })
    }

    @Test
    fun `a masked node is composited on its own layer`() {
        // Without this the mask would have nothing to apply to: the node has to be drawn to a texture.
        assertTrue(mask("linear-gradient(to bottom, white, transparent)").requiresLayer)
    }

    @Test
    fun `none clears the mask and leaves other filters alone`() {
        val style = styleOf("filter: blur(4px); mask: linear-gradient(white, transparent); mask: none;")

        assertNull(style.filter.linearMask())
        assertEquals(listOf(UiFilterEffect.Blur(4f)), style.filter.effects, "the blur must survive clearing the mask")
    }

    @Test
    fun `a gradient the shader cannot express is reported, not silently mangled`() {
        fun apply(gradient: String) {
            val modifier = assertNotNull(HssSchema.compile("mask", gradient))
            listOf(modifier).flattenModifiers().toStylePatch().resolve()
        }

        assertFailsWith<IllegalArgumentException> { apply("radial-gradient(white, transparent)") }
        assertFailsWith<IllegalArgumentException> { apply("linear-gradient()") }
    }
}
