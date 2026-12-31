package ru.hollowhorizon.hollowengine.common.utils

import java.util.IdentityHashMap
import kotlin.collections.ArrayDeque

/** Tarjan's algorithm for identity-based graphs. Dependencies precede their consumers. */
internal fun <T : Any> stronglyConnectedComponents(
    nodes: List<T>,
    adjacency: Map<T, Set<T>>,
): List<List<T>> {
    class Visit(val node: T, val index: Int, val edges: Iterator<T>) {
        var lowLink = index
        var onStack = true
    }

    val visits = IdentityHashMap<T, Visit>(nodes.size)
    val stack = ArrayDeque<Visit>()
    val traversal = ArrayDeque<Visit>()
    val result = ArrayList<List<T>>(nodes.size)

    fun enter(node: T) {
        val visit = Visit(node, visits.size, adjacency[node].orEmpty().iterator())
        visits[node] = visit
        stack.addLast(visit)
        traversal.addLast(visit)
    }

    for (node in nodes) {
        if (node in visits) continue
        enter(node)

        while (traversal.isNotEmpty()) {
            val current = traversal.last()
            if (current.edges.hasNext()) {
                val next = current.edges.next()
                val visited = visits[next]
                if (visited == null) enter(next)
                else if (visited.onStack) current.lowLink = minOf(current.lowLink, visited.index)
                continue
            }

            traversal.removeLast()
            if (current.lowLink == current.index) {
                if (stack.last() === current) {
                    stack.removeLast()
                    current.onStack = false
                    result += listOf(current.node)
                } else {
                    val component = ArrayList<T>()
                    while (true) {
                        val member = stack.removeLast()
                        member.onStack = false
                        component += member.node
                        if (member === current) break
                    }
                    result += component
                }
            }

            traversal.lastOrNull()?.let { parent ->
                parent.lowLink = minOf(parent.lowLink, current.lowLink)
            }
        }
    }
    return result
}
