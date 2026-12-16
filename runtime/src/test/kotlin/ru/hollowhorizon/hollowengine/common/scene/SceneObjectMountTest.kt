package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationPose
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PosePriorities
import ru.hollowhorizon.hollowengine.client.models.internal.animator.applyAnimationPose
import ru.hollowhorizon.hollowengine.client.models.internal.animator.poseContributor
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.models.ModelNodeSource
import ru.hollowhorizon.hollowengine.common.models.SceneModelIndex
import ru.hollowhorizon.hollowengine.common.models.clearModelSource
import ru.hollowhorizon.hollowengine.common.models.setModelSource
import ru.hollowhorizon.hollowengine.common.scene.pose.poseDriver
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class SceneObjectMountTest {
    @AllowMultiple
    @SchemaType
    @Syncable
    private class SyncedTag(var label: String = "") : Component()

    private val namespace = "test_mount"
    private val prefabs = TestPrefabSource(namespace)
    private val types = TestComponentTypes()
    private val context = object : SceneContext { override val side = LogicalSide.SERVER }

    @BeforeTest
    fun setUp() {
        types.register("$namespace:synced".rl, SyncedTag::class)
        ScenePrefabs.register(prefabs)
    }

    @AfterTest
    fun tearDown() {
        ScenePrefabs.unregister(namespace)
        types.close()
    }

    @Test
    fun `animating an imported node uses and restores the current instance placement`() {
        val id = "$namespace:effect".rl
        val pose = SceneTransformSerializer.writePose(TrsTransformF().translate(0f, 4f, 0f))
        prefabs.files[id] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "part", pose = pose)))

        Scene(context).use { scene ->
            val root = scene.create("instance")
            root.setSceneSource(SceneSource(id.toString()))
            val part = assertNotNull(root.child("part"))
            val driver = root.poseDriver()
            val desired = TrsTransformF().translate(0f, 3f, 0f)

            for (y in listOf(1f, 0f)) {
                part.localTransform.set(TrsTransformF().translate(0f, y, 0f))
                val offset = ChildOfKeepPose.computeRestRelativeOffset(part, desired)
                assertEquals(3f - y, offset.position.y)
                driver.pipeline.register(part, poseContributor(PosePriorities.ANIMATOR) { target, _ ->
                    val index = assertNotNull(target.nodeIndex(part))
                    val animation = AnimationPose().apply { bone(index).translation = offset.position }
                    applyAnimationPose(animation, target, LayerBlendMode.Override, 1f)
                })
                driver.update(root, AnimatorEvaluationContext())
                assertEquals(desired.translation, part.localTransform.translation)
                assertEquals(offset.position, ChildOfKeepPose.computeRestRelativeOffset(part, desired).position)
                driver.reset()
                assertEquals(y, part.localTransform.translation.y)
            }
        }
    }

    @Test
    fun `SceneObject allocates mount defaults and model collaborators lazily and releases them when cleared`() {
        val baseId = "$namespace:lazy_prefab".rl
        val compId = UUID.randomUUID()
        prefabs.files[baseId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "Part"),
                PrefabOp.SetComponent(listOf("Part"), compId, checkNotNull(SceneComponentData.encode(SyncedTag("part"), true))),
            ),
        )

        Scene(context).use { scene ->
            val plain = scene.create("plain")
            assertNull(plain.sourceMount)
            assertNull(scene.extensionOrNull<SceneModelIndex>())

            // Model node is allocated only when setModelSource is called, and freed on clearModelSource.
            plain.setModelSource(object : ModelNodeSource {
                override val index = 0
                override val name = "plain"
                override val path = "plain"
                override val hasMesh = false
                override val skinJoints = emptyList<Int>()
                override val restTransform = TrsTransformF()
            })
            assertNotNull(scene.extensionOrNull<SceneModelIndex>()?.get(plain))
            plain.clearModelSource()
            assertNull(scene.extensionOrNull<SceneModelIndex>()?.get(plain))

            // Mount and defaults allocate only on mount roots / imported nodes, and clear on unpackSceneSource.
            plain.setSceneSource(SceneSource(baseId.toString()))
            assertNotNull(plain.sourceMount)
            val part = assertNotNull(plain.child("Part"))
            assertNull(part.sourceMount)

            plain.unpackSceneSource()
            assertNull(plain.sourceMount)
            assertNull(part.sourceMount)
            assertFalse(part.isImported)
        }
    }
}
