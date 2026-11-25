package ru.hollowhorizon.hollowengine.client.vfx

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.applyTo
import ru.hollowhorizon.hollowengine.common.scene.editComponentData
import ru.hollowhorizon.hollowengine.common.scene.migration.LegacyVfxMigration
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import ru.hollowhorizon.hollowengine.common.vfx.VfxCurves
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmission
import ru.hollowhorizon.hollowengine.common.vfx.VfxEmitterSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeTypes
import ru.hollowhorizon.hollowengine.common.vfx.VfxPlaneSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxSpawn
import ru.hollowhorizon.hollowengine.common.vfx.VfxValue
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class VfxSceneHierarchyTest {
    private val registeredHandles = ArrayList<ExtensionHandle>()

    @BeforeTest
    fun registerDescriptors() {
        val types = VfxNodeTypes.all.map { it.specClass.java } + listOf(
            Mesh::class.java,
            VfxComponent::class.java,
            VfxCurves::class.java,
        )
        types.forEach { type ->
            if (ComponentDescriptorRegistry.descriptorOrNull(type.kotlin) == null) {
                registeredHandles += ComponentDescriptorRegistry.registerAnnotated(type)
            }
        }
    }

    @AfterTest
    fun unregisterDescriptors() {
        registeredHandles.forEach(ExtensionHandle::close)
        registeredHandles.clear()
    }

    @Test
    fun `a legacy asset resolves its timeline and draws through the scene transform`() {
        val legacyJson = """
            {
              "nodes": [
                {
                  "type": "hollowengine:vfx/group",
                  "id": "group",
                  "name": "group",
                  "transform": { "scale": [2.0, 1.0, 1.0] },
                  "children": [
                    {
                      "type": "hollowengine:vfx/plane",
                      "id": "plane",
                      "name": "plane",
                      "transform": { "rotation": [0.0, 0.0, 45.0] }
                    }
                  ]
                }
              ],
              "timeline": {
                "tracks": [
                  {
                    "node": "plane",
                    "property": "transform.position",
                    "curves": [
                      { "channel": 0, "keys": [ { "time": 0.0, "value": 3.0 } ] }
                    ]
                  }
                ]
              }
            }
        """.trimIndent()
        val prefab = LegacyVfxMigration.readLegacyPrefab(legacyJson.encodeToByteArray())
        VfxInstance.fromPrefab(prefab, "scene-test").use { instance ->
            instance.update(0f)
            val parent = instance.allNodes.first { it.sceneObject.name == "group" }
            val plane = instance.allNodes.first { it.sceneObject.name == "plane" }
            val owner = plane.sceneObject
            val address = owner.address
            assertSame(parent.sceneObject, owner.parent)
            assertSame(plane, instance.node(address))
            assertEquals(6f, plane.frame.matrix.m03)
            assertEquals(0f, owner.localTransform.translation.x)
            val version = owner.worldVersion
            val draws = VfxDrawList()
            instance.collect(draws, Matrix4f())
            assertEquals(plane.frame.matrix.copyTo(Matrix4f()), draws.quads.single().batch.matrix)
            val binding = assertNotNull(VfxBranch.meshBinding(owner))
            val mesh = owner.component(binding) as Mesh
            assertEquals(BuiltInMeshIds.PLANE, mesh.meshId)
            val edit = SceneEdit.Component(
                owner.address, binding, owner.editComponentData(binding, syncOnly = false),
                SceneComponentData.encode(mesh.copy(source = MeshSource.Procedural(BuiltInMeshIds.CUBE.toString())), enabled = true),
            )
            assertTrue(edit.applyTo(instance.sceneRoot))
            draws.clear()
            instance.collect(draws, Matrix4f())
            assertTrue(draws.quads.isEmpty())
            assertEquals(BuiltInMeshIds.CUBE, draws.meshes.single().geometry.id)
            assertTrue(edit.inverse().applyTo(instance.sceneRoot))
            assertEquals(BuiltInMeshIds.PLANE, (owner.component(binding) as Mesh).meshId)

            val stableRevision = owner.scene.revision
            instance.update(0f)
            assertEquals(version, owner.worldVersion)
            assertEquals(stableRevision, owner.scene.revision)
            parent.sceneObject.localTransform.translate(2f, 0f, 0f)
            assertTrue(instance.adoptScenePlacement(instance.sceneRoot))
            assertSame(owner, instance.node(address)?.sceneObject)
            assertEquals(8f, plane.frame.matrix.m03)
        }
    }

    @Test
    fun `disabling a group pauses its emitter and particles keep a single template node`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("effect")
            root.attach(VfxComponent(), id = VfxBranch.clockId)
            val group = root.create("group")
            val emitterNode = group.create("emitter")
            emitterNode.attach(
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.Const(20f), maxParticles = 128),
                    spawn = VfxSpawn(lifetime = VfxValue.Const(3f)),
                ),
                id = VfxBranch.settingsId,
            )
            val planeNode = emitterNode.create("plane")
            planeNode.attach(VfxPlaneSpec(), id = VfxBranch.settingsId)
            planeNode.attach(Mesh(BuiltInMeshIds.PLANE), id = VfxBranch.meshId)

            VfxInstance(root, "scene-particles").use { instance ->
                instance.update(0.25f)
                val runtime = instance.allNodes.first { it.sceneObject === emitterNode }
                val plane = instance.allNodes.first { it.sceneObject === planeNode }
                val particleCount = instance.particleCount
                assertTrue(particleCount > 0)
                assertSame(runtime.sceneObject, plane.sceneObject.parent)
                assertSame(plane.sceneObject, runtime.sceneObject.children.single())
                assertEquals(3, instance.allNodes.size)

                group.setEnabled(false)
                assertTrue(instance.adoptScenePlacement(root))
                assertFalse(plane.isActive)
                val age = checkNotNull(runtime.emitter).age
                instance.update(0.5f)
                assertEquals(age, runtime.emitter?.age)
                assertEquals(particleCount, instance.particleCount)
                group.setEnabled(true)
                assertTrue(instance.adoptScenePlacement(root))
                instance.update(0.5f)
                assertTrue(instance.particleCount > particleCount)
                assertEquals(3, instance.allNodes.size)
            }
        }
    }
}
