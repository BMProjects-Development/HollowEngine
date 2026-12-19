package ru.hollowhorizon.hollowengine.common.network

import net.minecraft.server.level.ChunkTrackingView
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.bridge.world.CameraChunkRequests
import ru.hollowhorizon.hollowengine.bridge.world.CameraChunkTrackingView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CameraChunkTrackingTest {
    @Test
    fun closingOneOwnerPreservesSharedAreasAndOtherViewers() {
        val first = CameraChunkRequests()
        val second = CameraChunkRequests()
        val shared = view(30, 60)
        val wider = ChunkTrackingView.Positioned(shared.center(), 8)
        val remote = view(500, 101)
        first.update("editor", listOf(shared))
        first.update("show", listOf(wider, remote))
        second.update("show", listOf(remote))
        assertEquals(listOf(wider, remote), first.views())
        first.update("show", emptyList())
        assertEquals(listOf(shared), first.views())
        first.update("editor", emptyList())
        assertTrue(first.views().isEmpty())
        assertEquals(listOf(remote), second.views())
    }

    @Test
    fun trackingUsesTheNearestViewAndKeepsThePlayersOwnRange() {
        val view = CameraChunkTrackingView(view(0, 0), listOf(view(-100, 100)))
        val actor = Vec3(-1599.5, 65.0, 1603.0)
        val nearby = Vec3(2.0, 0.0, 3.0)
        assertEquals(0.0, view.nearestOffset(Vec3.ZERO.subtract(actor), actor).horizontalDistanceSqr())
        assertEquals(nearby, view.nearestOffset(nearby, Vec3.ZERO))
    }

    @Test
    fun movingAndClosingPreviewKeepsThePlayerChunks() {
        val player = view(0, 0)
        val firstCamera = view(100, 100)
        val nextCamera = view(101, 100)
        val before = CameraChunkTrackingView(player, listOf(firstCamera))
        val after = CameraChunkTrackingView(player, listOf(nextCamera))
        val added = mutableListOf<ChunkPos>()
        val dropped = mutableListOf<ChunkPos>()

        CameraChunkTrackingView.difference(before, after, added::add, dropped::add)

        assertEquals(positions(nextCamera) - positions(firstCamera), added.toSet())
        assertEquals(positions(firstCamera) - positions(nextCamera), dropped.toSet())
        assertTrue((added + dropped).none(player::contains))

        added.clear()
        dropped.clear()
        CameraChunkTrackingView.difference(after, player, added::add, dropped::add)
        assertTrue(added.isEmpty())
        assertEquals(positions(nextCamera), dropped.toSet())
    }

    @Test
    fun overlappingCameraViewsEmitEachChunkOnce() {
        val player = view(0, 0)
        val overlapping = view(2, 0)
        val remote = view(-100, -100)
        val combined = CameraChunkTrackingView(player, listOf(overlapping, remote))
        val emitted = mutableListOf<ChunkPos>()
        combined.forEach(emitted::add)

        assertEquals(positions(player) + positions(overlapping) + positions(remote), emitted.toSet())
        assertEquals(emitted.size, emitted.distinct().size)
        assertTrue(combined.contains(ChunkPos(-100, -100)))
        assertFalse(combined.contains(ChunkPos(50, 50)))
    }

    private fun view(x: Int, z: Int) = ChunkTrackingView.Positioned(ChunkPos(x, z), 4)

    private fun positions(view: ChunkTrackingView): Set<ChunkPos> = buildSet { view.forEach(::add) }
}
