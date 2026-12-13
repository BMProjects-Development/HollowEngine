package ru.hollowhorizon.hollowengine.client.models.internal

import java.util.Collections
import java.util.IdentityHashMap

/** Source paths for the active model scene, shared by every instance of the asset. */
class ModelNodePaths internal constructor(roots: List<NodeDefinition>) {
    private val nodesByPath = LinkedHashMap<List<String>, NodeDefinition>()
    private val pathsByNode = IdentityHashMap<NodeDefinition, List<String>>()

    init {
        val visitedSynthetic = Collections.newSetFromMap(IdentityHashMap<NodeDefinition, Boolean>())
        fun authored(nodes: List<NodeDefinition>): List<NodeDefinition> = buildList {
            nodes.forEach { node ->
                if (node.isSynthetic) {
                    require(visitedSynthetic.add(node)) { "A synthetic model node occurs more than once in the active scene" }
                    addAll(authored(node.children))
                } else add(node)
            }
        }

        fun visit(siblings: List<NodeDefinition>, parent: List<String>) {
            val usedNames = HashSet<String>()
            val counts = HashMap<String, Int>()
            authored(siblings).forEach { node ->
                val baseName = node.name?.takeUnless(String::isBlank) ?: "Node_${node.index}"
                var uniqueName = baseName
                if (!usedNames.add(uniqueName)) {
                    var suffix = (counts[baseName] ?: 1) + 1
                    while (!usedNames.add("$baseName#$suffix")) suffix++
                    counts[baseName] = suffix
                    uniqueName = "$baseName#$suffix"
                } else {
                    counts.putIfAbsent(baseName, 1)
                }
                val path = parent + uniqueName
                nodesByPath[path] = node
                require(pathsByNode.put(node, path) == null) { "A model node occurs more than once in the active scene" }
                visit(node.children, path)
            }
        }

        visit(roots, emptyList())
    }

    fun node(path: List<String>): NodeDefinition? = nodesByPath[path]

    fun path(node: NodeDefinition): List<String>? = pathsByNode[node]?.toList()

    internal fun segment(node: NodeDefinition): String? = pathsByNode[node]?.lastOrNull()
}
