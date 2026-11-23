package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.nbt.NbtIo
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.resources.ResourceManager
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneAssetDrop
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxTimelineSession
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxPreviewState
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.toReadablePath
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.scene.PrefabSource
import ru.hollowhorizon.hollowengine.common.scene.PrefabOp
import ru.hollowhorizon.hollowengine.common.scene.PrefabOpEditor
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.SceneEdit
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefabs
import ru.hollowhorizon.hollowengine.common.scene.SceneTreeData
import ru.hollowhorizon.hollowengine.common.scene.applyTo
import ru.hollowhorizon.hollowengine.common.scene.editComponentData
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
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
    fun `timeline commit retains tracks whose target is unavailable`() {
        HollowIdeVfxDocument(legacy()).use { document ->
            val missing = VfxTrack("missing", VfxProperty.POSITION, listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 9f)))))
            document.edit { it.copy(timeline = it.timeline.copy(tracks = it.timeline.tracks + missing)) }
            val session = VfxTimelineSession(document, VfxPreviewState())
            session.sync()
            session.timeline.workAreaEnd += 1f
            session.commit()
            assertTrue(missing in document.effect.timeline.tracks)
            HollowIdeVfxDocument(document.encode()).use { reopened ->
                assertTrue(missing in reopened.effect.timeline.tracks)
            }
        }
    }

    @Test
    fun `specialized node insertion reorder and removal survive prefab reopening`() {
        HollowIdeVfxDocument(legacy()).use { document ->
            document.edit { it.withChild(null, VfxPlaneSpec(id = "extra", name = "extra")) }
            document.history.breakMerge()
            document.edit { it.withShifted("extra", -1) }
            assertEquals("extra", document.effect.nodes.first().id)
            HollowIdeVfxDocument(document.encode()).use { reopened ->
                assertEquals("extra", reopened.effect.nodes.first().id)
                reopened.edit { it.withoutNode("extra") }
                assertNull(reopened.effect.node("extra"))
                assertTrue(reopened.history.undo())
                assertNotNull(reopened.effect.node("extra"))
                assertTrue(reopened.history.redo())
                assertNull(reopened.effect.node("extra"))
                val emitter = assertNotNull(reopened.effect.node("emitter"))
                reopened.edit { it.withChild(null, VfxEmitterSpec(id = "second", name = emitter.name)) }
                assertEquals(2, reopened.effect.nodes.map { it.name }.distinct().size)
                HollowIdeVfxDocument(reopened.encode()).use { again ->
                    assertNotNull(again.effect.node("second"))
                }
            }
        }
    }

    @Test
    fun `derived effect fields and curve undo preserve base and unresolved operations`() {
        val id = "native_edit:base".rl
        var base = VfxBranch.read(legacy())
        ScenePrefabs.register(object : PrefabSource {
            override val namespace = id.namespace
            override fun list() = listOf(id)
            override fun read(location: ResourceLocation): ScenePrefab? = base.takeIf { location == id }
        })
        try {
            val missing = PrefabOp.SetEnabled(listOf(ScenePathSegment("missing_bone")), false)
            val prefab = ScenePrefab.of(base = id.toString(), ops = listOf(missing))
            val bytes = ByteArrayOutputStream().also(prefab::write).toByteArray()
            var saved: ByteArray
            HollowIdeVfxDocument(bytes).use { document ->
                assertNull(document.error)
                val plane = assertNotNull(document.node("plane"))
                assertNull(plane.createdId)
                val address = plane.address
                document.edit { effect ->
                    effect.withNode(assertNotNull(effect.node("plane")).withCommon(enabled = false))
                }
                assertEquals(address, document.node("plane")?.address)
                assertFalse(assertNotNull(document.node("plane")).enabled)
                assertTrue(missing in document.prefab.ops)
                assertTrue(document.diagnostics.any { it.op == missing })
                val session = VfxTimelineSession(document, VfxPreviewState())
                session.sync()
                val before = document.effect.timeline
                val changed = before.tracks.map { track ->
                    if (track.node == "plane") track.copy(curves = listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 7f)))))
                    else track
                }
                document.history.breakMerge()
                document.edit { it.copy(timeline = before.copy(tracks = changed)) }
                assertEquals(7f, document.effect.timeline.track("plane", VfxProperty.POSITION)?.curves?.single()?.keys?.single()?.value)
                session.sync()
                fun curveValue() = session.timeline.allProperties().first { it.id == "plane|${VfxProperty.POSITION}" }.curves.first().keyframes.single().value
                assertEquals(7f, curveValue())
                assertTrue(document.history.undo())
                assertEquals(before, document.effect.timeline)
                session.sync()
                assertEquals(2f, curveValue())
                assertTrue(document.history.redo())
                session.sync()
                assertEquals(7f, curveValue())
                saved = document.encode()
                assertEquals(id.toString(), ScenePrefab.read(saved.inputStream()).base)
                assertTrue(missing in ScenePrefab.read(saved.inputStream()).ops)
            }
            // A source edit remains visible alongside the local enable and curve overrides.
            base = VfxBranch.import(VfxEffect(nodes = listOf(
                VfxEmitterSpec(id = "emitter", emission = VfxEmission(rate = VfxValue.Const(50f)),
                    children = listOf(VfxPlaneSpec(id = "plane"))),
            )))
            HollowIdeVfxDocument(saved).use { reopened ->
                assertNull(reopened.error)
                assertFalse(assertNotNull(reopened.node("plane")).enabled)
                assertEquals(VfxValue.Const(50f), (reopened.effect.node("emitter") as VfxEmitterSpec).emission.rate)
                assertEquals(7f, reopened.effect.timeline.track("plane", VfxProperty.POSITION)?.curves?.single()?.keys?.single()?.value)
                assertTrue(reopened.diagnostics.any { it.op == missing })
            }
        } finally {
            ScenePrefabs.unregister(id.namespace)
        }
    }

    @Test
    fun `dropping an effect links the source while an explicitly pasted copy stays independent`() {
        val directory = DirectoryManager.HOLLOW_ENGINE.resolve("assets/test/vfx")
        val path = Files.createTempFile(Files.createDirectories(directory), "source_", ".vfx")
        val variant = Files.createTempFile(directory, "variant_", ".vfx")
        val nestedPath = Files.createTempFile(directory, "nested_", ".vfx")
        val nestedId = assertNotNull(SceneAssetDrop.effectReference(nestedPath.toReadablePath()))
        val file = HollowIdeFileDrag(path.toReadablePath())
        val location = assertNotNull(SceneAssetDrop.effectReference(file.path))
        try {
            assertNull(SceneAssetDrop.effectReference("assets/effect.vfx"))
            assertNull(SceneAssetDrop.effectReference("assets//effect.vfx"))
            Files.write(path, legacy())
            Files.write(nestedPath, legacy())

            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("world")
                val edit = assertNotNull(SceneAssetDrop.mountInsertion(file, root))
                assertTrue(edit.applyTo(root, syncOnly = true))
                val linked = assertNotNull(scene.resolve(SceneAddress(edit.id)))
                assertEquals(location.toString(), linked.sceneSource?.location)
                val copied = assertNotNull(SceneAssetDrop.copyInsertion(file, root))
                assertTrue(copied.applyTo(root, syncOnly = true))
                val independent = assertNotNull(scene.resolve(SceneAddress(copied.id)))
                assertNull(independent.sceneSource)
                val nested = ScenePathSegment("nested", 1)
                val emitter = ScenePathSegment(linked.children.single().name, 1)
                val variantPrefab = ScenePrefab.of(base = location.toString(), ops = listOf(
                    PrefabOp.MountPrefab(name = nested.name, prefab = nestedId.toString()),
                    PrefabOp.SetEnabled(listOf(nested, emitter), false),
                ))
                Files.newOutputStream(variant).use(variantPrefab::write)
                val variantEdit = assertNotNull(SceneAssetDrop.copyInsertion(HollowIdeFileDrag(variant.toReadablePath()), root))
                assertTrue(variantEdit.applyTo(root, syncOnly = true))
                val variantCopy = assertNotNull(scene.resolve(SceneAddress(variantEdit.id)))
                assertNull(variantCopy.sceneSource)
                assertFalse(assertNotNull(variantCopy.resolveRelative(listOf(nested, emitter))).enabled)
                val saved = PrefabOpEditor.applySceneEdit(ScenePrefab.empty(), root, variantEdit)
                val bytes = ByteArrayOutputStream().also(saved::write).toByteArray()
                val reopened = scene.create("reopened")
                ScenePrefab.read(bytes.inputStream()).applyTo(reopened)
                assertFalse(assertNotNull(reopened.children.single().resolveRelative(listOf(nested, emitter))).enabled)
                val instance = VfxInstance(linked, "linked", VfxEnvironment.EMPTY)
                assertTrue(instance.adoptScenePlacement(linked))
                val local = linked.create("local")
                val updated = VfxBranch.import(VfxEffect(nodes = listOf(VfxPlaneSpec(id = "replacement", name = "updated"))))
                Files.newOutputStream(path).use(updated::write)
                ScenePrefabs.reloadEffect(location, LogicalSide.CLIENT, ResourceManager.Empty.INSTANCE)
                assertTrue(linked.children.any { it.name == "updated" })
                assertTrue(local in linked.children)
                assertFalse(independent.children.any { it.name == "updated" })
                assertNotNull(VfxBranch.project(independent).node("emitter"))
                assertNotNull(VfxBranch.project(variantCopy).node("emitter"))
                instance.close()
            }
        } finally {
            Files.deleteIfExists(nestedPath)
            ScenePrefabs.reloadEffect(nestedId, LogicalSide.CLIENT, ResourceManager.Empty.INSTANCE)
            Files.deleteIfExists(variant)
            Files.deleteIfExists(path)
            ScenePrefabs.reloadEffect(location, LogicalSide.CLIENT, ResourceManager.Empty.INSTANCE)
        }
    }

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
