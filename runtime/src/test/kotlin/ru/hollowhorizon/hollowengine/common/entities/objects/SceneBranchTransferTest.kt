package ru.hollowhorizon.hollowengine.common.entities.objects

import kotlinx.coroutines.*
import net.minecraft.resources.ResourceLocation
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.coroutines.SingleThreadDispatcher
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.nodes.*
import ru.hollowhorizon.hollowengine.common.scripting.source.ScriptId
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.*
import kotlin.math.abs
import kotlin.test.*

class SceneBranchTransferTest {
    @SchemaType
    @Syncable
    private class SyncedTag(var tag: String = "") : Component()

    @SchemaType
    private class PrivateData(var secret: Int = 0) : Component()

    @AllowsChildren(SyncedTag::class)
    private class Restricted : Component()

    @RequiresComponent(SyncedTag::class, search = ComponentSearch.PARENT)
    private class Dependent : Component()

    @SchemaType
    @Syncable
    private class TargetLink(var target: SceneAddress? = null) : Component()

    @RequiresExtension(SceneObject::class)
    class Charm(path: String, binding: NodeBinding) : NodeScript(path, binding) {
        @Local var value = 0
        @Local var stopped = false

        init {
            onSave { it.tag.putInt("value", value) }
            onLoad { value = it.tag.getInt("value") }
            onStop { stopped = true }
        }
    }

    private val namespace = "test_branch_transfer"
    private val stored = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private val prefabSource = object : PrefabSource {
        override val namespace = this@SceneBranchTransferTest.namespace
        override fun list() = stored.keys.toList()
        override fun read(id: ResourceLocation): ScenePrefab? = stored[id]
    }
    private val syncedId = "test:transfer_synced".rl
    private val privateId = "test:transfer_private".rl
    private val linkId = "test:transfer_link".rl
    private val program = TestNodeProgram(ScriptId("pack", "charm.node.kts"), Charm::class, construct = ::Charm)

    private lateinit var dispatcher: SingleThreadDispatcher
    private lateinit var scope: CoroutineScope

    private fun newScene(): Scene = Scene(SceneContext.SERVER).apply {
        setExtension(CoroutineScope::class, scope)
    }

    @BeforeTest
    fun setUp() {
        ComponentRegistry.register(syncedId, SyncedTag::class)
        ComponentRegistry.register(privateId, PrivateData::class)
        ComponentRegistry.register(linkId, TargetLink::class)
        program.publish()
        ScenePrefabs.register(prefabSource)

        dispatcher = SingleThreadDispatcher("transfer-test", Thread.currentThread())
        scope = CoroutineScope(SupervisorJob() + dispatcher)
    }

    @AfterTest
    fun tearDown() {
        scope.cancel()
        dispatcher.shutdown()
        ScenePrefabs.unregister(namespace)
        stored.clear()
        program.close()
        ComponentRegistry.unregister(linkId)
        ComponentRegistry.unregister(privateId)
        ComponentRegistry.unregister(syncedId)
    }

