package ru.hollowhorizon.hollowengine.client.render.decals

import ru.hollowhorizon.hollowengine.client.textures.mipTexels
import ru.hollowhorizon.hollowengine.client.textures.textureDimension
import java.nio.FloatBuffer

/** The footprint is aligned at every sampled mip. The original size is kept for aspect and LOD. */
internal class AtlasRegion(val width: Int, val height: Int, val hdr: Boolean = false, val nearest: Boolean = false) {
    var x = 0
    var y = 0
    var layer = 0
    var tileWidth = 0
    var tileHeight = 0
    val levels get() = minOf(tileWidth, tileHeight).countTrailingZeroBits()
    private val targets = ArrayList<FloatBuffer>()
    private var offsets = IntArray(4)

    fun write(buffer: FloatBuffer) {
        if (targets.size == offsets.size) offsets = offsets.copyOf(offsets.size * 2)
        offsets[targets.size] = buffer.position()
        targets.add(buffer)
        buffer.position(buffer.position() + 8)
    }

    /** All consumers are known now, but neither the light nor the decal stream has been uploaded yet. */
    fun publish() {
        for (i in targets.indices) {
            val buffer = targets[i]
            val start = offsets[i]
            buffer.put(start, x.toFloat()).put(start + 1, y.toFloat())
                .put(start + 2, tileWidth.toFloat()).put(start + 3, tileHeight.toFloat())
                .put(start + 4, 1f).put(start + 5, if (nearest) 1f else 0f)
                .put(start + 6, layer.toFloat()).put(start + 7, levels.toFloat())
        }
        targets.clear()
    }
}

internal data class ProjectionLayout(val width: Int, val height: Int, val layers: Int, val hdr: Boolean) {
    val levels get() = maxOf(width, height).countTrailingZeroBits()
    val bytes get() = Math.multiplyExact(mipTexels(width, height), layers.toLong() * bytesPerPixel(hdr))

    companion object {
        private fun bytesPerPixel(hdr: Boolean) = if (hdr) 8 else 4

        /** [maxBytes] includes the whole mip chain on every layer. All sampled tile edges stay aligned. */
        fun pack(
            images: List<AtlasRegion>, limit: Int, maxLayers: Int, hdr: Boolean, maxBytes: Long = Long.MAX_VALUE,
        ): ProjectionLayout {
            require(images.isNotEmpty() && limit > 0 && maxLayers > 0)
            val side = limit.takeHighestOneBit()
            val budget = maxBytes / bytesPerPixel(hdr)
            require(budget >= images.size) { "Projection atlas needs at least one texel per image" }
            for (tile in images) {
                require(tile.width > 0 && tile.height > 0)
                tile.tileWidth = textureDimension(tile.width, side)
                tile.tileHeight = textureDimension(tile.height, side)
            }

            val sorted = images.toMutableList()
            while (true) {
                var width = sorted.maxOf { it.tileWidth }
                var height = sorted.maxOf { it.tileHeight }
                val smallest = width == 1 && height == 1
                val area = sorted.fold(0L) { total, tile ->
                    minOf(budget + 1, total + tile.tileWidth.toLong() * tile.tileHeight)
                }
                if (area <= budget) {
                    sorted.sortWith(compareByDescending<AtlasRegion> { maxOf(it.tileWidth, it.tileHeight) }
                        .thenByDescending { minOf(it.tileWidth, it.tileHeight) })
                    while (true) {
                        val capacity = minOf(maxLayers.toLong(), budget / mipTexels(width, height)).toInt()
                        if (capacity == 0) break
                        val minimum = 1 + (area - 1) / (width.toLong() * height)
                        if (minimum <= capacity) {
                            val layers = Pages(width, height, capacity).place(sorted)
                            if (layers != null) return ProjectionLayout(width, height, layers, hdr)
                        }
                        if (width == side && height == side) break
                        if (width <= height) width *= 2 else height *= 2
                    }
                }
                require(!smallest) { "Projection atlas cannot fit ${images.size} images within the layer and memory limits" }
                for (tile in sorted) {
                    tile.tileWidth = maxOf(1, tile.tileWidth shr 1)
                    tile.tileHeight = maxOf(1, tile.tileHeight shr 1)
                }
            }
        }
    }

    private class Space(val x: Int, val y: Int, val w: Int, val h: Int, val layer: Int)

    /** Buckets are indexed by binary dimensions, so a search is independent of the number of images. */
    private class Pages(val width: Int, val height: Int, val capacity: Int) {
        private val free = Array(width.countTrailingZeroBits() + 1) {
            arrayOfNulls<ArrayDeque<Space>>(height.countTrailingZeroBits() + 1)
        }

        fun place(images: List<AtlasRegion>): Int? {
            var layers = 0
            for (tile in images) {
                val space = available(tile) ?: if (layers < capacity) Space(0, 0, width, height, layers++) else return null
                var w = space.w
                var h = space.h
                while (w > tile.tileWidth || h > tile.tileHeight) {
                    if (w > tile.tileWidth && (w >= h || h == tile.tileHeight)) {
                        w /= 2
                        store(Space(space.x + w, space.y, w, h, space.layer))
                    } else {
                        h /= 2
                        store(Space(space.x, space.y + h, w, h, space.layer))
                    }
                }
                tile.x = space.x
                tile.y = space.y
                tile.layer = space.layer
            }
            return layers
        }

        private fun store(space: Space) {
            val row = free[space.w.countTrailingZeroBits()]
            val index = space.h.countTrailingZeroBits()
            val bucket = row[index] ?: ArrayDeque<Space>().also { row[index] = it }
            bucket.addLast(space)
        }

        private fun available(tile: AtlasRegion): Space? {
            val x = tile.tileWidth.countTrailingZeroBits()
            val y = tile.tileHeight.countTrailingZeroBits()
            val extraWidth = free.lastIndex - x
            val extraHeight = free.first().lastIndex - y
            for (extra in 0..extraWidth + extraHeight) {
                for (dx in maxOf(0, extra - extraHeight)..minOf(extra, extraWidth)) {
                    free[x + dx][y + extra - dx]?.removeLastOrNull()?.let { return it }
                }
            }
            return null
        }
    }
}
