package ru.hollowhorizon.hollowengine.client.render

import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import net.minecraft.client.renderer.LevelRenderer
import net.minecraft.client.renderer.LightTexture
import net.minecraft.core.BlockPos
import net.minecraft.world.level.Level
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Quaternionf
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.SceneWorldSpace
import ru.hollowhorizon.hollowengine.common.scene.hasMountedModel
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import java.util.IdentityHashMap

/** Subtract before narrowing, including in the shadow pass. */
internal fun SceneWorldSpace.relativeTo(base: Matrix4fc, x: Double, y: Double, z: Double): Matrix4f =
    Matrix4f(base).translate((position.x - x).toFloat(), (position.y - y).toFloat(), (position.z - z).toFloat())
        .rotate(Quaternionf(rotation.x, rotation.y, rotation.z, rotation.w)).scale(scale.x, scale.y, scale.z)

/** A mounted model or prefab is lit as a unit. Loose meshes keep their own origin. */
internal fun SceneObject.lightAnchor(): SceneObject {
    var current: SceneObject? = this
    while (current != null) {
        if (current.hasMountedModel || current.sceneSource != null) return current
        current = current.physicalParent
    }
    return this
}

internal class WorldSceneLighting {
    private val anchors = IdentityHashMap<SceneObject, Int>()
    private val cache = Long2IntOpenHashMap()
    private val local = MutableVec3f()
    private val point = Vector3d()
    private val block = BlockPos.MutableBlockPos()

    fun clear() {
        cache.clear()
        anchors.clear()
    }

    fun lightAt(level: Level, space: SceneWorldSpace, node: SceneObject): Int {
        val anchor = node.lightAnchor()
        return anchors.getOrPut(anchor) { sample(level, space, anchor) }
    }

    private fun sample(level: Level, space: SceneWorldSpace, anchor: SceneObject): Int {
        anchor.worldTransform.getTranslation(local)
        space.toWorld(local, point)
        block.set(point.x, point.y, point.z)
        val key = block.asLong()
        val cached = cache.getOrDefault(key, -1)
        if (cached != -1) return cached
        if (!level.hasChunkAt(block)) return LightTexture.FULL_BRIGHT
        val sample = if (level.getBlockState(block).isSolidRender(level, block)) block.above() else block
        val light = LevelRenderer.getLightColor(level, sample)
        cache.put(key, light)
        return light
    }
}
