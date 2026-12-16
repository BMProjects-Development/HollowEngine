package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.common.ui.scene.SCENE_VIEW_ID
import ru.hollowhorizon.hollowengine.common.ui.scene.UiSceneView
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat

/** Move inline sources into children and convert camera offsets to fixed local positions. */
internal fun ScenePrefab.upgradeSceneViews(): ScenePrefab {
    if (ops.none { it is PrefabOp.SetComponent && it.legacyView }) return this
    val mounts = linkedMapOf<List<String>, PrefabOp.SetComponent>()
    val upgraded = ops.map { op ->
        when (op) {
            is PrefabOp.SetComponent -> {
                if (mounts[op.path]?.id == op.id) mounts.remove(op.path)
                if (op.legacyView) {
                    val component = op.component.copy()
                    val data = component.getCompound("data")
                    if (data.contains("source")) {
                        mounts[op.path] = op
                        data.remove("source")
                    }
                    if (data.getBoolean("autoFrame")) data.convertCameraOffset()
                    data.remove("autoFrame")
                    return@map op.copy(component = component)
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
    get() {
        if (component.getString("type") != SCENE_VIEW_ID) return false
        val data = component.getCompound("data")
        return data.contains("source") || data.contains("autoFrame")
    }

/** Legacy offsets were camera-relative. The prefab has no evaluated geometry at load time. */
private fun CompoundTag.convertCameraOffset() {
    fun vector(key: String) = get(key)?.let { NBTFormat.deserialize(Vec3f.Vec3Serializer, it) }
    val start = UiSceneView.DEFAULT_CAMERA_POSITION
    val offset = vector("cameraPosition") ?: Vec3f.ZERO
    val angles = vector("cameraRotation") ?: UiSceneView.DEFAULT_CAMERA_ROTATION
    val position = if (offset == Vec3f.ZERO && angles == UiSceneView.DEFAULT_CAMERA_ROTATION) start else {
        MutableMat4f().translate(0f, start.y, 0f).rotate(eulerRotationXyz(angles))
            .transform(offset + Vec3f(0f, 0f, -start.z), 1f, MutableVec3f())
    }
    put("cameraPosition", NBTFormat.serialize(Vec3f.Vec3Serializer, position))
}
