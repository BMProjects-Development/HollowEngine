package ru.hollowhorizon.hollowengine.client.textures

internal data class RasterSize(val width: Int, val height: Int, val nearest: Boolean) {
    val size = width to height
}

/** Only physical storage is rounded. Logical camera framing and UV coordinates retain the requested aspect. */
internal data class BakeAllocation(
    val width: Int, val height: Int, val channels: Set<BakeChannel>, val nearest: Boolean = false,
) {
    val stride = channels.sumOf(BakeChannel::bytes)
    private val texels = mipTexels(width, height)
    val bytes get() = Math.multiplyExact(texels, stride.toLong())
    private val extra get() = (texels - 1).coerceAtMost(Long.MAX_VALUE / stride) * stride

    companion object {
        /** Keep small textures intact. Competing large requests share an equal upper bound in bytes. */
        fun plan(
            demands: List<BakeDemand>, limit: Int, maxBytes: Long = TextureBudgets.MATERIAL_BAKES,
            previous: (Int) -> BakeAllocation? = { null },
        ) {
            require(limit > 0 && maxBytes > 0)
            fun allocate(retain: Boolean): Boolean {
                var remaining = maxBytes
                for ((index, demand) in demands.withIndex()) {
                    require(demand.width > 0 && demand.height > 0 && demand.channels.isNotEmpty())
                    val old = if (retain) previous(index) else null
                    fun dimension(request: Int, last: Int): Int {
                        val rounded = textureDimension(request, limit)
                        return if (last in (rounded + 1)..limit && request.toLong() * 8 > last.toLong() * 3) last else rounded
                    }
                    val raster = demand.raster
                    val w = minOf(demand.width, raster?.width ?: limit)
                    val h = minOf(demand.height, raster?.height ?: limit)
                    val size = BakeAllocation(dimension(w, old?.width ?: 0),
                        dimension(h, old?.height ?: 0), demand.channels, raster?.nearest == true)
                    demand.allocation = size
                    remaining = if (size.texels <= remaining / size.stride) remaining - size.bytes else -1
                }
                return remaining >= 0
            }
            if (allocate(true) || allocate(false)) return

            var remaining = maxBytes - demands.sumOf { it.allocation.stride.toLong() }
            require(remaining >= 0) { "Material bake budget cannot hold one texel per output" }
            val ordered = demands.sortedBy { it.allocation.extra }
            var share = Long.MAX_VALUE
            for ((index, demand) in ordered.withIndex()) {
                var size = demand.allocation
                val available = remaining / (ordered.size - index)
                if (size.extra > available) share = minOf(share, available)
                while (size.texels - 1 > share / size.stride) {
                    val reduceWidth = size.height == 1 || size.width > 1 &&
                        size.width.toLong() * minOf(demand.height, demand.raster?.height ?: limit) >
                        size.height.toLong() * minOf(demand.width, demand.raster?.width ?: limit)
                    size = if (reduceWidth) size.copy(width = size.width / 2) else size.copy(height = size.height / 2)
                }
                demand.allocation = size
                remaining -= size.extra
            }
        }
    }
}
