package ru.hollowhorizon.hollowengine.client.ui.ide.files.rig

import ru.hollowhorizon.hollowengine.client.models.internal.v2.links
import ru.hollowhorizon.hollowengine.client.models.internal.v2.resolveIkNodeMatrix
import ru.hollowhorizon.hollowengine.client.render.DebugLines
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.RigAttachmentTypes
import ru.hollowhorizon.hollowengine.common.models.ikChains
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

/**
 * The IK parts across any [SceneObject] hierarchy over the preview: each chain along the bones it bends,
 * with a line and target cross to the scene node it reaches for and to the pole node it bends toward.
 */
internal fun DebugLines.Batch.ikOverlay(
    root: SceneObject,
    selected: RigPartSelection?,
    fallbackRig: ModelRig = ModelRig.EMPTY,
) {
    val activeNodes = collectActiveNodes(root)
    val seen = HashSet<Pair<SceneObject, String>>()

    fun drawChain(end: SceneObject, boneName: String, chain: IkChain) {
        if (!seen.add(end to chain.id)) return
        val joints = chain.links(end).map { it.worldTransform.getTranslation() }
        joints.zipWithNext { start, next -> line(start, next, CHAIN_COLOR) }
        val isSelected = selected != null && selected.bone == boneName && selected.id == chain.id
        resolveIkNodeMatrix(chain.target, end)?.getTranslation()?.let { position ->
            line(joints.last(), position, REACH_COLOR)
            cross(position, if (isSelected) SELECTED_COLOR else TARGET_COLOR)
        }
        if (joints.size > 2) {
            resolveIkNodeMatrix(chain.pole, end)?.getTranslation()?.let { position ->
                line(joints[1], position, POLE_COLOR)
                cross(position, POLE_COLOR)
            }
        }
    }

    for (node in activeNodes) {
        val boneName = if (node.modelSource != null) node.poseName else node.name
        for ((id, component) in node.components) {
            if (component is IkChain && node.componentEnabled(id)) {
                drawChain(node, boneName, component)
            }
        }
    }

    if (fallbackRig != ModelRig.EMPTY) {
        val byName = activeNodes.nodesByName()
        fallbackRig.ikChains().forEach { (bone, chain) ->
            val end = byName[bone] ?: return@forEach
            drawChain(end, bone, chain)
        }
    }
}

/** The floor of the preview, at the model's origin: where the model stands, and what chains put their feet on. */
internal fun DebugLines.Batch.floor() {
    for (step in -FLOOR_LINES..FLOOR_LINES) {
        val at = step * FLOOR_STEP
        val reach = FLOOR_LINES * FLOOR_STEP
        line(Vec3f(at, 0f, -reach), Vec3f(at, 0f, reach), FLOOR_COLOR)
        line(Vec3f(-reach, 0f, at), Vec3f(reach, 0f, at), FLOOR_COLOR)
    }
}

private fun DebugLines.Batch.cross(center: Vec3f, color: Int) {
    line(center - Vec3f(CROSS, 0f, 0f), center + Vec3f(CROSS, 0f, 0f), color)
    line(center - Vec3f(0f, CROSS, 0f), center + Vec3f(0f, CROSS, 0f), color)
    line(center - Vec3f(0f, 0f, CROSS), center + Vec3f(0f, 0f, CROSS), color)
}

private fun collectActiveNodes(root: SceneObject): List<SceneObject> {
    val result = ArrayList<SceneObject>()
    fun visit(node: SceneObject) {
        if (node.isRemoved || !node.isActive) return
        result += node
        for (child in node.physicalChildren) visit(child)
    }
    visit(root)
    return result
}

private fun Collection<SceneObject>.nodesByName(): Map<String, SceneObject> =
    HashMap<String, SceneObject>().also { map ->
        forEach { node ->
            if (node.modelSource != null) map.putIfAbsent(node.poseName, node)
            map.putIfAbsent(node.name, node)
        }
    }

/** Half the size of a target's cross, in model units. */
private const val CROSS = 0.06f

/** The floor's grid: lines a quarter of a block apart, out to one and a half blocks around the origin. */
private const val FLOOR_STEP = 0.25f
private const val FLOOR_LINES = 6

private val TARGET_COLOR = 0xFFB57CFF.toInt()
private val SELECTED_COLOR = 0xFFFFA333.toInt()
private val CHAIN_COLOR = 0xFF4FD1FF.toInt()
private val REACH_COLOR = 0x884FD1FF.toInt()
private val POLE_COLOR = 0x88B57CFF.toInt()
private val FLOOR_COLOR = 0x40FFFFFF

/**
 * The color each bone under [root] takes in the preview's skeleton: the bones an IK chain bends in the chain's
 * color, any other bone in the color of the first thing hung on it that has one.
 */
internal fun boneColors(root: SceneObject, fallbackRig: ModelRig = ModelRig.EMPTY): Map<String, Int> {
    val colors = HashMap<String, Int>()
    val activeNodes = collectActiveNodes(root)
    for (node in activeNodes) {
        val name = if (node.modelSource != null) node.poseName else node.name
        for ((id, component) in node.components) {
            if (!node.componentEnabled(id)) continue
            val color = RigAttachmentTypes.of(component)?.editorColor ?: continue
            colors.putIfAbsent(name, color)
            break
        }
    }
    fallbackRig.bones.forEach { (name, bone) ->
        if (name !in colors) {
            bone.attachments.firstNotNullOfOrNull { RigAttachmentTypes.of(it)?.editorColor }?.let { colors[name] = it }
        }
    }
    val chainColor = RigAttachmentTypes.of(IkChain::class)?.editorColor ?: return colors
    for (node in activeNodes) {
        for ((id, component) in node.components) {
            if (component is IkChain && node.componentEnabled(id)) {
                component.links(node).forEach { colors[it.poseName] = chainColor }
            }
        }
    }
    if (fallbackRig != ModelRig.EMPTY) {
        val byName = activeNodes.nodesByName()
        fallbackRig.ikChains().forEach { (bone, chain) ->
            byName[bone]?.let(chain::links)?.forEach { colors[it.poseName] = chainColor }
        }
    }
    return colors
}
