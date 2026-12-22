package ru.hollowhorizon.hollowengine.api

import ru.hollowhorizon.hollowengine.common.addons.HollowAddonManager
import java.awt.image.BufferedImage
import java.nio.file.Path

/** Supplies frames on demand. The caller owns rendering, the media addon owns timing and encoding. */
interface ClipRecorderApi {
    suspend fun record(options: ClipOptions, nextFrame: suspend () -> BufferedImage): RecordedClip

    companion object {
        fun find(): ClipRecorderApi? = HollowAddonManager.find()
    }
}

data class ClipOptions(val durationMillis: Int, val fps: Int, val audio: Boolean) {
    init {
        require(durationMillis in 250..15_000 && fps in 1..30) { "Expected 250–15000 ms at 1–30 fps" }
    }
}

data class RecordedClip(
    val path: Path, val width: Int, val height: Int, val frames: Int, val uniqueFrames: Int, val audio: Boolean,
)
