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
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.assertNull
import kotlin.math.abs
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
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
    fun `persistedTransform fires save events and serializes while localTransform stays transient`() {
        Scene(SceneContext.SERVER).use { scene ->
            val parent = scene.create("parent").apply { persistedTransform.translate(1f, 0f, 0f) }
            val node = parent.create("box").apply { persistedTransform.translate(2f, 3f, 4f) }
            val events = ArrayList<SceneChangedEvent.Kind>()
            scene.onChanged.register { if (it.persistent) events += it.kind }

            node.localTransform.set(TrsTransformF().translate(9f, 8f, 7f))
            assertTrue(events.isEmpty())
            assertEquals(10f, node.worldTransform.m03, 1e-5f)
            assertEquals(2f, node.persistedTransformOrNull?.translation?.x)

            val saved = SceneTreeData.writeNode(parent, syncOnly = false)
            Scene(SceneContext.SERVER).use { reloaded ->
                val replica = reloaded.create("parent", checkNotNull(parent.createdId))
                SceneTreeData.apply(replica, saved, syncOnly = false)
                val restoredNode = replica.children.single()
                assertEquals(2f, restoredNode.localTransform.translation.x, 1e-5f)
                assertEquals(3f, restoredNode.localTransform.translation.y, 1e-5f)
                assertEquals(4f, restoredNode.localTransform.translation.z, 1e-5f)
            }

            node.persistedTransform.translate(1f, 0f, 0f)
            assertEquals(listOf(SceneChangedEvent.Kind.TRANSFORM), events)
            assertEquals(3f, node.localTransform.translation.x, 1e-5f)
            assertEquals(4f, node.worldTransform.m03, 1e-5f)

            node.persistedTransform.setIdentity()
            assertEquals(null, node.persistedTransformOrNull)
            assertEquals(0f, node.localTransform.translation.x, 1e-5f)
        }
    }

    @Test
    fun `mutating a detached persistedTransform handle cannot overwrite a newer baseline or live pose`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val node = root.create("prop")
            val handleA = node.persistedTransform
            handleA.translate(2f, 0f, 0f)
            assertEquals(2f, node.localTransform.translation.x, 1e-5f)

            node.resetPersistedTransform()
            assertEquals(null, node.persistedTransformOrNull)
            assertEquals(0f, node.localTransform.translation.x, 1e-5f)

            val handleB = node.persistedTransform
            handleB.translate(5f, 1f, -3f)
            assertEquals(5f, node.localTransform.translation.x, 1e-5f)

            val snapshotBeforeStaleWrite = SceneTreeData.writeNode(root, syncOnly = false)
            var saveEvents = 0
            scene.onChanged.register { if (it.persistent) saveEvents++ }

            // Mutating stale handle A after reset + handle B must have zero effect.
            handleA.translate(99f, 42f, -17f)

            assertEquals(0, saveEvents)
            assertEquals(5f, node.localTransform.translation.x, 1e-5f)
            assertEquals(1f, node.localTransform.translation.y, 1e-5f)
            assertEquals(-3f, node.localTransform.translation.z, 1e-5f)
            assertEquals(5f, node.persistedTransformOrNull?.translation?.x)
            assertEquals(snapshotBeforeStaleWrite, SceneTreeData.writeNode(root, syncOnly = false))
        }
    }

    @Test
    fun `persistedEnabled fires save events and prunes baseline while runtime enabled stays transient`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val node = root.create("prop")
            var saveEvents = 0
            scene.onChanged.register { if (it.persistent) saveEvents++ }

            assertNull(node.persistedEnabledOrNull)
            assertTrue(node.persistedEnabled)
            assertTrue(node.enabled)

            // Runtime toggle updates activity without firing persistent save events or touching persistedEnabled.
            node.enabled = false
            assertFalse(node.enabled)
            assertFalse(node.isActive)
            assertTrue(node.persistedEnabled)
            assertNull(node.persistedEnabledOrNull)
            assertEquals(0, saveEvents)

            // Persisted toggle updates both persistedEnabled and runtime enabled, firing a save event.
            node.persistedEnabled = false
            assertFalse(node.persistedEnabled)
            assertEquals(false, node.persistedEnabledOrNull)
            assertFalse(node.enabled)
            assertEquals(1, saveEvents)

            // Resetting restores defaultEnabled (true) and prunes persistedEnabledOrNull.
            node.resetPersistedEnabled()
            assertTrue(node.persistedEnabled)
            assertNull(node.persistedEnabledOrNull)
            assertTrue(node.enabled)
            assertEquals(2, saveEvents)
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

            var saveEvents = 0
            scene.onChanged.register { if (it.persistent) saveEvents++ }

            val report = SceneConstraintSolver.evaluateScene(scene)
            assertFalse(report.hasCycles)
            assertEquals(2, report.evaluatedCount)
            assertEquals(0, saveEvents)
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

                modelB.persistedEnabled = false
                assertEquals(1, scene.poseEngine.activeModels.size)
            }
        }
    }
}
