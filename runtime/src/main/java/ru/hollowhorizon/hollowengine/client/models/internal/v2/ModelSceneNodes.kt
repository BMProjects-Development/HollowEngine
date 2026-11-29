package ru.hollowhorizon.hollowengine.client.models.internal.v2

import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.common.models.modelSource
import ru.hollowhorizon.hollowengine.common.models.poseParent
import ru.hollowhorizon.hollowengine.common.models.source
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/** The loaded [NodeDefinition] backing an imported model [SceneObject]. */
val SceneObject.definition: NodeDefinition
    get() = source as NodeDefinition

/** Direct pose children of this imported model node. */
val SceneObject.poseChildren: List<SceneObject>
    get() = physicalChildren.filter { it.modelSource != null && it.poseParent === this }

/** Whether this node is visible in model rendering and editor previews. */
var SceneObject.isNodeVisible: Boolean
    get() = visibleInHierarchy && isActive
    set(value) { setVisible(value) }

/** Whether this model node has textured mesh primitives eligible for texel extrusion. */
val SceneObject.supportsMeshExtrusion: Boolean
    get() = (modelSource as? NodeDefinition)?.mesh?.primitives?.any { it.supportsExtrusion } == true

/** This model node and every pose descendant under it, parents before children. */
fun SceneObject.walkPoseNodes(): List<SceneObject> = ArrayList<SceneObject>().also { collectPoseNodes(it) }

private fun SceneObject.collectPoseNodes(into: MutableList<SceneObject>) {
    into += this
    for (child in physicalChildren) {
        if (child.modelSource != null && child.poseParent === this) child.collectPoseNodes(into)
    }
}
