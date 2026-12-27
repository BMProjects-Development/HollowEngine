package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import org.joml.Matrix4f
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.decals.decalsOrNull
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.collectDraws
import ru.hollowhorizon.hollowengine.client.render.hasDraws
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.MaterialInstance
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.resetMaterials
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.setMaterial
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SceneSourceAndTemplateTest {
    private val namespace = "test_sources"
    private val prefabs = TestPrefabSource(namespace)
    private val types = TestComponentTypes()

    @BeforeTest
    fun setUp() {
        types.register(MaterialInstance::class)
        types.register(Decal::class)
        types.register("test:src_mesh".rl, Mesh::class, synced = true)
        types.register("test:src_sound".rl, Sound::class, synced = true)
        types.register("test:src_emitter".rl, VfxEmitterSpec::class, synced = true)
        prefabs.register()
    }

    @AfterTest
    fun tearDown() {
        prefabs.unregister()
        types.close()
    }

    @Test
    fun inheritedAndDerivedSiblingsKeepDistinctDefaultsAcrossInheritance() {
        val base = "$namespace:base".rl
        val derived = "$namespace:derived".rl
        fun part(name: String, x: Float) = PrefabOp.AddNode(
            name = name, pose = SceneTransformSerializer.writePose(TrsTransformF().translate(x, 0f, 0f)), enabled = x > 1f,
        )
        prefabs.files[base] = ScenePrefab.of(ops = listOf(part("part", 1f)))
        prefabs.files[derived] = ScenePrefab.of(base = base.toString(), ops = listOf(part("part#2", 2f)))
        Scene(SceneContext.SERVER).use { scene ->
            val owner = scene.create("assembly")
            owner.setSceneSource(SceneSource(derived.toString()))
            assertEquals(listOf(1f, 2f), owner.children.map { it.localTransform.translation.x })
            assertEquals(listOf(false, true), owner.children.map { it.enabled })
            assertTrue(ScenePrefab.capture(owner).ops.isEmpty())
        }
    }

    @Test
    fun nestedMountsResetToTheOuterResourceWithoutSharingLiveTransforms() {
        val inner = "$namespace:inner".rl
        val outer = "$namespace:outer".rl
        prefabs.files[inner] = capturePrefab { root -> root.create("leaf").localTransform.translate(1f, 0f, 0f) }
        val path = listOf("holder", "leaf")
        prefabs.files[outer] = ScenePrefab.of(ops = listOf(
            PrefabOp.AddNode(name = "holder", source = inner.toString()),
            PrefabOp.SetPose(path, SceneTransformSerializer.writePose(TrsTransformF().translate(3f, 0f, 0f))),
            PrefabOp.SetEnabled(path, false),
        ))
        Scene(SceneContext.SERVER).use { scene ->
            fun mount(name: String) = scene.create(name).apply { setSceneSource(SceneSource(outer.toString())) }
            val first = mount("one")
            val second = mount("two")
            val leaf = first.children.single().children.single()
            val other = second.children.single().children.single()
            assertEquals(3f, leaf.localTransform.translation.x)
            assertFalse(leaf.enabled)
            leaf.localTransform.translate(5f, 0f, 0f)
            leaf.enabled = true
            assertEquals(3f, other.localTransform.translation.x)
            assertFalse(other.enabled)
            assertTrue(SceneEdit.Pose(leaf.address, leaf.editPoseData(), null).applyTo(first))
            assertEquals(3f, leaf.localTransform.translation.x)
            assertNull(leaf.editPoseData())
            assertEquals(listOf(PrefabOp.SetEnabled(path, true)), ScenePrefab.capture(first).ops)
            assertTrue(ScenePrefab.capture(second).ops.isEmpty())
        }
    }

    @Test
    fun resetMaterialsRestoresThePrefabDefinitionWithoutRebindingMeshes() {
        val prefab = "$namespace:painted".rl
        val id = UUID.randomUUID()
        val address = ComponentAddress(SceneAddress.self(), UUID.randomUUID())
        val mesh = Mesh(BuiltInMeshIds.CUBE, material = MaterialRef.Instance(address))
        val original = MaterialSpec("test:original.material")
        prefabs.files[prefab] = capturePrefab {
            it.attach(MaterialInstance("paint", original), address.id)
            it.attach(mesh.cloneConfig(), id)
        }
        Scene(SceneContext.SERVER).use { scene ->
            val node = scene.create("box")
            node.setSceneSource(SceneSource(prefab.toString()))
            val instance = assertNotNull(address.resolve<MaterialInstance>(node))
            val bound = (node.component(id) as Mesh).material as MaterialRef.Instance
            assertSame(instance, bound.target.resolve<MaterialInstance>(node))
            val replacement = MaterialSpec("test:replacement.material")
            node.setMaterial("paint", replacement)
            assertEquals(replacement, instance.material)
            assertEquals(bound, (node.component(id) as Mesh).material)
            val independent = MaterialRef.Resource("test:independent.material")
            node.setComponent(id, mesh.edited { material = independent })
            node.resetMaterials("paint")
            assertEquals(original, instance.material)
            assertSame(instance, node.component(address.id))
            assertEquals(independent, (node.component(id) as Mesh).material)
        }
    }

    @Test
    fun `prefab scene source mounts as imported nodes, saves only overrides, reloads live, and unpacks cleanly`() {
        val barrelMeshId = UUID.nameUUIDFromBytes("barrel-mesh".toByteArray())
        val turretId = "$namespace:turret".rl
        prefabs.files[turretId] = capturePrefab { root ->
            val barrel = root.create("barrel")
            barrel.localTransform.set(TrsTransformF().translate(0f, 1f, 0f))
            barrel.attach(Mesh(BuiltInMeshIds.CUBE), barrelMeshId)
        }

        val saved = Scene(SceneContext.SERVER).use { scene ->
            val world = scene.create("world")
            val turret = world.create("turret_1")
            turret.setSceneSource(SceneSource(turretId.toString()))

            val barrel = assertNotNull(turret.child("barrel"))
            assertTrue(barrel.isImported)
            assertEquals(BuiltInMeshIds.CUBE, (barrel.component(barrelMeshId) as Mesh).meshId)
            assertEquals(1f, barrel.localTransform.translation.y)

            // Add an instance override (extra component + authored child) on top of the imported barrel.
            val soundId = barrel.attach(Sound(source = "minecraft:block.beacon.ambient"))
            val laser = barrel.create("laser")

            // Reloading after the prefab asset changes updates defaults and adds new children while preserving overrides.
            prefabs.files[turretId] = capturePrefab { root ->
                val updatedBarrel = root.create("barrel")
                updatedBarrel.localTransform.set(TrsTransformF().translate(0f, 1f, 0f))
                updatedBarrel.attach(Mesh(BuiltInMeshIds.SPHERE), barrelMeshId)
                root.create("scope")
            }
            Scene.reloadAll(LogicalSide.SERVER)

            assertSame(barrel, turret.child("barrel"))
            assertEquals(BuiltInMeshIds.SPHERE, (barrel.component(barrelMeshId) as Mesh).meshId)
            assertEquals("minecraft:block.beacon.ambient", (barrel.component(soundId) as Sound).source)
            assertSame(laser, barrel.children.single())
            assertNotNull(turret.child("scope"))

            val branch = ScenePrefab.branch(turret)
            assertEquals(turretId.toString(), branch.base)
            assertEquals(2, branch.ops.size)
            branch
        }

        // Loading into a fresh scene restores the mounted prefab AND the instance overrides.
        Scene(SceneContext.SERVER).use { replicaScene ->
            val replica = replicaScene.create("turret_1")
            PrefabOverrides.replace(replica, saved)

            assertEquals(SceneSource(turretId.toString()), replica.sceneSource)
            val barrel = assertNotNull(replica.child("barrel"))
            assertNotNull(replica.child("scope"))
            assertEquals(BuiltInMeshIds.SPHERE, (barrel.component(barrelMeshId) as Mesh).meshId)
            assertEquals("minecraft:block.beacon.ambient", barrel.components.values.filterIsInstance<Sound>().single().source)
            assertEquals("laser", barrel.children.single().name)

            // Unpacking breaks the link and promotes imported nodes into independent authored objects.
            replica.unpackSceneSource()
            assertNull(replica.sceneSource)
            assertFalse(barrel.isImported)
            assertSame(barrel, replicaScene.resolve(barrel.address))
        }
    }

    @Test
    fun `recursive prefab sources stop cleanly without infinite recursion`() {
        val loopA = "$namespace:loop_a".rl
        val loopB = "$namespace:loop_b".rl
        prefabs.files[loopA] = capturePrefab { root ->
            root.create("child_b").setSceneSource(SceneSource(loopB.toString()))
        }
        prefabs.files[loopB] = capturePrefab { root ->
            root.create("child_a").setSceneSource(SceneSource(loopA.toString()))
        }

        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            root.setSceneSource(SceneSource(loopA.toString()))
            val childB = assertNotNull(root.child("child_b"))
            val childA = assertNotNull(childB.child("child_a"))
            // The recursive link back to loop_a is skipped cleanly.
            assertNull(childA.child("child_b"))
        }
    }

    @Test
    fun `emitter isolates its child branch as an inactive template while staying active itself`() {
        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val emitter = scene.create("emitter")
            val emitterId = emitter.attach(VfxEmitterSpec())
            assertTrue(emitter.isActive)
            assertTrue(emitter.isolatesChildren)
            assertFalse(emitter.isTemplate)

            val particle = emitter.create("particle")
            particle.attach(Mesh(BuiltInMeshIds.PLANE))
            assertTrue(particle.isTemplate)
            assertTrue(particle.enabled)
            assertFalse(particle.isActive)
            assertFalse(scene.hasDraws)

            particle.attach(Decal())
            assertTrue(scene.hasDraws)
            val frame = RenderFrame(isPreview = true)
            scene.collectDraws(frame, Matrix4f())
            assertTrue(frame.decalsOrNull()?.draws.orEmpty().isEmpty())

            // Disabling the emitter component releases template isolation on its children.
            emitter.setComponentEnabled(emitterId, false)
            assertFalse(emitter.isolatesChildren)
            assertFalse(particle.isTemplate)
            assertTrue(particle.isActive)
            assertTrue(scene.hasDraws)

            emitter.setComponentEnabled(emitterId, true)
            assertFalse(particle.isActive)
            emitter.detach(emitterId)
            assertTrue(particle.isActive)
            assertTrue(scene.hasDraws)
        }
    }

    private fun capturePrefab(build: (SceneObject) -> Unit): ScenePrefab =
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("prefab")
            build(root)
            ScenePrefab.capture(root)
        }
}
