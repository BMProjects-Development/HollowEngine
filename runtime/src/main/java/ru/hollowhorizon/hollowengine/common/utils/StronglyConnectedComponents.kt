package ru.hollowhorizon.hollowengine.common.utils

import java.util.Collections
import java.util.IdentityHashMap
import kotlin.collections.ArrayDeque

/** Tarjan's algorithm for identity-based graphs. Dependencies precede their consumers. */
internal fun <T : Any> stronglyConnectedComponents(
    nodes: List<T>,
    adjacency: Map<T, Set<T>>,
): List<List<T>> {
    var nextIndex = 0
    val indexByNode = IdentityHashMap<T, Int>(nodes.size)
    val lowLinkByNode = IdentityHashMap<T, Int>(nodes.size)
    val onStack = Collections.newSetFromMap(IdentityHashMap<T, Boolean>())
    val stack = ArrayDeque<T>()
    val result = ArrayList<List<T>>(nodes.size)

    fun strongConnect(v: T) {
        val vIndex = nextIndex++
        indexByNode[v] = vIndex
        lowLinkByNode[v] = vIndex
        stack.addLast(v)
        onStack += v

        for (w in adjacency[v].orEmpty()) {
            val wIndex = indexByNode[w]
            if (wIndex == null) {
                strongConnect(w)
                val lowW = lowLinkByNode.getValue(w)
                if (lowW < lowLinkByNode.getValue(v)) lowLinkByNode[v] = lowW
            } else if (w in onStack && wIndex < lowLinkByNode.getValue(v)) {
                lowLinkByNode[v] = wIndex
            }
        }

        if (lowLinkByNode.getValue(v) == vIndex) {
            val component = ArrayList<T>()
            while (true) {
                val w = stack.removeLast()
                onStack.remove(w)
                component += w
                if (w === v) break
            }
            result += component
        }
    }

    for (node in nodes) {
        if (node !in indexByNode) strongConnect(node)
    }
    return result
}
