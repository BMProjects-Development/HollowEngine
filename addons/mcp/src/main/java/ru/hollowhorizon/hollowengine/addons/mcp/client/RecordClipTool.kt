package ru.hollowhorizon.hollowengine.addons.mcp.client

import ru.hollowhorizon.hollowengine.addons.mcp.*
import ru.hollowhorizon.hollowengine.api.ClipOptions
import ru.hollowhorizon.hollowengine.api.ClipRecorderApi

internal fun recordClipTool() = McpTool(
    name = "record_clip",
    description = """
        Record a short MP4 under hollowengine/exports/captures. Requires Media and FFmpeg on PATH.
        Uses the game's own framebuffer. Optional Windows process audio only, no microphone.
        Returns a local file path and the number of captured and encoded frames.
        Start an animation before recording or trigger it concurrently with a separate request.
    """.trimIndent(),
    parameters = listOf(
        ToolParameter("source", ParameterType.STRING, "Capture layer (default window)", allowed = listOf("window", "game", "world")),
        ToolParameter("region", ParameterType.STRING, "Crop in original pixels as x,y,width,height"),
        ToolParameter("duration_ms", ParameterType.INTEGER, "250 to 15000 milliseconds, default 3000"),
        ToolParameter("fps", ParameterType.INTEGER, "1 to 30, default 15"),
        ToolParameter("max_width", ParameterType.INTEGER, "64 to 1920, default 960"),
        ToolParameter("audio", ParameterType.BOOLEAN, "Record audio from the game process on Windows, default false"),
    ),
    readOnly = false,
) { args ->
    val media = ClipRecorderApi.find() ?: return@McpTool errorResult("The Media addon is not available")
    val options = ClipOptions(args.int("duration_ms", 3000), args.int("fps", 15), args.boolean("audio", false))
    val source = CaptureSource.valueOf(args.optionalString("source")?.uppercase() ?: "WINDOW")
    val crop = args.optionalString("region")?.let(PixelRegion::parse)
    val width = args.int("max_width", 960)
    if (width !in 64..1920) throw ToolInputException("Expected max_width between 64 and 1920")
    val clip = media.record(options) {
        val frame = FrameCapture.capture(source, null, crop) ?: error("No frame within 10 seconds")
        frame.image(width)
    }
    textResult("${clip.path}\n${clip.width}x${clip.height}, ${options.fps} fps, ${clip.uniqueFrames}/${clip.frames} frames captured, audio=${clip.audio}")
}
