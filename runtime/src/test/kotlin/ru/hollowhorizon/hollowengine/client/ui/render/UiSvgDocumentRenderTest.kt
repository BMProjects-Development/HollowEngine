package ru.hollowhorizon.hollowengine.client.ui.render

import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.layout.UiLayoutPipeline
import ru.hollowhorizon.hollowengine.client.ui.scroll.UiScrollState
import ru.hollowhorizon.hollowengine.client.ui.shape.*
import ru.hollowhorizon.hollowengine.client.ui.style.UiModifierResolver
import ru.hollowhorizon.hollowengine.client.ui.style.UiPaint
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.utils.Color
import java.awt.geom.Area
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

class UiSvgDocumentRenderTest {
    @Test
    fun `demo shapes keep contours for external fill and stroke without painting them as images`() {
        val hexagon = parseResource("/assets/hollowengine/ui/shapes/hexagon.svg")
        val badge = parseResource("/assets/hollowengine/ui/shapes/badge-check.svg")
        val underline = parseResource("/assets/hollowengine/ui/shapes/underline.svg")
        for (document in listOf(hexagon, badge, underline)) {
            assertTrue(renderDocument(document, 60f, 60f).isEmpty())
        }
        val clip = SvgPathShape(hexagon.path, hexagon.viewBox).createPath(UiShapeSize(60f, 60f)).toAwtPath()
        assertTrue(clip.contains(30.0, 30.0) && !clip.contains(1.0, 1.0))
        assertEquals(2, badge.path.commands.count { it is UiPathCommand.MoveTo })
        assertEquals(1, badge.path.commands.count { it == UiPathCommand.Close })
        assertEquals(2, underline.path.commands.count { it is UiPathCommand.CubicTo })
        assertIs<UiPathCommand.CubicTo>(underline.path.commands.last())
    }

    @Test
    fun `unpainted subpaths retain transforms and remain open across use references`() {
        val document = SvgFileParser.parse("""
            <svg viewBox="0 0 20 20" fill="none">
              <defs><path id="line" d="M1 1L4 2"/></defs>
              <g transform="translate(2 3)"><path d=""/><use href="#line"/><use href="#line" y="5"/></g>
            </svg>
        """.trimIndent())
        assertEquals(SvgPathParser.parse("M3 4L6 5M3 9L6 10"), document.path)
    }

    @Test
    fun `unpainted bounds do not cover the visible icon or its clip`() {
        val document = SvgFileParser.parse("""
            <svg viewBox="0 0 20 20">
              <rect width="20" height="20" fill="none"/>
              <circle cx="10" cy="10" r="4"/>
            </svg>
        """.trimIndent())
        val silhouette = document.path.toAwtPath()
        assertTrue(silhouette.contains(10.0, 10.0) && !silhouette.contains(1.0, 1.0))
        assertEquals(1, renderDocument(document, 20f, 20f).size)
    }

    @Test
    fun `empty malformed and missing resources show a cached placeholder until reloaded`(@TempDir project: Path) {
        val id = "svg_test:shape.svg"
        val file = project.resolve("assets/svg_test/shape.svg")
        Files.createDirectories(file.parent)
        EngineAssets.overrideProjectRoot(project).use {
            val invalidSources = listOf(
                null,
                "<svg",
                """<svg viewBox="0 0 10 10"/>""",
                """<svg viewBox="0 0 10 10"><path d="M1 2"/></svg>""",
                """<svg viewBox="0 0 0 0" width="10" height="10"><rect width="2" height="2"/></svg>""",
            )
            for (source in invalidSources) {
                if (source != null) Files.writeString(file, source)
                HollowUiResourceAccess.clearCache()
                val placeholder = svgResourceDocument(id)
                assertSame(placeholder, svgResourceDocument(id))
                assertTrue(renderDocument(placeholder, 16f, 16f).isNotEmpty())
                assertTrue(svgResource(id).createPath(UiShapeSize(16f, 16f)).toAwtPath().contains(8.0, 8.0))
            }
            Files.writeString(file, """<svg viewBox="0 0 10 10"><rect width="2" height="3"/></svg>""")
            HollowUiResourceAccess.clearCache()
            val recovered = svgResource(id).createPath(UiShapeSize(10f, 10f)).toAwtPath()
            assertTrue(recovered.contains(1.0, 1.0) && !recovered.contains(5.0, 5.0))
        }
    }

    @Test
    fun `stroke-only svg keeps independent elements and native paint`() {
        val document = parseResource("/assets/hollowengine/textures/gui/icons/light_spot.svg")
        val commands = renderDocument(document, 120f, 120f)

        assertEquals(6, document.elements.size)
        assertEquals(document.elements.size, commands.size)
        commands.forEach { command ->
            assertEquals(UiResolvedPaint.None, command.stroke)
            assertEquals(Color.WHITE, assertIs<UiResolvedPaint.Color>(command.fill).color)
        }
    }

