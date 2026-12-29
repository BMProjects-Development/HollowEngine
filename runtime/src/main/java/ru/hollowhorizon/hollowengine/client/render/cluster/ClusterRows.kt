package ru.hollowhorizon.hollowengine.client.render.cluster

import org.lwjgl.BufferUtils
import java.nio.IntBuffer

/** Adjacent cells share a list while no volume enters or leaves the active set. */
internal class ClusterRows {
    private var runs = IntArray(0)
    private var runEnd = 0
    private var cursor = IntArray(0)
    private var next = IntArray(0)
    private var globals = IntArray(0)
    private var capacity = 0

    var buffer: IntBuffer = BufferUtils.createIntBuffer(0)
        private set
    var globalCount = 0
        private set
    var globalOffset = 0
        private set
    var indexCount = 0
        private set
    var localReferences = 0L
        private set
    var peakCount = 0
        private set

    fun reset(cells: Int, maxTexels: Int) {
        if (cursor.size < cells + 1) {
            cursor = IntArray(cells + 1)
            next = IntArray(cells + 1)
        } else {
            cursor.fill(0, 0, cells + 1)
            next.fill(0, 0, cells + 1)
        }
        capacity = maxTexels - cells * 2
        runEnd = 0
        globalCount = 0
        localReferences = 0L
    }

    fun global(id: Int): Boolean {
        if (runEnd / RUN_SIZE + globalCount >= capacity) return false
        if (globalCount == globals.size) globals = globals.copyOf(maxOf(16, globalCount * 2))
        globals[globalCount++] = id
        return true
    }

    fun append(first: Int, end: Int, id: Int): Boolean {
        localReferences += end - first
        if (runEnd != 0 && runs[runEnd - 1] == id && runs[runEnd - 2] == first) {
            runs[runEnd - 2] = end
            return true
        }
        if (runEnd / RUN_SIZE + globalCount >= capacity) return false
        if (runs.size < runEnd + RUN_SIZE) runs = runs.copyOf(maxOf(RUN_SIZE * 128, runEnd * 2))
        runs[runEnd++] = first
        runs[runEnd++] = end
        runs[runEnd++] = id
        return true
    }

    /** Mark both boundaries even if two different volumes give a zero net change. */
    private fun markBoundaries() {
        var at = 0
        while (at < runEnd) {
            val first = runs[at]
            val end = runs[at + 1]
            cursor[first]++
            cursor[end]--
            next[first] = -1
            next[end] = -1
            at += RUN_SIZE
        }
    }

    fun pack(cells: Int): Boolean {
        markBoundaries()
        val header = cells * 2
        var offset = header
        var count = 0
        var peak = 0
        var previous = 0
        for (i in 0 until cells) {
            if (i != 0 && next[i] == 0) continue
            count += cursor[i]
            cursor[i] = offset
            next[previous] = i
            previous = i
            offset += count
            if (offset > header + capacity - globalCount) return false
            if (count > peak) peak = count
        }
        next[previous] = cells
        cursor[cells] = offset
        globalOffset = offset
        peakCount = peak + globalCount
        indexCount = offset - header + globalCount
        val total = header + indexCount
        if (buffer.capacity() < total) {
            val growth = buffer.capacity() + buffer.capacity() / 2
            buffer = BufferUtils.createIntBuffer(maxOf(total, growth.coerceAtMost(header + capacity)))
        }
        val data = buffer
        data.clear()
        data.limit(total)
        var cell = 0
        while (cell < cells) {
            val end = next[cell]
            val start = cursor[cell]
            val length = cursor[end] - start
            repeat(end - cell) { data.put(start).put(length) }
            cell = end
        }
        var at = 0
        while (at < runEnd) {
            cell = runs[at++]
            val end = runs[at++]
            val id = runs[at++]
            while (cell < end) {
                data.put(cursor[cell]++, id)
                cell = next[cell]
            }
        }
        data.position(globalOffset)
        data.put(globals, 0, globalCount)
        data.flip()
        return true
    }

    private companion object {
        const val RUN_SIZE = 3
    }
}
