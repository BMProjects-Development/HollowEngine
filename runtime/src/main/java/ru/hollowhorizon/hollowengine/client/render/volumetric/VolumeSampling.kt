package ru.hollowhorizon.hollowengine.client.render.volumetric

import org.joml.Vector4f
import kotlin.math.exp
import kotlin.math.min
import kotlin.random.Random

/** Periodic void-and-cluster mask. Four 8-bit ranks per uniform word. */
internal object VolumeSampling {
    private const val SIZE = 16
    private const val PERIOD = 16
    val ranks = buildTile()
    private val sequence = intArrayOf(2, 3, 5).map { base ->
        val order = (1..PERIOD).sortedBy { radicalInverse(it, base) }
        FloatArray(PERIOD) { order.indexOf(it + 1).toFloat() / PERIOD }
    }

    fun phase(frame: Long, destination: Vector4f) {
        val i = (frame and (PERIOD - 1).toLong()).toInt()
        destination.set(sequence[0][i], sequence[1][i], sequence[2][i], 1f)
    }

    private fun radicalInverse(index: Int, base: Int): Float {
        var i = index
        var unit = 1f
        var value = 0f
        while (i > 0) {
            unit /= base
            value += (i % base) * unit
            i /= base
        }
        return value
    }

    private fun buildTile(): IntArray {
        val count = SIZE * SIZE
        val words = IntArray(count / 4)
        val energy = DoubleArray(count)
        val kernel = DoubleArray(count) { i ->
            val x = min(i % SIZE, SIZE - i % SIZE)
            val y = min(i / SIZE, SIZE - i / SIZE)
            exp(-(x * x + y * y) / (2.0 * 1.5 * 1.5))
        }
        val occupied = BooleanArray(count)
        fun set(p: Int, fill: Boolean) {
            occupied[p] = fill
            val sign = if (fill) 1.0 else -1.0
            for (i in 0 until count) {
                val x = (i - p) and (SIZE - 1)
                val y = (i / SIZE - p / SIZE) and (SIZE - 1)
                energy[i] += sign * kernel[y * SIZE + x]
            }
        }
        fun extremum(cluster: Boolean): Int {
            fun better(a: Double, b: Double) = if (cluster) a > b else a < b
            var best = -1
            for (p in 0 until count) {
                if (occupied[p] != cluster) continue
                if (best < 0 || better(energy[p], energy[best])) best = p
            }
            return best
        }
        fun rank(p: Int, value: Int) {
            words[p / 4] = words[p / 4] or (value shl (8 * (p % 4)))
        }

        val seedCount = count / 8
        for (p in (0 until count).shuffled(Random(0)).take(seedCount)) set(p, true)
        while (true) {
            val dense = extremum(true)
            set(dense, false)
            val sparse = extremum(false)
            if (energy[dense] - energy[sparse] <= 1e-10) {
                set(dense, true)
                break
            }
            set(sparse, true)
        }
        val seeds = occupied.indices.filter { occupied[it] }
        for (value in seedCount - 1 downTo 0) {
            val p = extremum(true)
            rank(p, value)
            set(p, false)
        }
        for (p in seeds) set(p, true)
        for (value in seedCount until count) {
            val p = extremum(false)
            rank(p, value)
            set(p, true)
        }
        return words
    }
}