    @Test
    fun `short RGBA fill combines its alpha with element and fill opacity`() {
        val document = SvgFileParser.parse("""
            <svg viewBox="0 0 10 10">
              <rect width="10" height="10" fill="#3698" opacity="0.5" fill-opacity="0.5"/>
            </svg>
        """.trimIndent())

        val fill = assertIs<UiResolvedPaint.Color>(renderDocument(document, 10f, 10f).single().fill)
        assertEquals(0x22336699, fill.color.toArgb())
    }

    @Test
    fun `closed stroke outline does not cover its hollow center`() {
        val document = parseResource("/assets/hollowengine/textures/gui/icons/light_spot.svg")
        val shape = SvgPathShape(document.elements.first().path, document.viewBox)
        val command = renderDocument(document, 120f, 120f).first()
        val batch = UiPathTileBatch()

        batch.append(command, command.transform)
        batch.prepareCpu()

        val path = shape.createPath(UiShapeSize(120f, 120f))
        assertTrue(!Area(path.toAwtPath()).contains(62.5, 42.5), "AWT stroke outline unexpectedly covers center")
        assertTrue(!batch.coversLocalPoint(62.5f, 42.5f), "Tile raster unexpectedly covers center")
    }

    @Test
    fun `pipeline keeps element colors and gaussian blur without synthetic geometry`() {
        val document = parseResource("/assets/hollowengine/ui/shapes/demo-pipeline.svg")
        val commands = renderDocument(document, 398f, 126f)

        assertEquals(document.elements.size, commands.size)
        assertEquals(1, commands.count { it.blurRadius > 0f })
        assertTrue(commands.all { it.fill is UiResolvedPaint.Color })
        assertTrue(commands.map { (it.fill as UiResolvedPaint.Color).color }.distinct().size >= 4)

        val nativeBatch = UiPathTileBatch()
        commands.forEach { nativeBatch.append(it, it.transform) }
        val legacyBatch = UiPathTileBatch()
        val combined = commands.first().copy(
            shape = SvgPathShape(document.path, document.viewBox),
            fill = UiResolvedPaint.Color(Color.WHITE),
            stroke = UiResolvedPaint.Color(Color.WHITE),
            strokeWidth = 1f,
            blurRadius = 0f,
        )
        legacyBatch.append(combined, combined.transform)

        assertTrue(nativeBatch.computeSegmentIndexCapacity < legacyBatch.computeSegmentIndexCapacity)
        assertTrue(document.elements[1].path.commands.count { it is UiPathCommand.CubicTo } >= 4)
    }

    @Test
    fun `quest map shows both halves of the route and complete pins inside the group clip`() {
        val document = parseResource("/assets/hollowengine/ui/shapes/demo-quest-map.svg")
        val image = UiSvgRasterizer.render(document, 220, 140)
        fun rgb(x: Int, y: Int) = image.getRGB(x, y) and 0xffffff
        assertEquals(0xffb95c, rgb(54, 73))
        assertEquals(0xffb95c, rgb(152, 40))
        assertEquals(0x61d6a8, rgb(30, 85))
        assertEquals(0x61d6a8, rgb(181, 67))
        assertEquals(0x142033, rgb(38, 85))
        assertEquals(0x142033, rgb(188, 67))
        assertEquals(0xd6e6ff, rgb(110, 10))
    }

    @Test
    fun `nested clips intersect in owner coordinates and respect clip-rule independently of stroke`() {
        val document = SvgFileParser.parse("""
            <svg viewBox="0 0 40 30">
              <defs>
                <clipPath id="window">
                  <path fill="none" stroke="red" stroke-width="8" clip-rule="evenodd"
                        d="M0 0H20V20H0Z M6 6H14V14H6Z"/>
                </clipPath>
                <clipPath id="column"><rect width="12" height="30"/></clipPath>
              </defs>
              <g transform="translate(5 4)" clip-path="url(#window)">
                <g transform="translate(4 0)" clip-path="url(#column)">
                  <rect x="-10" width="40" height="30"/>
                </g>
              </g>
            </svg>
        """.trimIndent())
        val path = document.path.toAwtPath()
        assertTrue(path.contains(10.0, 12.0) && path.contains(20.0, 12.0))
        assertTrue(!path.contains(15.0, 12.0) && !path.contains(8.0, 12.0))
        assertTrue(!path.contains(10.0, 25.0))
    }

    @Test
    fun `a design tool's gradient fill spans the box it is drawn into`() {
        val document = parseResource("/assets/hollowengine/textures/gui/icons/success.svg")
        val gradient = assertIs<UiPaint.LinearGradient>(document.elements.first().paint)

        // The icon's own axis runs down and to the left, so the angle has to as well.
        assertTrue(gradient.angleDegrees > 180f && gradient.angleDegrees < 270f, "angle ${gradient.angleDegrees}")
        assertEquals(0f, gradient.stops.first().offset)
        assertEquals(1f, gradient.stops.last().offset)
        assertTrue(gradient.stops.zipWithNext().all { (a, b) -> a.offset <= b.offset }, "stops out of order")
        assertTrue(gradient.stops.any { it.color.g > it.color.r }, "the green of the authored gradient is gone")
    }

