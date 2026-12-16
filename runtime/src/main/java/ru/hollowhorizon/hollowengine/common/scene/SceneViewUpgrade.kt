package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.ui.scene.SCENE_VIEW_ID

/** Older views stored a single mount in the widget and could not have children. */
internal fun ScenePrefab.upgradeSceneViews(): ScenePrefab {
    if (ops.none { it is PrefabOp.SetComponent && it.legacyView }) return this
    val mounts = linkedMapOf<List<String>, PrefabOp.SetComponent>()
    val upgraded = ops.map { op ->
        when (op) {
            is PrefabOp.SetComponent -> {
                if (mounts[op.path]?.id == op.id) mounts.remove(op.path)
                if (op.legacyView) {
                    mounts[op.path] = op
                    return@map op.copy(component = op.component.copy().apply { getCompound("data").remove("source") })
                }
            }
            is PrefabOp.RemoveComponent -> if (mounts[op.path]?.id == op.id) mounts.remove(op.path)
            else -> Unit
        }
        op
    }.toMutableList()
    for ((path, op) in mounts) {
        val source = op.component.getCompound("data").getString("source")
        if (source.isBlank()) continue
        val names = ops.filterIsInstance<PrefabOp.AddNode>().filter { it.parent == path }.map { it.name }.toSet()
        val name = if ("content" !in names) "content" else generateSequence(1) { it + 1 }.map { "content_$it" }.first { it !in names }
        upgraded.add(PrefabOp.AddNode(parent = path, name = name, source = source))
    }
    return ScenePrefab.of(base, upgraded)
}

private val PrefabOp.SetComponent.legacyView: Boolean
    get() = component.getString("type") == SCENE_VIEW_ID && component.getCompound("data").contains("source")
