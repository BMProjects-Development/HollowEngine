package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.nbt.NbtIo
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.SceneTreeData
import ru.hollowhorizon.hollowengine.common.scene.applyTo
import ru.hollowhorizon.hollowengine.common.scene.editComponentData
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class VfxNativeAuthoringTest {
    private val descriptors = VfxNodeTypes.all.map { nodeDescriptor(it) } + listOf(
        ComponentDescriptor("test:native_mesh".rl, Mesh::class, Mesh.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:native_vfx".rl, VfxComponent::class, VfxComponent.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        ComponentDescriptor("test:native_curves".rl, VfxCurves::class, VfxCurves.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
    )

    @BeforeTest
    fun register() = descriptors.forEach(ComponentDescriptorRegistry::register)

    @AfterTest
    fun unregister() = descriptors.forEach { ComponentDescriptorRegistry.unregisterDescriptor(it.id) }

    @Test
    fun `legacy file is edited and reopened as a scene with curves on their owners`() {
        HollowIdeVfxDocument(legacy()).use { document ->
            assertNull(document.error)
            val plane = assertNotNull(document.node("plane"))
            val mesh = plane.components.entries.single { it.value is Mesh }
            val before = plane.editComponentData(mesh.key, syncOnly = true)
            val replacement = assertIs<Mesh>(mesh.value).copy(
                source = MeshSource.Procedural(BuiltInMeshIds.CUBE.toString()),
                material = MaterialRef.Inline(color = Color(0.5f, 1f, 1f)),
            )
            val edit = SceneEdit.Component(
                plane.address, mesh.key, before, SceneComponentData.encode(replacement, enabled = true),
            )
            assertTrue(document.editScene(edit))
            assertTrue(document.history.undo())
            assertEquals(before, plane.editComponentData(mesh.key, syncOnly = true))
            assertTrue(document.history.redo())

            HollowIdeVfxDocument(document.encode()).use { reopened ->
                assertNull(reopened.error)
                val target = assertNotNull(reopened.node("plane"))
                assertEquals(plane.address, target.address)
                assertEquals(replacement, target.component(mesh.key))
                assertEquals(VfxProperty.POSITION, target.components.values.filterIsInstance<VfxCurves>().single().tracks.single().property)
                assertEquals(target.address, reopened.root.scene.resolve(target.address)?.address)
                val instance = VfxInstance(reopened.root, "native", VfxEnvironment.EMPTY)
                instance.update(0.2f)
                val draws = VfxDrawList()
                instance.collect(draws, Matrix4f())
                assertEquals(BuiltInMeshIds.CUBE, draws.meshes.single().geometry.id)
            }
        }
    }

    @Test
    fun `the same effect plays on a tracked plain node and on an imported bone`() {
        val prefab = VfxBranch.read(legacy())
        ClientSceneContext.registerSystem(VfxComponent::class, ::SceneVfx).use {
            val context = ClientSceneContext()
            Scene(context).use { scene ->
                val root = scene.create("world")
                val bone = root.importChild("bone")
                val plain = root.create("plain")
                prefab.applyTo(plain)
                val insertion = prefab.insertion(bone, "effect")
                assertTrue(insertion.applyTo(root, syncOnly = true))
                val address = SceneAddress(insertion.id)
                assertNotNull(scene.resolve(address))
                assertTrue(insertion.inverse().applyTo(root, syncOnly = true))
                assertNull(scene.resolve(address))
                assertTrue(insertion.applyTo(root, syncOnly = true))
                val placed = assertNotNull(scene.resolve(address))
                val system = assertNotNull(context.vfx)
                system.updatePreview(0.25f, null)
                val frame = RenderFrame(isPreview = true)
                context.collect(frame, Matrix4f())
                val draws = frame.vfxOrNull()!!.bindings
                assertEquals(2, draws.size)
                assertTrue(draws.all { it.instance.particleCount > 0 })
                assertTrue(draws.all { it.instance.node("plane")?.sceneObject?.parent != null })

                val replicaContext = ClientSceneContext()
                Scene(replicaContext).use { replicaScene ->
                    val replica = replicaScene.create("world", assertNotNull(root.createdId))
                    replica.importChild("bone")
                    SceneTreeData.apply(replica, SceneTreeData.writeNode(root, syncOnly = true), syncOnly = true)
                    val actual = assertNotNull(replicaScene.resolve(placed.address))
                    assertEquals(VfxBranch.project(placed), VfxBranch.project(actual))
                }
            }
        }
    }

    @Test
    fun `property tracks bind to the component and removed geometry is not recreated by playback`() {
        val prefab = VfxBranch.read(legacy())
        VfxBranch.inspect(prefab) { root ->
            val emitter = root.children.single()
            val emitterBinding = emitter.components.entries.single { it.value is VfxEmitterSpec }.key
            val curve = emitter.components.values.filterIsInstance<VfxCurves>().single().tracks.single()
            assertEquals(VfxProperty.RATE, curve.property)
            assertEquals(emitterBinding, curve.binding)

            val instance = VfxInstance(root, "native", VfxEnvironment.EMPTY)
            val plane = checkNotNull(instance.node("plane")).sceneObject
            val matrix = plane.worldTransform
            repeat(20) {
                instance.update(0.05f)
                assertEquals(2, instance.allNodes.size)
                assertTrue(matrix === plane.worldTransform)
            }

            emitter.setComponentEnabled(emitterBinding, false)
            assertFalse(instance.adoptScenePlacement(root))
            val suspended = VfxInstance(root, "native", VfxEnvironment.EMPTY)
            assertTrue(suspended.emitters.isEmpty())
            suspended.update(0.2f)
            val drawList = VfxDrawList()
            suspended.collect(drawList, Matrix4f())
            assertTrue(drawList.quads.isEmpty())
            emitter.setComponentEnabled(emitterBinding, true)

            val authorPlane = emitter.children.single()
            authorPlane.detach(assertNotNull(VfxBranch.meshBinding(authorPlane)))
            VfxBranch.replace(root, VfxBranch.project(root))
            assertNull(VfxBranch.meshBinding(authorPlane))
            val edited = VfxInstance(root, "native", VfxEnvironment.EMPTY)
            assertNull(edited.node("plane")?.behavior)
        }
    }

    @Test
    fun `VfxBranch reads legacy JSON, SNBT prefab, and legacy binary NBT`() {
        val jsonBytes = legacy()
        val prefab = VfxBranch.read(jsonBytes)
        val expected = VfxBranch.inspect(prefab) { VfxBranch.project(it) }

        val snbtBytes = ByteArrayOutputStream().also { prefab.write(it) }.toByteArray()
        assertFalse(ScenePrefab.isBinaryNbt(snbtBytes))

        val tag = NBTFormat.serialize(ScenePrefab.serializer(), prefab)
        val binaryBytes = ByteArrayOutputStream().also { out ->
            DataOutputStream(out).use { NbtIo.writeUnnamedTag(tag, it) }
        }.toByteArray()
        assertTrue(ScenePrefab.isBinaryNbt(binaryBytes))

        assertEquals(expected, VfxBranch.inspect(VfxBranch.read(snbtBytes)) { VfxBranch.project(it) })
        assertEquals(expected, VfxBranch.inspect(VfxBranch.read(binaryBytes)) { VfxBranch.project(it) })
    }

    @Test
    fun `plain mesh under a VFX clock is not treated as VFX geometry`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            root.attach(VfxComponent(timeline = VfxTimelineSpec()))

            val plain = root.create("prop")
            val plainMesh = plain.attach(Mesh(BuiltInMeshIds.CUBE))
            assertFalse(VfxBranch.drawsMesh(plain, plainMesh))

            val group = root.create("group")
            group.attach(VfxGroupSpec(id = "group"))
            val groupMesh = group.attach(Mesh(BuiltInMeshIds.SPHERE))
            assertFalse(VfxBranch.drawsMesh(group, groupMesh))

            val surface = root.create("surface")
            surface.attach(VfxPlaneSpec(id = "surface"))
            val surfaceMesh = surface.attach(Mesh(BuiltInMeshIds.PLANE))
            assertTrue(VfxBranch.drawsMesh(surface, surfaceMesh))

            val projected = VfxBranch.project(root)
            assertIs<VfxGroupSpec>(projected.node(plain.createdId.toString()))
            assertIs<VfxGroupSpec>(projected.node("group"))
            assertIs<VfxPlaneSpec>(projected.node("surface"))
        }
    }

    @Test
    fun `VfxInstance close is idempotent and SceneVfx pauses on suspend and closes on remove`() {
        val prefab = VfxBranch.read(legacy())
        VfxBranch.inspect(prefab) { root ->
            val instance = VfxInstance(root, "native", VfxEnvironment.EMPTY)
            val simScene = assertNotNull(instance.node("plane")?.sceneObject?.scene)
            assertFalse(simScene.isClosed)
            instance.close()
            assertTrue(simScene.isClosed)
            instance.close()
            assertTrue(simScene.isClosed)
        }

        ClientSceneContext.registerSystem(VfxComponent::class, ::SceneVfx).use {
            val context = ClientSceneContext()
            Scene(context).use { scene ->
                val plain = scene.create("plain")
                prefab.applyTo(plain)
                val system = assertNotNull(context.vfx)
                system.updatePreview(0.25f, null)
                val initialFrame = RenderFrame(isPreview = true)
                context.collect(initialFrame, Matrix4f())
                val instance = initialFrame.vfxOrNull()!!.bindings.single().instance
                val simScene = assertNotNull(instance.node("plane")?.sceneObject?.scene)
                assertFalse(simScene.isClosed)

                plain.setEnabled(false)
                assertFalse(simScene.isClosed)
                val suspendedFrame = RenderFrame(isPreview = true)
                context.collect(suspendedFrame, Matrix4f())
                assertTrue(suspendedFrame.vfxOrNull()?.bindings.orEmpty().isEmpty())

                plain.setEnabled(true)
                val resumedFrame = RenderFrame(isPreview = true)
                context.collect(resumedFrame, Matrix4f())
                assertTrue(resumedFrame.vfxOrNull()!!.bindings.single().instance === instance)
                assertFalse(simScene.isClosed)

                plain.remove()
                assertTrue(simScene.isClosed)
            }
        }
    }

    @Test
    fun `Vfx document modified state tracks edits across undo, redo, and markSaved`() {
        HollowIdeVfxDocument(legacy()).use { document ->
            assertFalse(document.isModified)
            document.edit { it.copy(timeline = it.timeline.copy(duration = 8f)) }
            assertTrue(document.isModified)
            assertTrue(document.history.undo())
            assertFalse(document.isModified)
            assertTrue(document.history.redo())
            assertTrue(document.isModified)
            document.markSaved()
            assertFalse(document.isModified)
        }
    }

    private fun legacy(): ByteArray {
        val emitter = VfxEmitterSpec(
            id = "emitter",
            emission = VfxEmission(rate = VfxValue.Const(24f), burst = 4),
            children = listOf(VfxPlaneSpec(id = "plane")),
        )
        val tracks = listOf(
            VfxTrack("plane", VfxProperty.POSITION, listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 2f))))),
            VfxTrack("emitter", VfxProperty.RATE, listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 24f))))),
        )
        return ("\n" + VfxFormat.write(VfxEffect(nodes = listOf(emitter), timeline = VfxTimelineSpec(tracks = tracks)))).encodeToByteArray()
    }

    private fun <S : VfxNodeSpec> nodeDescriptor(type: VfxNodeType<S>) =
        ComponentDescriptor(type.key, type.specClass, type.serializer, syncPolicy = ComponentSyncPolicy.SYNC)
}
