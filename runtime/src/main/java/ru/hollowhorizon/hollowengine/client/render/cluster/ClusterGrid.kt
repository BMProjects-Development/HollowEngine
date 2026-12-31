package ru.hollowhorizon.hollowengine.client.render.cluster

import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.render.lighting.SceneLight
import java.nio.IntBuffer

/**
 * One view's reusable CPU work space. Layout is two unsigned texels (absolute offset, count)
 * per XYZ cell, X fastest, followed by local indices and the full-view list.
 */
internal class ClusterGrid {
    private val projectionGrid = ClusterProjection()
    private val rows = ClusterRows()
    private val lightsInView = LightsInView()

    var nx = 1
        private set
    var ny = 1
        private set
    var nz = 1
        private set
    val clusterCount: Int get() = nx * ny * nz
    val zScale: Float get() = projectionGrid.zScale
    val zBias: Float get() = projectionGrid.zBias
    val logarithmic: Boolean get() = projectionGrid.logarithmic

    val globalOffset: Int get() = rows.globalOffset
    val globalCount: Int get() = rows.globalCount
    val localReferences: Long get() = rows.localReferences
    val indexCount: Int get() = rows.indexCount
    val peakCount: Int get() = rows.peakCount
    val buffer: IntBuffer get() = rows.buffer

    fun build(projection: Matrix4fc, width: Int, height: Int, view: Matrix4fc, lights: List<SceneLight>, maxTexels: Int) {
        lightsInView.view = view
        lightsInView.lights = lights
        try {
            build(projection, width, height, lightsInView, maxTexels)
        } finally {
            lightsInView.lights = emptyList()
        }
    }

    fun build(projection: Matrix4fc, width: Int, height: Int, volumes: ClusterVolumes, maxTexels: Int) {
        val size = volumes.size
        val capacity = maxTexels.coerceAtMost(Int.MAX_VALUE / Int.SIZE_BYTES)
        require(size <= capacity - 2) { "Cluster table needs at least ${size + 2} texels, got $capacity" }
        nx = 1 + (width.coerceAtLeast(1) - 1) / TILE_SIZE
        ny = 1 + (height.coerceAtLeast(1) - 1) / TILE_SIZE
        nz = DEPTH_SLICES
        val headerLimit = minOf((capacity - size) / 2L, (size.toLong() * CELLS_PER_VOLUME).coerceAtLeast(1L))
        while (nx.toLong() * ny * nz > headerLimit) coarsen()

        while (true) {
            rows.reset(clusterCount, capacity)
            projectionGrid.configure(projection, nx, ny, nz)
            var i = 0
            while (i < size && projectionGrid.rasterize(i, volumes.volume(i), rows)) i++
            if (i == size && rows.pack(clusterCount)) break
            coarsen()
        }
    }

    private fun coarsen() {
        when {
            nx >= ny && nx >= nz -> nx = (nx + 1) / 2
            ny >= nz -> ny = (ny + 1) / 2
            else -> nz = (nz + 1) / 2
        }
    }

    private class LightsInView : ClusterVolumes {
        private val light = LightVolume()
        lateinit var view: Matrix4fc
        var lights = emptyList<SceneLight>()
        override val size: Int get() = lights.size

        override fun volume(index: Int): ClusterVolume = light.set(lights[index], view)
    }

    private companion object {
        const val TILE_SIZE = 64
        const val DEPTH_SLICES = 24
        const val CELLS_PER_VOLUME = 256
    }
}