    @Test
    fun `transfer preserves world pose, createdIds, overrides, and live script state at large coordinates`() {
        val sourcePosition = Vector3d(15.0, 3.0, -4.0)
        val targetPosition = Vector3d(-2.0, 5.0, 12.0)
        val weaponId = "$namespace:sword".rl
        stored[weaponId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "blade"),
            ),
        )

        newScene().use { sourceScene ->
            newScene().use { targetScene ->
                val sourceRoot = sourceScene.create("object").apply {
                    localTransform.setCompositionOf(
                        Vec3f.ZERO,
                        QuatF(35f.deg, Vec3f.Y_AXIS),
                        Vec3f(1.5f, 1.5f, 1.5f),
                    )
                }
                val targetRoot = targetScene.create("object").apply {
                    localTransform.setCompositionOf(
                        Vec3f.ZERO,
                        QuatF((-50f).deg, Vec3f.Y_AXIS),
                        Vec3f(1.2f, 1.2f, 1.2f),
                    )
                }
                val mountParent = targetRoot.create("mount")
                mountParent.localTransform.setCompositionOf(
                    Vec3f(1.2f, -0.4f, 0.7f),
                    QuatF(25f.deg, Vec3f.Y_AXIS),
                    Vec3f(0.75f, 0.75f, 0.75f),
                )

                val branch = sourceRoot.create("arm")
                val branchAddress = branch.address
                branch.localTransform.setCompositionOf(
                    Vec3f(2.0f, 1.5f, -1.0f),
                    QuatF(45f.deg, Vec3f.X_AXIS),
                    Vec3f(1.1f, 0.9f, 1.2f),
                )
                branch.setSceneSource(SceneSource(weaponId.toString()))
                val blade = checkNotNull(branch.child("blade"))
                val bladeCompId = blade.attach(SyncedTag("glow"))

                val sub = branch.create("charm")
                val syncedCompId = sub.attach(SyncedTag("enchanted"))
                val privateCompId = sub.attach(PrivateData(99))
                assertTrue(NodeScriptRuntime.attach(sub, program.id.qualified))
                val original = sub.components.values.filterIsInstance<Charm>().single()
                val scriptCompId = original.componentId
                original.value = 42

                val expectedWorld = SceneBranchTransfer.computeExtractedPlacement(sourcePosition, branch.worldTransform)

                // Add a colliding sibling name in target to test disambiguation + undo restoration.
                mountParent.create("arm")

                val result = assertNotNull(
                    SceneBranchTransfer.transferBranch(
                        sourceRoot = sourceRoot,
                        sourcePosition = sourcePosition,
                        branchAddress = branchAddress,
                        targetRoot = targetRoot,
                        targetPosition = targetPosition,
                        targetParentAddress = mountParent.address,
                    )
                )
                dispatcher.runTasks()

                assertEquals("arm (2)", result.targetName)
                assertNull(sourceScene.resolve(branchAddress))

                val moved = assertNotNull(targetScene.resolve(result.targetAddress))
                assertEquals(mountParent, moved.parent)
                assertEquals("arm (2)", moved.name)
                assertEquals(SceneSource(weaponId.toString()), moved.sceneSource)
                assertEquals(
                    "glow",
                    (moved.child("blade")?.component(bladeCompId) as? SyncedTag)?.tag,
                )
                val movedSub = assertNotNull(moved.child("charm"))
                assertEquals("enchanted", (movedSub.component(syncedCompId) as? SyncedTag)?.tag)
                assertEquals(99, (movedSub.component(privateCompId) as? PrivateData)?.secret)
                val transferred = assertIs<Charm>(movedSub.component(scriptCompId))
                assertTrue(original.stopped)
                assertNotSame(original, transferred)
                assertSame(movedSub, transferred.owner)
                assertEquals(42, transferred.value)

                val actualWorld = SceneBranchTransfer.computeExtractedPlacement(targetPosition, moved.worldTransform)
                assertPlacementNear(expectedWorld, actualWorld)

                // Reverse transfer (undo) restores original name and local pose.
                val undone = assertNotNull(
                    SceneBranchTransfer.transferBranch(
                        sourceRoot = targetRoot,
                        sourcePosition = targetPosition,
                        branchAddress = result.targetAddress,
                        targetRoot = sourceRoot,
                        targetPosition = sourcePosition,
                        targetParentAddress = result.sourceParent,
                        preferredName = result.sourceName,
                        explicitLocalPose = result.sourceLocalPose,
                    )
                )
                dispatcher.runTasks()
                assertEquals("arm", undone.targetName)
                val restored = assertNotNull(sourceScene.resolve(undone.targetAddress))
                assertPlacementNear(
                    expectedWorld,
                    SceneBranchTransfer.computeExtractedPlacement(sourcePosition, restored.worldTransform),
                )
            }
        }
    }

    @Test
    fun `extract and restore preserve world pose and remap self-instance references`() {
        val sourcePosition = Vector3d(1000.0, 70.0, -250.0)

        newScene().use { sourceScene ->
            val sourceRoot = sourceScene.create("object").apply {
                localTransform.setCompositionOf(
                    Vec3f.ZERO,
                    QuatF(23f.deg, Vec3f.Z_AXIS),
                    Vec3f(1.2f, 1.2f, 1.2f),
                )
            }
            val turret = sourceRoot.create("turret")
            val turretAddress = turret.address
            turret.localTransform.setCompositionOf(
                Vec3f(2f, 3f, -1f),
                QuatF(30f.deg, Vec3f.Y_AXIS),
                Vec3f(1.5f, 0.75f, 1.5f),
            )
            val barrel = turret.create("barrel")
            val barrelAddress = barrel.address
            val linkCompId = barrel.attach(TargetLink(turretAddress))

            val expectedWorld = SceneBranchTransfer.computeExtractedPlacement(sourcePosition, turret.worldTransform)

            newScene().use { extractedScene ->
                val extractedRoot = extractedScene.create("object")
                val extracted = assertNotNull(
                    SceneBranchTransfer.extractBranch(
                        sourceRoot = sourceRoot,
                        sourcePosition = sourcePosition,
                        branchAddress = turretAddress,
                        extractedRoot = extractedRoot,
                    )
                )

                assertPlacementNear(expectedWorld, extracted.extractedPlacement)
                assertPlacementNear(
                    expectedWorld,
                    SceneBranchTransfer.ExtractedPlacement(
                        extracted.extractedPlacement.position,
                        extractedRoot.localTransform,
                    ),
                )
                assertNull(sourceScene.resolve(turretAddress))
                assertNull(sourceScene.resolve(barrelAddress))

                val extractedBarrel = assertNotNull(extractedRoot.child("barrel"))
                assertEquals(extractedRoot.address, (extractedBarrel.component(linkCompId) as? TargetLink)?.target)

                assertNotNull(
                    SceneBranchTransfer.restoreExtractedBranch(
                        extractedRoot = extractedRoot,
                        sourceRoot = sourceRoot,
                        sourceParentAddress = extracted.sourceParent,
                        originalName = extracted.sourceName,
                        originalLocalPose = extracted.sourceLocalPose,
                    )
                )
                val restoredBarrel = assertNotNull(sourceScene.resolve(barrelAddress))
                assertEquals(turretAddress, (restoredBarrel.component(linkCompId) as? TargetLink)?.target)
            }
        }
    }

    @Test
    fun `incompatible transfers and extractions leave the original instances running`() {
        newScene().use { source ->
            newScene().use { target ->
                val root = source.create("source")
                val destination = target.create("target")
                destination.attachLocal(Restricted())
                root.attach(SyncedTag())
                val branch = root.create("branch")
                val value = branch.addComponent<PrivateData>()
                assertNull(SceneBranchTransfer.transferBranch(
                    root, Vector3d(), branch.address, destination, Vector3d(), destination.address
                ))
                assertSame(branch, root.child("branch"))
                assertSame(value, branch.component(value.componentId))
                assertTrue(value.isActive)
                branch.attachLocal(Dependent())
                assertNull(SceneBranchTransfer.extractBranch(root, Vector3d(), branch.address, target.create("extracted")))
                assertSame(branch, root.child("branch"))
                assertTrue(value.isActive)
            }
        }
    }

    @Test
    fun `rejects virtual imported nodes and roots`() {
        val propId = "$namespace:prop".rl
        stored[propId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "part")))

        newScene().use { sourceScene ->
            val sourceRoot = sourceScene.create("object")
            val prop = sourceRoot.create("prop")
            prop.setSceneSource(SceneSource(propId.toString()))
            val virtualPart = checkNotNull(prop.child("part"))

            assertFalse(SceneBranchTransfer.isTransferableBranch(sourceRoot, sourceRoot.address))
            assertFalse(SceneBranchTransfer.isTransferableBranch(sourceRoot, virtualPart.address))
        }
    }

    private fun assertPlacementNear(
        expected: SceneBranchTransfer.ExtractedPlacement,
        actual: SceneBranchTransfer.ExtractedPlacement,
        eps: Double = 1.0e-3,
    ) {
        val expectedWorld = worldLinearMatrix(expected.localTransform.matrixF, expected.position)
        val actualWorld = worldLinearMatrix(actual.localTransform.matrixF, actual.position)
        assertTrue(abs(expected.position.x - actual.position.x) <= eps, "x: ${expected.position} != ${actual.position}")
        assertTrue(abs(expected.position.y - actual.position.y) <= eps, "y: ${expected.position} != ${actual.position}")
        assertTrue(abs(expected.position.z - actual.position.z) <= eps, "z: ${expected.position} != ${actual.position}")

        val eRot = MutableQuatF()
        val aRot = MutableQuatF()
        val eScl = MutableVec3f()
        val aScl = MutableVec3f()
        expectedWorld.decompose(MutableVec3f(), eRot, eScl)
        actualWorld.decompose(MutableVec3f(), aRot, aScl)
        assertTrue(abs(eScl.x - aScl.x) <= eps, "sx: $eScl != $aScl")
        assertTrue(abs(eScl.y - aScl.y) <= eps, "sy: $eScl != $aScl")
        assertTrue(abs(eScl.z - aScl.z) <= eps, "sz: $eScl != $aScl")
        val dot = abs(eRot.x * aRot.x + eRot.y * aRot.y + eRot.z * aRot.z + eRot.w * aRot.w)
        assertTrue(dot >= 1f - eps.toFloat(), "rot: $eRot != $aRot (dot=$dot)")
    }

    private fun worldLinearMatrix(local: Mat4f, position: Vector3d): Mat4f =
        MutableMat4f().translate(position.x.toFloat(), position.y.toFloat(), position.z.toFloat()).mul(local)
}
