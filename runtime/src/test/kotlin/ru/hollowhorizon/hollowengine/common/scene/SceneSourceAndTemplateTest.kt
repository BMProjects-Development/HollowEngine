package ru.hollowhorizon.hollowengine.common.scene

import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import net.minecraft.resources.ResourceLocation
import org.joml.Matrix4f
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.decals.decalsOrNull
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.collectDraws
import ru.hollowhorizon.hollowengine.client.render.hasDraws
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scripting.story.functions.entities.resetMaterials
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
    private val stored = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private val prefabSource = object : PrefabSource {
        override val namespace: String = this@SceneSourceAndTemplateTest.namespace
        override fun list(): List<ResourceLocation> = stored.keys.toList()
        override fun read(id: ResourceLocation): ScenePrefab? = stored[id]
    }
    private val descriptors = listOf(
        ComponentDescriptor("test:src_mesh".rl, Mesh::class, Mesh.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:src_sound".rl, Sound::class, Sound.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:src_decal".rl, Decal::class, Decal.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:src_emitter".rl, VfxEmitterSpec::class, VfxEmitterSpec.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
    )

    @BeforeTest
    fun setUp() {
        descriptors.forEach(ComponentDescriptorRegistry::register)
        ScenePrefabs.register(prefabSource)
    }

    @AfterTest
    fun tearDown() {
        ScenePrefabs.unregister(namespace)
        stored.clear()
        descriptors.forEach { ComponentDescriptorRegistry.unregisterDescriptor(it.id) }
    }

    @Test
    fun repeatedNamesKeepDistinctDefaultsAcrossInheritance() {
        val base = "$namespace:base".rl
        val derived = "$namespace:derived".rl
        fun part(x: Float) = PrefabOp.AddNode(
            name = "part", pose = SceneTreeData.writePose(TrsTransformF().translate(x, 0f, 0f)), enabled = x > 1f,
        )
        stored[base] = ScenePrefab.of(ops = listOf(part(1f)))
        stored[derived] = ScenePrefab.of(base = base.toString(), ops = listOf(part(2f)))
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
        stored[inner] = capturePrefab { root -> root.create("leaf").localTransform.translate(1f, 0f, 0f) }
        val path = listOf(ScenePathSegment("holder"), ScenePathSegment("leaf"))
        stored[outer] = ScenePrefab.of(ops = listOf(
            PrefabOp.AddNode(name = "holder", source = inner.toString()),
            PrefabOp.SetPose(path, SceneTreeData.writePose(TrsTransformF().translate(3f, 0f, 0f))),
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
    fun resetMaterialsUsesTheOriginalPrefabSlot() {
        val prefab = "$namespace:painted".rl
        val id = UUID.randomUUID()
        val mesh = Mesh(BuiltInMeshIds.CUBE, material = MaterialRef.Model("paint"))
        stored[prefab] = capturePrefab { it.attach(mesh, id) }
        Scene(SceneContext.SERVER).use { scene ->
            val node = scene.create("box")
            node.setSceneSource(SceneSource(prefab.toString()))
            node.setComponent(id, mesh.copy(material = MaterialRef.Model("replacement")))
            node.resetMaterials("paint")
            assertEquals(mesh, node.component(id))
        }
    }

    @Test
    fun `prefab scene source mounts as imported nodes, saves only overrides, reloads live, and unpacks cleanly`() {
        val barrelMeshId = UUID.nameUUIDFromBytes("barrel-mesh".toByteArray())
        val turretId = "$namespace:turret".rl
        stored[turretId] = capturePrefab { root ->
            val barrel = root.create("barrel")
            barrel.localTransform.set(TrsTransformF().translate(0f, 1f, 0f))
            barrel.attach(Mesh(BuiltInMeshIds.CUBE), barrelMeshId)
        }

        val saved = Scene(SceneContext.SERVER).use { scene ->
            val world = scene.create("world")
            val turret = world.create("turret_1")
            turret.setSceneSource(SceneSource(turretId.toString()))

            val barrel = assertNotNull(turret.importedChild(ScenePathSegment("barrel")))
            assertNull(barrel.createdId)
            assertEquals(BuiltInMeshIds.CUBE, (barrel.component(barrelMeshId) as Mesh).meshId)
            assertEquals(1f, barrel.localTransform.translation.y)

            // Add an instance override (extra component + authored child) on top of the imported barrel.
            val soundId = barrel.attach(Sound(source = "minecraft:block.beacon.ambient"))
            val laser = barrel.create("laser")

            // Reloading after the prefab asset changes updates defaults and adds new children while preserving overrides.
            stored[turretId] = capturePrefab { root ->
                val updatedBarrel = root.create("barrel")
                updatedBarrel.localTransform.set(TrsTransformF().translate(0f, 1f, 0f))
                updatedBarrel.attach(Mesh(BuiltInMeshIds.SPHERE), barrelMeshId)
                root.create("scope")
            }
            Scene.reloadAll(LogicalSide.SERVER)

            assertSame(barrel, turret.importedChild(ScenePathSegment("barrel")))
            assertEquals(BuiltInMeshIds.SPHERE, (barrel.component(barrelMeshId) as Mesh).meshId)
            assertEquals("minecraft:block.beacon.ambient", (barrel.component(soundId) as Sound).source)
            assertSame(laser, barrel.children.single())
            assertNotNull(turret.importedChild(ScenePathSegment("scope")))

            // Persisted data stores only the base link and ops, not the prefab's own structure.
            val tag = SceneTreeData.writeNode(turret, syncOnly = false)
            assertEquals(turretId.toString(), tag.getString("base"))
            assertFalse(tag.contains("children"))
            assertFalse(tag.contains("overrides"))
            val ops = tag.getList("ops", 10)
            assertEquals(2, ops.size) // Sound SetComponent on barrel + AddNode laser under barrel
            tag
        }

        // Loading into a fresh scene restores the mounted prefab AND the instance overrides.
        Scene(SceneContext.SERVER).use { replicaScene ->
            val replica = replicaScene.create("turret_1")
            SceneTreeData.apply(replica, saved, syncOnly = false)

            assertEquals(SceneSource(turretId.toString()), replica.sceneSource)
            val barrel = assertNotNull(replica.importedChild(ScenePathSegment("barrel")))
            assertNotNull(replica.importedChild(ScenePathSegment("scope")))
            assertEquals(BuiltInMeshIds.SPHERE, (barrel.component(barrelMeshId) as Mesh).meshId)
            assertEquals("minecraft:block.beacon.ambient", barrel.components.values.filterIsInstance<Sound>().single().source)
            assertEquals("laser", barrel.children.single().name)

            // Unpacking breaks the link and promotes imported nodes into independent authored objects.
            replica.unpackSceneSource()
            assertNull(replica.sceneSource)
            assertNotNull(barrel.createdId)
            assertSame(barrel, replicaScene.resolve(SceneAddress(assertNotNull(barrel.createdId))))
        }
    }

    @Test
    fun `recursive prefab sources stop cleanly without infinite recursion`() {
        val loopA = "$namespace:loop_a".rl
        val loopB = "$namespace:loop_b".rl
        stored[loopA] = capturePrefab { root ->
            root.create("child_b").setSceneSource(SceneSource(loopB.toString()))
        }
        stored[loopB] = capturePrefab { root ->
            root.create("child_a").setSceneSource(SceneSource(loopA.toString()))
        }

        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            root.setSceneSource(SceneSource(loopA.toString()))
            val childB = assertNotNull(root.importedChild(ScenePathSegment("child_b")))
            val childA = assertNotNull(childB.importedChild(ScenePathSegment("child_a")))
            // The recursive link back to loop_a is skipped cleanly.
            assertNull(childA.importedChild(ScenePathSegment("child_b")))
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
            particle.attach(Decal())
            assertTrue(particle.isTemplate)
            assertTrue(particle.enabled)
            assertFalse(particle.isActive)
            assertFalse(scene.hasDraws)

            val frame = RenderFrame(isPreview = true)
            scene.collectDraws(frame, Matrix4f())
            assertTrue(frame.decalsOrNull()?.draws.orEmpty().isEmpty())

            // Disabling the emitter component releases template isolation on its children.
            emitter.setComponentEnabled(emitterId, false)
            assertFalse(emitter.isolatesChildren)
            assertFalse(particle.isTemplate)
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
