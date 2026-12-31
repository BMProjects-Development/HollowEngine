package ru.hollowhorizon.hollowengine.client.render.volumetric.geometry

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.models.gltf.GltfMesh
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.SkinInfluence
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshPose
import ru.hollowhorizon.hollowengine.client.models.internal.v2.MeshSurface
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.test.*

class PoseBoundsTest {
    @Test
    fun eachBoneMovesOnlyItsOwnVerticesEvenAfterCpuRelease() {
        val primitive = Primitive(
            positions = arrayOf(Vec3f.ZERO, Vec3f.ONES, Vec3f(10f, 0f, 0f), Vec3f(11f, 1f, 1f)),
            joints = Array(4) { Vec4i(it / 2, 0, 0, 0) },
            jointWeights = Array(4) { Vec4f(1f, 0f, 0f, 0f) },
            material = PbrMaterial(),
        )
        primitive.releaseCpu()
        val matrices = FloatArray(32)
        Matrix4f().translation(1f, 0f, 0f).get(matrices)
        Matrix4f().translation(-9f, 0f, 0f).get(matrices, 16)
        val bounds = primitive.deformationBounds?.evaluate(FloatArray(0), matrices)
        assertEquals(Bounds3f(Vec3f(1f, 0f, 0f), Vec3f(2f, 1f, 1f)), bounds)
    }

    @Test
    fun negativeMorphWeightsApplyBeforeMirroredSkinningAndAdditionalInfluences() {
        val primitive = Primitive(
            positions = arrayOf(Vec3f.ZERO, Vec3f.ONES),
            joints = Array(2) { Vec4i(0) },
            jointWeights = Array(2) { Vec4f(0.75f, 0f, 0f, 0f) },
            additionalSkinWeights = Array(2) { listOf(SkinInfluence(1, 0.25f)) },
            morphTargets = listOf(mapOf(GltfMesh.Primitive.ATTRIBUTE_POSITION to
                floatArrayOf(2f, -1f, 0f, -3f, 0f, 1f))),
            material = PbrMaterial(),
        )
        val matrices = FloatArray(32)
        Matrix4f().translation(4f, 0f, 0f).scale(-2f, 1f, -1f).get(matrices)
        Matrix4f().translation(-10f, 1f, 3f).get(matrices, 16)
        val bounds = primitive.deformationBounds?.evaluate(floatArrayOf(-2f), matrices)
        assertEquals(Bounds3f(Vec3f(-14f, 0f, -1f), Vec3f(12f, 4f, 4f)), bounds)
    }

    @Test
    fun morphBoundsFollowTheCapturedPoseInsteadOfLaterSurfaceEdits() {
        val primitive = Primitive(
            positions = arrayOf(Vec3f.ZERO, Vec3f.ONES),
            morphTargets = listOf(mapOf(GltfMesh.Primitive.ATTRIBUTE_POSITION to
                floatArrayOf(0f, -2f, 0f, 0f, 3f, 0f))),
            material = PbrMaterial(),
        )
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val surface = MeshSurface(primitive, scene.create("bounds"), primitive.material, ::emptyMap)
            surface.morphWeights[0] = 2f
            val pose = MeshPose(surface)
            surface.morphWeights[0] = 0f
            assertEquals(Bounds3f(Vec3f(0f, -4f, 0f), Vec3f(1f, 7f, 1f)), pose.posedBounds())
            assertEquals(primitive.localBounds, MeshPose(surface).posedBounds())
        }
    }

    @Test
    fun invalidInfluencesAndProjectiveJointsPreventUnsafeCulling() {
        fun skinned(weight: Float) = Primitive(
            positions = arrayOf(Vec3f.ZERO),
            joints = arrayOf(Vec4i(0)),
            jointWeights = arrayOf(Vec4f(weight, 0f, 0f, 0f)),
            material = PbrMaterial(),
        )
        assertNull(skinned(-1f).deformationBounds)
        assertNull(skinned(0f).deformationBounds)
        val source = assertNotNull(skinned(1f).deformationBounds)
        assertNull(source.evaluate(FloatArray(0), FloatArray(0)))
        val projective = Matrix4f().m13(1f).get(FloatArray(16))
        assertNull(source.evaluate(FloatArray(0), projective))
    }
}
