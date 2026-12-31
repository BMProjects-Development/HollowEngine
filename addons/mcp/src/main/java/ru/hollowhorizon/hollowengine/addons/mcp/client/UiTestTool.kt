package ru.hollowhorizon.hollowengine.addons.mcp.client

import io.modelcontextprotocol.kotlin.sdk.types.ContentBlock
import io.modelcontextprotocol.kotlin.sdk.types.ImageContent
import io.modelcontextprotocol.kotlin.sdk.types.TextContent
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import net.minecraft.client.Minecraft
import ru.hollowhorizon.hollowengine.addons.mcp.*
import ru.hollowhorizon.hollowengine.addons.mcp.tools.report
import ru.hollowhorizon.hollowengine.client.scripting.ConsoleScripts
import ru.hollowhorizon.hollowengine.client.ui.HollowUiSurface
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeScale
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import ru.hollowhorizon.hollowengine.client.ui.style.HssCompiler
import ru.hollowhorizon.hollowengine.client.ui.style.parseHss
import ru.hollowhorizon.hollowengine.client.ui.style.resolved
import ru.hollowhorizon.hollowengine.client.ui.testing.*
import ru.hollowhorizon.hollowengine.common.scripting.ScriptingEnvironment
import java.util.Base64
import kotlin.math.ceil
import kotlin.math.floor

private val uiLock = Mutex()

internal fun uiTestTool() = McpTool(
    name = "ui_test",
    description = """
        Runs a Kotlin coroutine against a temporary HollowUiSurface or the live IDE in the main window.
        Preview example: content { Text("Hello", id = "greeting") }; frames(2); tree(); capture("result")
        IDE example: tree("cutscene"); log(node("#my-button")); click("#my-button"); capture("after")
        Selectors are #id, .tag or exact text. Use find(selector) for multiple matches. Coordinates are logical.
        Available: frames(n), hover(x,y), press(x,y), dragTo(x,y), release(), click(x,y), scroll(x,y,dy),
        key(GLFW_KEY_ENTER), type("value"), hit(x,y), check(...), log(value), tree(filter,limit,offset),
        capture(label,selector) (up to 4 images). Preview frames advance by 1/60 s. Leading imports allowed.
        IDE actions affect real documents. No operating system input is sent.
    """.trimIndent(),
    parameters = listOf(
        ToolParameter("code", ParameterType.STRING, "Kotlin scenario body", required = true),
        ToolParameter("target", ParameterType.STRING, "Preview by default", allowed = listOf("preview", "ide")),
        ToolParameter("hss", ParameterType.STRING, "Optional stylesheet for a preview surface"),
        ToolParameter("width", ParameterType.INTEGER, "Preview width (640)"),
        ToolParameter("height", ParameterType.INTEGER, "Preview height (360)"),
        ToolParameter("max_width", ParameterType.INTEGER, "Maximum returned image width (1280)"),
    ),
    readOnly = false,
) { args ->
    if (!ScriptingEnvironment.isAvailable()) return@McpTool errorResult(COMPILER_MISSING)
    val live = args.optionalString("target") == "ide"
    val hss = args.optionalString("hss")
    if (live && hss != null) throw ToolInputException("A test stylesheet requires target=preview")
    val width = args.int("width", 640)
    val height = args.int("height", 360)
    if (width !in 1..3840 || height !in 1..2160) throw ToolInputException("Invalid preview dimensions")
    val limit = args.int("max_width", 1280).coerceIn(64, 3840)
    val code = args.string("code").lines()
    val imports = code.takeWhile { it.isBlank() || it.trimStart().startsWith("import ") || it.trimStart().startsWith("//") }
    val script = """
        import androidx.compose.runtime.*
        import org.lwjgl.glfw.GLFW.*
        import ru.hollowhorizon.hollowengine.client.ui.*
        import ru.hollowhorizon.hollowengine.client.ui.layout.*
        import ru.hollowhorizon.hollowengine.client.ui.widgets.*
        import ru.hollowhorizon.hollowengine.client.ui.testing.UiScenario
    """.trimIndent() + "\n" + imports.joinToString("\n") + "\nUiScenario {\n" + code.drop(imports.size).joinToString("\n") + "\n}"
    val compiled = ConsoleScripts.evaluate(script)
    if (compiled.result.isFailure) return@McpTool report("client", compiled)
    val test = compiled.result.getOrThrow().value as? UiScenario ?: error("No UI scenario returned by the compiler")
    val lines = StringBuilder()
    val images = mutableListOf<FramePixels>()
    fun log(line: String) {
        if (lines.length < OUTPUT_LIMIT) lines.appendLine(line.take(OUTPUT_LIMIT))
    }
    fun save(label: String, pixels: FramePixels) {
        images += pixels
        log("$label (${pixels.width}x${pixels.height})")
    }
    val mc = Minecraft.getInstance()
    val ok = uiLock.withLock {
        // The game dispatcher measures delays in ticks. UI scripts and timeouts need wall time.
        withContext(mc.asCoroutineDispatcher()) {
            withTimeoutOrNull(20_000) {
                val surface = if (live) null else HollowUiSurface(
                    stylesheet = hss?.let { HssCompiler().compile(parseHss(it).resolved()) },
                )
                UiProbe(surface, width, height, ::log, ::prepareUiPreview) { frame, rect, label ->
                    require(images.size < 4) { "At most four captures per scenario" }
                    if (live) save(label, CaptureSource.WINDOW.read(mc, rect?.pixels(HollowIdeScale.factor())))
                    else renderUiPreview(frame, width, height) { id ->
                        save(label, FramePixels.read(id, width, height, rect?.pixels(1f)))
                    }
                }.use { probe ->
                    if (live) probe.frames()
                    test.block(probe)
                    true
                }
            }
        }
    }
    if (ok == null) return@McpTool errorResult("UI test timed out. Check that the window is not minimized.")
    contentResult(buildList<ContentBlock> {
        add(TextContent(truncate(lines.toString().ifBlank { "UI test completed" })))
        for (pixels in images) add(ImageContent(Base64.getEncoder().encodeToString(pixels.image(limit).png()), "image/png"))
    })
}

private fun UiRect.pixels(scale: Float): PixelRegion {
    val left = floor(x * scale).toInt()
    val top = floor(y * scale).toInt()
    return PixelRegion(left, top, ceil((x + width) * scale).toInt() - left, ceil((y + height) * scale).toInt() - top)
}
