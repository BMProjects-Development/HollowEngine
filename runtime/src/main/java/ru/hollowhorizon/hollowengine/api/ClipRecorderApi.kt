package ru.hollowhorizon.hollowengine.api

import ru.hollowhorizon.hollowengine.common.addons.HollowAddonManager
import java.awt.image.BufferedImage
import java.nio.file.Path

/** Supplies frames on demand. The caller owns rendering, the media addon owns timing and encoding. */
interface ClipRecorderApi {
    suspend fun record(options: ClipOptions, nextFrame: suspend () -> BufferedImage?): RecordedClip

    companion object {
        fun find(): ClipRecorderApi? = HollowAddonManager.find()
    }
}

data class ClipOptions(val durationMillis: Int, val fps: Int, val audio: Boolean) {
    init {
        require(durationMillis in DURATION_MS && fps in FRAME_RATES) {
            "Expected $DURATION_MS ms at $FRAME_RATES fps"
        }
    }

    companion object {
        val DURATION_MS = 250..900_000
        val FRAME_RATES = 1..30
    }
}

data class RecordedClip(
    val path: Path, val width: Int, val height: Int, val frames: Int, val uniqueFrames: Int, val audio: Boolean,
)
