package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.client.Minecraft
import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.core.BlockPos
import net.minecraft.world.level.ChunkPos
import ru.hollowhorizon.hollowengine.HollowEngine
import ru.hollowhorizon.hollowengine.client.ui.HollowUiFrame
import ru.hollowhorizon.hollowengine.client.ui.ide.preview.watchCameraChunks
import ru.hollowhorizon.hollowengine.client.ui.scene.forEachVisibleWorldCamera
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.scene.worldPosition
import ru.hollowhorizon.hollowengine.common.scene.needsWorldChunks

/** Client thread. Subscribe before sending the first playhead so a remote batch cannot miss the tiled cache. */
@ClientOnly
internal class CutsceneChunkWatch(private val level: ClientLevel, private val stream: CutsceneStream) {
    private val gate = CameraChunkGate { level.hasChunk(it.x, it.z) }
    private val subscription = level.watchCameraChunks(gate::changed)
    private var lastReport: Long? = null
    private var started = false
    var generation = 0L
    val waiting get() = lastReport == null || gate.waiting

    fun prepare(run: CutsceneRun, frame: HollowUiFrame, now: Long): Boolean {
        val report = lastReport
        frame.forEachVisibleWorldCamera { camera ->
            if (!camera.needsWorldChunks) return@forEachVisibleWorldCamera
            val point = camera.sceneObject?.worldPosition() ?: return@forEachVisibleWorldCamera
            if (point.isFinite) gate.request(ChunkPos(BlockPos.containing(point.x, point.y, point.z)))
        }
        val ready = gate.ready(now) { missing ->
            HollowEngine.LOGGER.warn("Timed out waiting for camera chunks in {} at {} s near {}", run.path, run.seconds, missing)
        }
        if (report == null || ready && !started || now - report >= REPORT_INTERVAL) {
            started = started || ready
            CutsceneProgressPacket(stream.id, run.seconds, started, generation = generation).send()
            lastReport = now
        }
        return ready
    }

    fun release(notifyServer: Boolean, reason: CutsceneResult) {
        subscription.close()
        if (notifyServer && Minecraft.getInstance().level === level) CutsceneProgressPacket(stream.id, null, result = reason).send()
    }

    private companion object {
        const val REPORT_INTERVAL = 200_000_000L
    }
}

/** Meshing the center needs its neighbors. The rest of the view can fill in while the shot plays. */
internal class CameraChunkGate(private val loaded: (ChunkPos) -> Boolean) {
    private class Entry(var present: Boolean, var frame: Long)
    private val required = mutableMapOf<ChunkPos, Entry>()
    private var frame = 0L
    private var started: Long? = null
    private var expired = false
    val waiting get() = started != null && !expired

    fun changed(pos: ChunkPos, present: Boolean) {
        required[pos]?.present = present
    }

    fun request(center: ChunkPos) {
        for (x in -1..1) for (z in -1..1) {
            val pos = ChunkPos(center.x + x, center.z + z)
            required.getOrPut(pos) { Entry(loaded(pos), frame) }.frame = frame
        }
    }

    fun ready(now: Long, timeout: (ChunkPos) -> Unit): Boolean {
        required.values.removeIf { it.frame != frame }
        frame++
        val missing = required.entries.firstOrNull { !it.value.present }?.key
        if (missing == null) {
            started = null
            expired = false
            return true
        }
        val since = started ?: now.also { started = it }
        if (!expired && now - since >= TIMEOUT_NANOS) {
            expired = true
            timeout(missing)
        }
        return false
    }

    private companion object {
        const val TIMEOUT_NANOS = 8_000_000_000L
    }
}
