package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.KSerializer
import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.models.IkChain
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.ModelAssetProvider
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.pose.authoredLocalTransform
import ru.hollowhorizon.hollowengine.common.scene.pose.clearTransientPose
import ru.hollowhorizon.hollowengine.common.scene.pose.evaluatePoses
import ru.hollowhorizon.hollowengine.common.scene.pose.hasTransientPose
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngine
import ru.hollowhorizon.hollowengine.common.scene.pose.setTransientPose
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.decomposeSafely
import ru.hollowhorizon.hollowengine.common.utils.math.deg
import ru.hollowhorizon.hollowengine.common.utils.math.isFinite
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.math.abs
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

class ScenePoseAndConstraintTest {
    private val registeredIds = ArrayList<ResourceLocation>()

    @BeforeTest
    fun setUp() {
        registerIfMissing(ChildOf.TYPE_ID.rl, ChildOf::class, ChildOf.serializer())
        registerIfMissing(ModelArmature.TYPE_ID, ModelArmature::class, ModelArmature.serializer())
        registerIfMissing("hollowengine:ik_chain".rl, IkChain::class, IkChain.serializer())
    }

    @AfterTest
    fun tearDown() {
        registeredIds.forEach(ComponentDescriptorRegistry::unregisterDescriptor)
        registeredIds.clear()
        ModelPrefabImporter.invalidate()
    }

    private fun <T : Any> registerIfMissing(
        id: ResourceLocation,
        type: KClass<T>,
        serializer: KSerializer<T>,
    ) {
        if (ComponentDescriptorRegistry.descriptorOrNull(id) == null &&
            ComponentDescriptorRegistry.descriptorOrNull(type) == null
        ) {
            ComponentDescriptorRegistry.register(
                ComponentDescriptor(id, type, serializer, syncPolicy = ComponentSyncPolicy.SYNC)
            )
            registeredIds += id
        }
    }

    @Test
    fun `worldTransform cache avoids redundant recomputation and updates on parent and external changes`() {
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

            val v0 = leaf.worldVersion
            assertEquals(11f, leaf.worldTransform.m03, 1e-5f)
            assertEquals(2f, leaf.worldTransform.m13, 1e-5f)
            assertEquals(3f, leaf.worldTransform.m23, 1e-5f)
            assertEquals(v0, leaf.worldVersion)
            assertEquals(v0, leaf.worldVersion)

            root.localTransform.translate(4f, 0f, 0f)
            val v1 = leaf.worldVersion
            assertTrue(v1 > v0)
            assertEquals(15f, leaf.worldTransform.m03, 1e-5f)
            assertEquals(v1, leaf.worldVersion)

            externalMatrix.setIdentity().translate(20f, 0f, 0f)
            externalVersion++
            val v2 = leaf.worldVersion
            assertTrue(v2 > v1)
            assertEquals(25f, leaf.worldTransform.m03, 1e-5f)
        }
    }

    @Test
    fun `ScenePoseLayer preserves authored transform without polluting SceneObject revision`() {
        Scene(SceneContext.SERVER).use { scene ->
            val node = scene.create("box").apply { localTransform.translate(2f, 3f, 4f) }
            val revBefore = scene.revision
            val branchBefore = node.branchRevision

            node.setTransientPose(TrsTransformF().translate(9f, 8f, 7f))
            assertTrue(node.hasTransientPose)
            assertEquals(revBefore, scene.revision)
            assertEquals(branchBefore, node.branchRevision)
            assertEquals(9f, node.localTransform.translation.x, 1e-5f)
            assertEquals(2f, node.authoredLocalTransform.translation.x, 1e-5f)

            node.clearTransientPose()
            assertFalse(node.hasTransientPose)
            assertEquals(2f, node.localTransform.translation.x, 1e-5f)
            assertEquals(revBefore, scene.revision)

            node.setTransientPose(TrsTransformF().translate(9f, 8f, 7f))
            node.localTransform.setCompositionOf(Vec3f(5f, 6f, 7f), QuatF.IDENTITY, Vec3f.ONES)
            assertFalse(node.hasTransientPose)
            assertEquals(5f, node.authoredLocalTransform.translation.x, 1e-5f)
            assertTrue(scene.revision > revBefore)
        }
    }

    @Test
    fun `decomposeSafely handles rotations negative scale zero scale and rejects non-finite matrices`() {
        val composed = TrsTransformF()
            .translate(1f, -2f, 3f)
            .rotate(45f.deg, Vec3f.Y_AXIS)
            .scale(Vec3f(-2f, 3f, 4f))
        val decomposed = assertNotNull(composed.matrixF.decomposeSafely())
        assertEquals(1f, decomposed.translation.x, 1e-4f)
        assertEquals(-2f, decomposed.translation.y, 1e-4f)
        assertEquals(3f, decomposed.translation.z, 1e-4f)
        assertTrue(abs(decomposed.scale.x) > 1.99f && decomposed.scale.x < 0f)
        assertEquals(3f, decomposed.scale.y, 1e-4f)
        assertEquals(4f, decomposed.scale.z, 1e-4f)

        val zeroScale = MutableMat4f().setIdentity().translate(4f, 5f, 6f).scale(0f)
        val zeroDecomposed = assertNotNull(zeroScale.decomposeSafely())
        assertEquals(4f, zeroDecomposed.translation.x, 1e-4f)
        assertEquals(0f, zeroDecomposed.scale.x, 1e-4f)

        val nanMatrix = MutableMat4f().setIdentity().apply { m03 = Float.NaN }
        assertFalse(nanMatrix.isFinite())
        assertNull(nanMatrix.decomposeSafely())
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

            val report = SceneConstraintSolver.evaluateScene(scene)
            assertFalse(report.hasCycles)
            assertEquals(2, report.evaluatedCount)
            assertEquals(11f, b.worldTransform.m03, 1e-4f)
            assertEquals(11f, a.worldTransform.m03, 1e-4f)
            assertEquals(2f, a.worldTransform.m13, 1e-4f)

            SceneConstraintSolver.clearAppliedBeforeAnimation(scene)
            assertEquals(0f, a.localTransform.translation.x, 1e-4f)
            assertEquals(1f, a.localTransform.translation.z, 1e-4f)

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
    fun `ScenePoseEngine evaluates plain-scene constraints and multiple registered models together`() {
        fun armModel(): Model {
            val tip = NodeDefinition(1, "tip", mutableListOf(), TrsTransformF().translate(0f, 1f, 0f))
            val base = NodeDefinition(0, "base", mutableListOf(tip), TrsTransformF())
            tip.parent = base
            return Model(0, listOf(ModelScene(listOf(base))), emptySet())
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

                modelB.setEnabled(false)
                assertEquals(1, scene.poseEngine.activeModels.size)
            }
        }
    }
}
