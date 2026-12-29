package ru.hollowhorizon.hollowengine.client.editor

import net.minecraft.core.Direction
import org.joml.Matrix3f
import org.joml.Quaternionf
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.media.VideoPlayerComponent
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.textures.textureSource
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f

internal fun worldObjectPrefab(build: SceneObject.() -> Unit): ScenePrefab =
    Scene(SceneContext.CLIENT_DATA).use { scene ->
        ScenePrefab.capture(scene.create("object").apply(build))
    }

internal fun projectedAssetPrefab(asset: String, face: Direction): ScenePrefab = worldObjectPrefab {
    create("decal").apply {
        localTransform.set(decalPoseOf(face))
        val texture = if (VideoPlayerComponent.isVideoAsset(asset)) {
            val player = VideoPlayerComponent(source = asset, loop = true, volume = 0f)
            attach(player)
            textureSource(player)
        } else TextureSource.Asset(asset)
        val material = MaterialSpec(textures = mapOf(MaterialSpec.ALBEDO to texture))
        attach(Decal(material = MaterialRef.Inline(material)))
    }
}

/** How far off the face a dropped decal is cast from, in blocks. */
private const val DECAL_LIFT = 0.25f

internal fun decalPoseOf(face: Direction): TrsTransformF {
    val normal = face.normal.let { Vector3f(it.x.toFloat(), it.y.toFloat(), it.z.toFloat()) }
    val toBottom = if (face.axis == Direction.Axis.Y) Vector3f(0f, 0f, 1f) else Vector3f(0f, -1f, 0f)
    val right = Vector3f(normal).cross(toBottom)
    val turn = Quaternionf().setFromNormalized(Matrix3f(right, normal, toBottom))
    return TrsTransformF().setCompositionOf(
        Vec3f(normal.x, normal.y, normal.z) * DECAL_LIFT,
        QuatF(turn.x, turn.y, turn.z, turn.w),
        Vec3f.ONES,
    )
}
