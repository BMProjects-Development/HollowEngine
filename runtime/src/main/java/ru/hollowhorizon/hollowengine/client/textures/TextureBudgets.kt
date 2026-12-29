package ru.hollowhorizon.hollowengine.client.textures

internal object TextureBudgets {
    private const val MIB = 1024L * 1024L
    const val PROJECTION_ATLAS = 128L * MIB
    const val MATERIAL_BAKES = 128L * MIB
}

/** Largest level and the entire chain down to 1x1, including the tail of rectangular images. */
internal fun mipTexels(width: Int, height: Int): Long {
    var w = width
    var h = height
    var count = 0L
    while (true) {
        count += w.toLong() * h
        if (w == 1 && h == 1) return count
        w = maxOf(1, w shr 1)
        h = maxOf(1, h shr 1)
    }
}

internal fun textureDimension(value: Int, limit: Int) =
    ((minOf(value, limit.takeHighestOneBit()) - 1).takeHighestOneBit() shl 1).coerceAtLeast(1)
