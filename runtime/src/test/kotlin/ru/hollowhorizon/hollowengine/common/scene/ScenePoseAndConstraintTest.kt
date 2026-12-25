package ru.hollowhorizon.hollowengine.common.scene

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.restTransform
import ru.hollowhorizon.hollowengine.common.scene.pose.SceneAnimationSample
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.models.ModelAssetProvider
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.pose.evaluatePoses
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngine
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableQuatF
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ScenePoseAndConstraintTest {
    private val types = TestComponentTypes()

    @BeforeTest
    fun setUp() = types.registerConstraints()

    @AfterTest
    fun tearDown() {
        types.close()
        ModelPrefabImporter.invalidate()
    }

    @Test
    fun `worldTransform cache updates on parent and external changes without reallocating`() {
        var externalVersion = 1
        val externalMatrix = MutableMat4f().setIdentity().translate(10f, 0f, 0f)
        val parent = object : SceneTransformParent {
            override val matrix: Mat4f get() = externalMatrix
            override val version: Int get() = externalVersion
        }

        Scene(SceneContext.SERVER, transformParent = parent).use { scene ->
            val root = scene.create("root").apply { localTransform.translate(1f, 0f, 0f) }
            val mid = root.create("mid").apply { localTransform.translate(0f, 2f, 0f) }
            val leaf = mid.create("leaf").apply { localTransform.translate(0f, 0f, 3f) }

            val matrix = leaf.worldTransform
            assertEquals(11f, matrix.m03, 1e-5f)
            assertEquals(2f, matrix.m13, 1e-5f)
            assertEquals(3f, matrix.m23, 1e-5f)
            assertSame(matrix, leaf.worldTransform)

            root.localTransform.translate(4f, 0f, 0f)
            assertSame(matrix, leaf.worldTransform)
            assertEquals(15f, leaf.worldTransform.m03, 1e-5f)

            externalMatrix.setIdentity().translate(20f, 0f, 0f)
            externalVersion++
            assertSame(matrix, leaf.worldTransform)
            assertEquals(25f, leaf.worldTransform.m03, 1e-5f)
        }
    }

    @Test
    fun `Mat4f decompose handles rotations negative scale and zero scale without NaN`() {
        val composed = TrsTransformF()
            .translate(1f, -2f, 3f)
            .rotate(45f.deg, Vec3f.Y_AXIS)
            .scale(Vec3f(-2f, 3f, 4f))
        val t = MutableVec3f()
        val r = MutableQuatF()
        val s = MutableVec3f()
        composed.matrixF.decompose(t, r, s)
        assertEquals(1f, t.x, 1e-4f)
        assertEquals(-2f, t.y, 1e-4f)
        assertEquals(3f, t.z, 1e-4f)
        assertTrue(abs(s.x) > 1.99f && s.x < 0f)
        assertEquals(3f, s.y, 1e-4f)
        assertEquals(4f, s.z, 1e-4f)
        assertTrue(r.x.isFinite() && r.y.isFinite() && r.z.isFinite() && r.w.isFinite())

        val zeroScale = MutableMat4f().setIdentity().translate(4f, 5f, 6f).scale(0f)
        zeroScale.decompose(t, r, s)
        assertEquals(4f, t.x, 1e-4f)
        assertEquals(0f, s.x, 1e-4f)
        assertEquals(QuatF.IDENTITY, r)
    }

    @Test
    fun `ChildOf solves multi-hop chains deterministically and skips cycles explicitly`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val c = root.create("c").apply { localTransform.translate(10f, 0f, 0f) }
            val b = root.create("b").apply { localTransform.translate(0f, 1f, 0f) }
            val a = root.create("a").apply { localTransform.translate(0f, 0f, 1f) }

            a.attach(ChildOf(target = b.address, positionOffset = Vec3f(0f, 2f, 0f)))
            b.attach(ChildOf(target = c.address, positionOffset = Vec3f(1f, 0f, 0f)))

            var replicatedChanges = 0
            scene.onChanged.register { if (it.replicate) replicatedChanges++ }

            val report = SceneConstraintSolver.evaluateScene(scene)
            assertFalse(report.hasCycles)
            assertEquals(2, report.evaluatedCount)
            assertEquals(0, replicatedChanges)
            assertEquals(11f, b.worldTransform.m03, 1e-4f)
            assertEquals(11f, a.worldTransform.m03, 1e-4f)
            assertEquals(2f, a.worldTransform.m13, 1e-4f)

            val anchor = root.create("anchor").apply { localTransform.translate(0f, 5f, 0f) }
            val d = root.create("d")
            d.attach(ChildOf(target = anchor.address))
            c.attach(ChildOf(target = a.address))

            val cyclicReport = SceneConstraintSolver.evaluateScene(scene)
            assertTrue(cyclicReport.hasCycles)
            assertEquals(1, cyclicReport.evaluatedCount)
            assertEquals(5f, d.worldTransform.m13, 1e-4f)
        }
    }

    @Test
    fun `moving the model offset to its parent survives mounting animation and reload on both sides`() {
        val source = "test:models/placement.gltf"
        val height = 1.0625f
        val rest = TrsTransformF().translate(0f, height, 0f)
        val model = buildModel(NodeDefinition(0, "Model", mutableListOf(), rest))
        val path = listOf("actor", "Model")
        val prefab = ScenePrefab.of(ops = listOf(
            PrefabOp.AddNode(name = "actor", source = source),
            PrefabOp.AddNode(name = "other", source = source),
            PrefabOp.SetPose(path, SceneTransformSerializer.writePose(TrsTransformF())),
            PrefabOp.SetPose(listOf("actor"), SceneTransformSerializer.writePose(rest)),
        ))
        val clip = AuthoredAnimationClip("", AnimationAsset(nodes = listOf(
            NodeAnimationTrack(target = SceneAddress.self(path), property = NodeTrackProperty.POSITION,
                curves = listOf(TrackCurve(1, keys = listOf(CurveKey(0f, .25f))))),
        )))
        ModelPrefabImporter.setProvider { model }.use {
            for (context in listOf(SceneContext.SERVER, ClientSceneContext())) Scene(context).use { scene ->
                val stage = scene.create("stage")
                prefab.applyTo(stage)
                val actor = assertNotNull(stage.child("actor"))
                fun checkRest() {
                    val bone = assertNotNull(actor.child("Model"))
                    assertEquals(0f, bone.restTransform.translation.y)
                    assertEquals(height, bone.worldTransform.m13)
                    assertEquals(height, stage.child("other")!!.child("Model")!!.worldTransform.m13)
                }
                checkRest()
                SceneAnimationSample(stage, clip, .5f).evaluate()
                assertEquals(height + .25f, actor.child("Model")!!.worldTransform.m13)
                actor.reloadSceneSource()
                SceneAnimationSample(stage, AuthoredAnimationClip("", AnimationAsset.EMPTY), 0f).evaluate()
                checkRest()
                actor.reloadSceneSource()
                checkRest()
                actor.enabled = false
                actor.enabled = true
                checkRest()
            }
        }
    }

    @Test
    fun `ScenePoseEngine evaluates plain-scene constraints and multiple registered models together`() {
        fun armModel(): Model {
            val tip = NodeDefinition(1, "tip", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
            val base = NodeDefinition(0, "base", mutableListOf(tip), TrsTransformF())
            tip.parent = base
            return buildModel(base)
        }

        ModelPrefabImporter.setProvider(ModelAssetProvider { armModel() }).use {
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("root")
                val modelA = root.create("model_a").apply {
                    localTransform.translate(2f, 0f, 0f)
                    setSceneSource(SceneSource("test:arm_a.glb"))
                }
                val modelB = root.create("model_b").apply {
                    setSceneSource(SceneSource("test:arm_b.glb"))
                }
                val tipA = assertNotNull(modelA.resolveAddress(SceneAddress.self("base", "tip")))
                val prop = root.create("prop")
                prop.attach(ChildOf(target = tipA.address, positionOffset = Vec3f(0f, 0.5f, 0f)))

                val tipB = assertNotNull(modelB.resolveAddress(SceneAddress.self("base", "tip")))
                tipB.attach(IkChain(target = prop.address))

                assertEquals(2, scene.poseEngine.activeModels.size)

                scene.evaluatePoses(scopeRoot = root)
                assertEquals(2f, prop.worldTransform.m03, 1e-4f)
                assertEquals(1.5f, prop.worldTransform.m13, 1e-4f)

                modelB.enabled = false
                assertEquals(1, scene.poseEngine.activeModels.size)
            }
        }
    }
}
