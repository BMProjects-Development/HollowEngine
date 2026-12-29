package ru.hollowhorizon.hollowengine.client.vfx

/**
 * The particles of one emitter, as flat arrays.
 *
 * Live particles are kept dense at the front: killing one moves the last into its slot, so the
 * simulation is a plain index loop with no holes.
 */
class VfxParticles(val capacity: Int) {
    var count: Int = 0
        private set

    val positionX = FloatArray(capacity)
    val positionY = FloatArray(capacity)
    val positionZ = FloatArray(capacity)

    val velocityX = FloatArray(capacity)
    val velocityY = FloatArray(capacity)
    val velocityZ = FloatArray(capacity)

    val age = FloatArray(capacity)
    val lifetime = FloatArray(capacity)

    /** A number fixed at spawn, for variation that does not flicker from step to step. */
    val random = FloatArray(capacity)

    /** Expression index, starting over for every emission loop. */
    val index = FloatArray(capacity)

    private var spawnIds: LongArray? = null
    private var lastSpawnId = 0L

    /** Stable across slot compaction and unique across loops and restarts of this simulation buffer. */
    internal fun spawnId(slot: Int): Long {
        val ids = spawnIds ?: LongArray(capacity).also { allocated ->
            for (i in 0 until count) allocated[i] = ++lastSpawnId
            spawnIds = allocated
        }
        return ids[slot]
    }

    /** The [random] of the particle a sub-emitter spawned this one from; 0 for any other. */
    val parentRandom = FloatArray(capacity)

    /** The sprite-sheet frame, as a whole number held in a float. */
    val frame = FloatArray(capacity)

    /** Packed block light of the particle position, refreshed while it moves. */
    val light = IntArray(capacity)

    private val channels = LinkedHashMap<Any, Channel>()

    /** Owned by the binding that requested it. Replacing a binding may overlap its teardown. */
    internal inner class Channel(val stride: Int) : AutoCloseable {
        val data = FloatArray(capacity * stride)

        override fun close() {
            channels.remove(this)
        }
    }

    internal fun allocateChannel(stride: Int = 1): Channel {
        require(stride > 0)
        return Channel(stride).also { channels[it] = it }
    }

    /** Named module data lasts as long as this simulation buffer. */
    fun channel(name: String, stride: Int = 1): FloatArray {
        require(stride > 0)
        val channel = channels.getOrPut(name) { Channel(stride) }
        check(channel.stride == stride) { "Channel $name is already ${channel.stride} floats wide" }
        return channel.data
    }

    /** Claims a slot, or returns -1 when the emitter is full. */
    fun allocate(): Int {
        if (count >= capacity) return -1
        spawnIds?.set(count, ++lastSpawnId)
        return count++
    }

    /** Kills the particle in [slot]; the last live particle takes its place. */
    fun kill(slot: Int) {
        val last = count - 1
        if (slot != last) copy(last, slot)
        count = last
    }

    fun clear() {
        count = 0
    }

    private fun copy(from: Int, to: Int) {
        positionX[to] = positionX[from]
        positionY[to] = positionY[from]
        positionZ[to] = positionZ[from]
        velocityX[to] = velocityX[from]
        velocityY[to] = velocityY[from]
        velocityZ[to] = velocityZ[from]
        age[to] = age[from]
        lifetime[to] = lifetime[from]
        random[to] = random[from]
        index[to] = index[from]
        spawnIds?.let { it[to] = it[from] }
        parentRandom[to] = parentRandom[from]
        frame[to] = frame[from]
        light[to] = light[from]
        channels.values.forEach { System.arraycopy(it.data, from * it.stride, it.data, to * it.stride, it.stride) }
    }
}
