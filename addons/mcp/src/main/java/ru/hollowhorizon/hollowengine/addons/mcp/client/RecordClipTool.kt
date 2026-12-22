package ru.hollowhorizon.hollowengine.addons.mcp.client

import kotlinx.coroutines.*
import ru.hollowhorizon.hollowengine.addons.mcp.*
import ru.hollowhorizon.hollowengine.api.RecordedClip
import ru.hollowhorizon.hollowengine.api.ClipOptions
import ru.hollowhorizon.hollowengine.api.ClipRecorderApi

internal fun recordClipTool(scope: CoroutineScope) = ClipSessions(scope).tool()

private class ClipSessions(private val scope: CoroutineScope) {
    private class Session(val stop: CompletableDeferred<Unit>, val result: Deferred<Result<RecordedClip>>)

    private var latest: Session? = null

    @Synchronized
    private fun start(record: suspend (Deferred<Unit>) -> RecordedClip): Session {
        check(latest?.result?.isCompleted != false) { "A recording is already in progress" }
        val stop = CompletableDeferred<Unit>()
        val task = scope.async(Dispatchers.IO) { runCatching { record(stop) } }
        return Session(stop, task).also { latest = it }
    }

    @Synchronized
    private fun current() = latest

    private fun RecordedClip.summary(fps: Int? = null) = textResult(
        "$path\n${width}x$height, " + (fps?.let { "$it fps, " } ?: "") +
            "$uniqueFrames/$frames frames captured, audio=$audio"
    )

    fun tool() = McpTool(
        name = "record_clip",
        description = """
            Record an MP4 (up to 15 minutes) under hollowengine/exports/captures. Requires Media and FFmpeg on PATH.
            Uses the game's own framebuffer. Optional Windows process audio only, no microphone.
            Returns a local file path and the number of captured and encoded frames.
            Use action=start to record in the background, status to check the latest recording,
            and stop to finalize it early. The default action=record waits for the full recording.
        """.trimIndent(),
        parameters = listOf(
            ToolParameter("action", ParameterType.STRING, "Default record", allowed = listOf("record", "start", "status", "stop")),
            ToolParameter("source", ParameterType.STRING, "Capture layer (default window)", allowed = listOf("window", "game", "world")),
            ToolParameter("region", ParameterType.STRING, "Crop in original pixels as x,y,width,height"),
            ToolParameter("duration_ms", ParameterType.INTEGER, "${ClipOptions.DURATION_MS} milliseconds, default 3000"),
            ToolParameter("fps", ParameterType.INTEGER, "${ClipOptions.FRAME_RATES}, default 15"),
            ToolParameter("max_width", ParameterType.INTEGER, "64 to 1920, default 960"),
            ToolParameter("audio", ParameterType.BOOLEAN, "Record audio from the game process on Windows, default false"),
        ),
        readOnly = false,
    ) { args ->
        val action = args.optionalString("action") ?: "record"
        if (action == "status" || action == "stop") {
            val session = current() ?: return@McpTool errorResult("No background recording")
            if (action == "stop") session.stop.complete(Unit)
            else if (!session.result.isCompleted) return@McpTool textResult("Recording in progress")
            return@McpTool session.result.await().getOrThrow().summary()
        }
        val media = ClipRecorderApi.find() ?: return@McpTool errorResult("The Media addon is not available")
        val options = ClipOptions(args.int("duration_ms", 3000), args.int("fps", 15), args.boolean("audio", false))
        val source = CaptureSource.valueOf(args.optionalString("source")?.uppercase() ?: "WINDOW")
        val crop = args.optionalString("region")?.let(PixelRegion::parse)
        val width = args.int("max_width", 960)
        if (width !in 64..1920) throw ToolInputException("Expected max_width between 64 and 1920")
        suspend fun record(stop: Deferred<Unit>?): RecordedClip {
            var started = false
            return media.record(options) frame@{
                if (started && stop?.isCompleted == true) return@frame null
                started = true
                val frame = FrameCapture.capture(source, null, crop) ?: error("No frame within 10 seconds")
                frame.image(width)
            }
        }
        if (action == "start") {
            start { record(it) }
            textResult("Recording started. Use action=status or action=stop.")
        } else record(null).summary(options.fps)
    }
}