    @Test
    fun `a mask's backing sheet is never painted over the icon`() {
        val document = parseResource("/assets/hollowengine/textures/gui/icons/changed.svg")

        // The icon's masks each carry a white rectangle covering everything, which is theirs to cut
        assertTrue(
            document.elements.none { element ->
                element.paint == UiPaint.Color(Color.WHITE) &&
                        (element.path.bounds()?.width ?: 0f) >= document.viewBox.width
            },
            "a mask's own sheet ended up among the drawn elements",
        )
    }

    @Test
    fun `a shadow spelled out as filter primitives does not blur the shape it belongs to`() {
        val document = parseResource("/assets/hollowengine/textures/gui/icons/changed.svg")
        val effects = document.elements.flatMap { it.filterEffects }

        val shadow = assertIs<UiSvgFilterEffect.DropShadow>(effects.first { it is UiSvgFilterEffect.DropShadow })
        assertEquals(1.6f, shadow.offsetX)
        assertEquals(1.6f, shadow.offsetY)
        assertTrue(shadow.color.r > 0.9f && shadow.color.b < 0.3f, "shadow lost its color: ${shadow.color}")

        assertEquals(1, effects.count { it is UiSvgFilterEffect.GaussianBlur })
    }

    @Test
    fun `complex svg demos stay within bounded tile budgets`() {
        val resources = listOf(
            "/assets/hollowengine/textures/gui/icons/light_spot.svg",
            "/assets/hollowengine/ui/shapes/demo-pipeline.svg",
            "/assets/hollowengine/ui/shapes/demo-quest-map.svg",
            "/assets/hollowengine/ui/shapes/demo-viewport-stack.svg",
        )

        for (resource in resources) {
            val document = parseResource(resource)
            val commands = renderDocument(document, document.viewBox.width, document.viewBox.height)
            val batch = UiPathTileBatch()
            commands.forEach { batch.append(it, it.transform) }

            assertTrue(batch.segmentCount < 4_096, "$resource produced ${batch.segmentCount} segments")
            assertTrue(batch.candidateCount < 16_384, "$resource produced ${batch.candidateCount} candidates")
            assertTrue(
                batch.computeSegmentIndexCapacity < 1_000_000,
                "$resource reserved ${batch.computeSegmentIndexCapacity} segment indices",
            )
        }
    }

    private fun renderDocument(
        document: UiSvgPathDocument,
        width: Float,
        height: Float,
    ): List<DrawShapeCommand> {
        val node = BoxNode(
            modifiers = listOf(
                Modifier.size(width.px, height.px).drawBehind { drawSvg(document) },
            ),
        )
        val root = BoxNode(measurePolicy = UiMeasurePolicies.Column).also { it.children += node }
        UiModifierResolver().resolve(root, animate = false)
        val layout = UiLayoutPipeline().compute(root, width, height, UiScrollState())
        return UiCommandRenderer().collect(root, layout).filterIsInstance<DrawShapeCommand>()
    }

    private fun parseResource(path: String) = SvgFileParser.parse(
        checkNotNull(javaClass.getResourceAsStream(path)) { "Missing test resource $path" }
            .bufferedReader()
            .use { it.readText() },
    )
}

private fun UiPathTileBatch.coversLocalPoint(x: Float, y: Float): Boolean {
    val vertices = java.nio.FloatBuffer.allocate(vertexFloatCount)
    val tiles = java.nio.IntBuffer.allocate(tileIntCount)
    val indices = java.nio.IntBuffer.allocate(segmentIndexCount)
    val segments = java.nio.FloatBuffer.allocate(segmentFloatCount)
    writeVertices(vertices)
    writeTiles(tiles)
    writeSegmentIndices(indices)
    writeSegments(segments)

    var vertexOffset = 0
    while (vertexOffset < vertices.position()) {
        val tileIndex = vertices[vertexOffset + 5].toInt()
        val maxX = vertices[vertexOffset + UiPathTileBatch.VertexStride * 2 + 3]
        val maxY = vertices[vertexOffset + UiPathTileBatch.VertexStride + 4]
        val minX = vertices[vertexOffset + 3]
        val minY = vertices[vertexOffset + 4]
        if (x >= minX && x <= maxX && y >= minY && y <= maxY) {
            val tileOffset = tileIndex * UiPathTileBatch.TileStride
            if (tiles[tileOffset + 3] and UiPathTileBatch.TileFullCoverage != 0) return true
            var winding = 0
            val segmentStart = tiles[tileOffset]
            val segmentCount = tiles[tileOffset + 1]
            for (index in 0 until segmentCount) {
                val segmentOffset = indices[segmentStart + index] * UiPathTileBatch.SegmentStride
                val x0 = segments[segmentOffset]
                val y0 = segments[segmentOffset + 1]
                val x1 = segments[segmentOffset + 2]
                val y1 = segments[segmentOffset + 3]
                if (!((y0 <= y && y1 > y) || (y1 <= y && y0 > y))) continue
                val crossingX = x0 + (x1 - x0) * (y - y0) / (y1 - y0)
                if (crossingX <= x) winding += if (y1 > y0) 1 else -1
            }
            return winding != 0
        }
        vertexOffset += UiPathTileBatch.VertexStride * 6
    }
    return false
}
