package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.NbtIo
import net.minecraft.network.chat.Component
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.packs.PackLocationInfo
import net.minecraft.server.packs.PackType
import net.minecraft.server.packs.PathPackResources
import net.minecraft.server.packs.repository.PackSource
import net.minecraft.server.packs.resources.MultiPackResourceManager
import net.minecraft.server.packs.resources.ResourceManager
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneAssetDrop
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxPreviewState
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxTimelineSession
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.toReadablePath
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.util.*
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.test.*

class VfxNativeAuthoringTest {
    private val registeredHandles = ArrayList<ExtensionHandle>()

    @BeforeTest
    fun register() {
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
    fun unregister() {
        registeredHandles.forEach(ExtensionHandle::close)
        registeredHandles.clear()
    }

    @Test
    fun `timeline commit retains tracks whose target is unavailable`() {
        HollowIdeVfxDocument(legacy()).use { document ->
            val missing =
                VfxTrack("missing", VfxProperty.POSITION, listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 9f)))))
            document.editTimeline { it.copy(tracks = it.tracks + missing) }
            val session = VfxTimelineSession(document, VfxPreviewState())
            session.sync()
            session.timeline.workAreaEnd += 1f
            session.commit()
            assertTrue(missing in document.timelineSpec().tracks)
            HollowIdeVfxDocument(document.encode()).use { reopened ->
                assertTrue(missing in reopened.timelineSpec().tracks)
            }
        }
    }

    @Test
    fun `specialized node insertion reorder and removal survive prefab reopening`() {
        HollowIdeVfxDocument(legacy()).use { document ->
            val extra = assertNotNull(document.addChildNode(parent = null, spec = VfxPlaneSpec(), name = "extra"))
            document.history.breakMerge()
            assertTrue(document.shiftNode(extra, -1))
            assertEquals("extra", VfxBranch.children(document.root).first().name)
            HollowIdeVfxDocument(document.encode()).use { reopened ->
                assertEquals("extra", VfxBranch.children(reopened.root).first().name)
                val reopenedExtra = assertNotNull(reopened.root.findNamed("extra")).address
                assertTrue(reopened.removeNode(reopenedExtra))
                assertNull(reopened.root.findNamed("extra"))
                assertTrue(reopened.history.undo())
                assertNotNull(reopened.root.findNamed("extra"))
                assertTrue(reopened.history.redo())
                assertNull(reopened.root.findNamed("extra"))
                val emitter = assertNotNull(reopened.root.findNamed("emitter"))
                val second =
                    assertNotNull(reopened.addChildNode(parent = null, spec = VfxEmitterSpec(), name = emitter.name))
                val names = VfxBranch.children(reopened.root).map { it.name }
                assertEquals(names.size, names.distinct().size)
                HollowIdeVfxDocument(reopened.encode()).use { again ->
                    assertNotNull(again.node(second))
                }
            }
        }
    }

    @Test
    fun `derived effect fields and curve undo preserve base and unresolved operations`() {
        val prefabId = "native_edit:base".rl
        var base = VfxBranch.read(legacy())
        ScenePrefabs.register(object : PrefabSource {
            override val namespace = prefabId.namespace
            override fun list() = listOf(prefabId)
            override fun read(id: ResourceLocation): ScenePrefab? = base.takeIf { id == prefabId }
        })
        try {
            val missing = PrefabOp.SetEnabled(listOf(ScenePathSegment("missing_bone")), false)
            val prefab = ScenePrefab.of(base = prefabId.toString(), ops = listOf(missing))
            val bytes = ByteArrayOutputStream().also(prefab::write).toByteArray()
            var saved: ByteArray
            HollowIdeVfxDocument(bytes).use { document ->
                assertNull(document.error)
                val plane = assertNotNull(document.root.findNamed("plane"))
                assertNull(plane.createdId)
                val address = plane.address
                assertTrue(document.setNodeEnabled(address, false))
                assertEquals(address, document.root.findNamed("plane")?.address)
                assertFalse(assertNotNull(document.root.findNamed("plane")).enabled)
                assertTrue(missing in document.prefab.ops)
                assertTrue(document.diagnostics.any { it.op == missing })

                val session = VfxTimelineSession(document, VfxPreviewState())
                document.onNodeEdit = session::recordNodeEdit
                session.sync()
                fun curveValue() = session.timeline.allProperties()
                    .first { it.id == "${address.keyString()}|${VfxProperty.POSITION}" }.curves.first().keyframes.single().value
                assertEquals(2f, curveValue())
                document.history.breakMerge()
                session.timeline.isRecording = true
                document.editNodePose(address, VfxTransform(position = Vec3f(7f, 0f, 0f)))
                val updatedCurves = VfxBranch.curves(plane)
                assertEquals(
                    7f,
                    updatedCurves.first { it.property == VfxProperty.POSITION }.curves.single().keys.single().value,
                )
                session.sync()
                assertEquals(7f, curveValue())
                assertTrue(document.history.undo())
                assertEquals(
                    2f,
                    VfxBranch.curves(assertNotNull(document.root.findNamed("plane")))
                        .first { it.property == VfxProperty.POSITION }.curves.single().keys.single().value,
                )
                session.sync()
                assertEquals(2f, curveValue())
                assertTrue(document.history.redo())
                session.sync()
                assertEquals(7f, curveValue())
                saved = document.encode()
                assertEquals(prefabId.toString(), ScenePrefab.read(saved.inputStream()).base)
                assertTrue(missing in ScenePrefab.read(saved.inputStream()).ops)
            }

            // A source edit remains visible alongside the local enable and curve overrides.
            base = captureVfxPrefab { root ->
                val emitter = root.create("emitter")
                emitter.attach(
                    VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(50f))),
                    id = VfxBranch.settingsId,
                )
                val plane = emitter.create("plane")
                val spec = VfxPlaneSpec()
                plane.attach(spec, id = VfxBranch.settingsId)
                VfxBranch.mesh(spec)?.let { plane.attach(it, id = VfxBranch.meshId) }
            }
            HollowIdeVfxDocument(saved).use { reopened ->
                assertNull(reopened.error)
                val plane = assertNotNull(reopened.root.findNamed("plane"))
                assertFalse(plane.enabled)
                val emitterSpec = VfxBranch.settings(assertNotNull(reopened.root.findNamed("emitter"))) as VfxEmitterSpec
                assertEquals(VfxValue.Const(50f), emitterSpec.emission.rate)
                assertEquals(
                    7f,
                    VfxBranch.curves(plane)
                        .first { it.property == VfxProperty.POSITION }.curves.single().keys.single().value,
                )
                assertTrue(reopened.diagnostics.any { it.op == missing })
            }
        } finally {
            ScenePrefabs.unregister(prefabId.namespace)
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
                val variantPrefab = ScenePrefab.of(
                    base = location.toString(), ops = listOf(
                        PrefabOp.MountPrefab(name = nested.name, prefab = nestedId.toString()),
                        PrefabOp.SetEnabled(listOf(nested, emitter), false),
                    )
                )
                Files.newOutputStream(variant).use(variantPrefab::write)
                val variantEdit =
                    assertNotNull(SceneAssetDrop.copyInsertion(HollowIdeFileDrag(variant.toReadablePath()), root))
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
                val updated = captureVfxPrefab { updateRoot ->
                    val node = updateRoot.create("updated")
                    val spec = VfxPlaneSpec()
                    node.attach(spec, id = VfxBranch.settingsId)
                    VfxBranch.mesh(spec)?.let { node.attach(it, id = VfxBranch.meshId) }
                }
                Files.newOutputStream(path).use(updated::write)
                ScenePrefabs.reloadEffect(location, LogicalSide.CLIENT, ResourceManager.Empty.INSTANCE)
                assertTrue(linked.children.any { it.name == "updated" })
                assertTrue(local in linked.children)
                assertFalse(independent.children.any { it.name == "updated" })
                assertNotNull(independent.findNamed("emitter"))
                assertNotNull(variantCopy.findNamed("emitter"))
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
            val plane = assertNotNull(document.root.findNamed("plane"))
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
                val target = assertNotNull(reopened.root.findNamed("plane"))
                assertEquals(plane.address, target.address)
                assertEquals(replacement, target.component(mesh.key))
                assertEquals(
                    VfxProperty.POSITION,
                    target.components.values.filterIsInstance<VfxCurves>().single().tracks.single().property
                )
                assertEquals(target.address, reopened.root.scene.resolve(target.address)?.address)
                VfxInstance(reopened.root, "native", VfxEnvironment.EMPTY).use { instance ->
                    instance.update(0.2f)
                    val draws = VfxDrawList()
                    instance.collect(draws, Matrix4f())
                    assertEquals(BuiltInMeshIds.CUBE, draws.meshes.single().geometry.id)
                }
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
                assertTrue(draws.all { binding ->
                    binding.instance.allNodes.any { it.sceneObject.name == "plane" && it.sceneObject.parent != null }
                })

                val replicaContext = ClientSceneContext()
                Scene(replicaContext).use { replicaScene ->
                    val replica = replicaScene.create("world", assertNotNull(root.createdId))
                    replica.importChild("bone")
                    SceneTreeData.apply(replica, SceneTreeData.writeNode(root, syncOnly = true), syncOnly = true)
                    val actual = assertNotNull(replicaScene.resolve(placed.address))
                    assertEquals(VfxBranch.clock(placed), VfxBranch.clock(actual))
                    assertEquals(
                        VfxBranch.surfaceSpec(assertNotNull(placed.findNamed("plane"))),
                        VfxBranch.surfaceSpec(assertNotNull(actual.findNamed("plane"))),
                    )
                    assertEquals(
                        VfxBranch.surfaceSpec(assertNotNull(placed.findNamed("emitter"))),
                        VfxBranch.surfaceSpec(assertNotNull(actual.findNamed("emitter"))),
                    )
                }
            }
        }
    }

    @Test
    fun `property tracks bind to the component and removed geometry is not recreated by playback`() {
        val prefab = VfxBranch.read(legacy())
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
            prefab.applyTo(root)
            val emitter = root.children.single()
            val emitterBinding = emitter.components.entries.single { it.value is VfxEmitterSpec }.key
            val curve = emitter.components.values.filterIsInstance<VfxCurves>().single().tracks.single()
            assertEquals(VfxProperty.RATE, curve.property)
            assertEquals(emitterBinding, curve.binding)

            val instance = VfxInstance(root, "native", VfxEnvironment.EMPTY)
            val plane = checkNotNull(root.findNamed("plane"))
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
            suspended.close()
            instance.close()

            emitter.setComponentEnabled(emitterBinding, true)

            val authorPlane = emitter.children.single()
            authorPlane.detach(assertNotNull(VfxBranch.meshBinding(authorPlane)))
            assertNull(VfxBranch.meshBinding(authorPlane))
            VfxInstance(root, "native", VfxEnvironment.EMPTY).use { edited ->
                assertNull(edited.node(authorPlane.address)?.behavior)
            }
        }
    }

    @Test
    fun `VfxBranch reads legacy JSON, SNBT prefab, and legacy binary NBT`() {
        val jsonBytes = legacy()
        val prefab = VfxBranch.read(jsonBytes)
        fun snapshot(source: ScenePrefab): List<Any?> = Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("effect")
            source.applyTo(root)
            fun describe(node: SceneObject): List<Any?> = listOf(
                node.name,
                node.enabled,
                VfxBranch.nodeTransform(node),
                VfxBranch.surfaceSpec(node),
                VfxBranch.curves(node),
                VfxBranch.children(node).map(::describe),
            )
            listOf(VfxBranch.clock(root), VfxBranch.children(root).map(::describe))
        }
        val expected = snapshot(prefab)

        val snbtBytes = ByteArrayOutputStream().also { prefab.write(it) }.toByteArray()
        assertFalse(ScenePrefab.isBinaryNbt(snbtBytes))

        val tag = NBTFormat.serialize(ScenePrefab.serializer(), prefab)
        val binaryBytes = ByteArrayOutputStream().also { out ->
            DataOutputStream(out).use { NbtIo.writeUnnamedTag(tag, it) }
        }.toByteArray()
        assertTrue(ScenePrefab.isBinaryNbt(binaryBytes))

        assertEquals(expected, snapshot(VfxBranch.read(snbtBytes)))
        assertEquals(expected, snapshot(VfxBranch.read(binaryBytes)))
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
            val groupMesh = group.attach(Mesh(BuiltInMeshIds.SPHERE))
            assertFalse(VfxBranch.drawsMesh(group, groupMesh))

            val surface = root.create("surface")
            surface.attach(VfxPlaneSpec())
            val surfaceMesh = surface.attach(Mesh(BuiltInMeshIds.PLANE))
            assertTrue(VfxBranch.drawsMesh(surface, surfaceMesh))

            assertNull(VfxBranch.settings(plain))
            assertNull(VfxBranch.settings(group))
            assertIs<VfxPlaneSpec>(VfxBranch.surfaceSpec(surface))
        }
    }

    @Test
    fun `VfxInstance close is idempotent and SceneVfx pauses on suspend and closes on remove`() {
        val prefab = VfxBranch.read(legacy())
        VfxInstance.fromPrefab(prefab, "native", VfxEnvironment.EMPTY).use { standalone ->
            val planeObj = assertNotNull(standalone.sceneRoot.findNamed("plane"))
            val ownedScene = assertNotNull(standalone.node(planeObj.address)?.sceneObject?.scene)
            assertFalse(standalone.isClosed)
            assertFalse(ownedScene.isClosed)
            standalone.close()
            assertTrue(standalone.isClosed)
            assertTrue(ownedScene.isClosed)
            standalone.close()
            assertTrue(ownedScene.isClosed)
        }

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
            prefab.applyTo(root)
            val planeObj = assertNotNull(root.findNamed("plane"))
            val instance = VfxInstance(root, "native", VfxEnvironment.EMPTY)
            assertTrue(instance.node(planeObj.address)?.sceneObject === root.children.single().children.single())
            assertFalse(instance.isClosed)
            assertFalse(root.scene.isClosed)
            instance.close()
            assertTrue(instance.isClosed)
            assertFalse(root.scene.isClosed)
            instance.close()
            assertTrue(instance.isClosed)
        }

        ClientSceneContext.registerSystem(VfxComponent::class, ::SceneVfx).use {
            val context = ClientSceneContext()
            Scene(context).use { scene ->
                val plain = scene.create("plain")
                prefab.applyTo(plain)
                val planeObj = assertNotNull(plain.findNamed("plane"))
                val system = assertNotNull(context.vfx)
                system.updatePreview(0.25f, null)
                val initialFrame = RenderFrame(isPreview = true)
                context.collect(initialFrame, Matrix4f())
                val instance = initialFrame.vfxOrNull()!!.bindings.single().instance
                assertTrue(instance.node(planeObj.address)?.sceneObject === plain.children.single().children.single())
                assertFalse(instance.isClosed)
                assertFalse(scene.isClosed)

                plain.setEnabled(false)
                assertFalse(instance.isClosed)
                val suspendedFrame = RenderFrame(isPreview = true)
                context.collect(suspendedFrame, Matrix4f())
                assertTrue(suspendedFrame.vfxOrNull()?.bindings.orEmpty().isEmpty())

                plain.setEnabled(true)
                val resumedFrame = RenderFrame(isPreview = true)
                context.collect(resumedFrame, Matrix4f())
                assertTrue(resumedFrame.vfxOrNull()!!.bindings.single().instance === instance)
                assertFalse(instance.isClosed)

                plain.remove()
                assertTrue(instance.isClosed)
                assertFalse(scene.isClosed)
            }
        }
    }

    @Test
    fun `Vfx document modified state tracks edits across undo, redo, and markSaved`() {
        HollowIdeVfxDocument(legacy()).use { document ->
            assertFalse(document.isModified)
            document.editTimeline { it.copy(duration = 8f) }
            assertTrue(document.isModified)
            assertTrue(document.history.undo())
            assertFalse(document.isModified)
            assertTrue(document.history.redo())
            assertTrue(document.isModified)
            document.markSaved()
            assertFalse(document.isModified)
        }
    }

    @Test
    fun `vfx assets stay excluded from prefab catalog across resource packs, addon jars, and effect reloads`() {
        val packDir = Files.createTempDirectory("vfx-catalog-pack")
        val jarPath = Files.createTempFile("vfx-catalog-addon", ".jar")
        val addonNamespace = "vfx_addon_catalog"
        val packNamespace = "vfx_pack_catalog"
        try {
            packDir.resolve("assets/$packNamespace/prefabs").createDirectories().resolve("prop.prefab").writeText("")
            packDir.resolve("assets/$packNamespace/vfx").createDirectories().resolve("spark.vfx").writeBytes(legacy())

            ZipOutputStream(Files.newOutputStream(jarPath)).use { zip ->
                zip.putNextEntry(ZipEntry("prefabs/hero.prefab"))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("assets/$addonNamespace/vfx/flare.vfx"))
                zip.write(legacy())
                zip.closeEntry()
            }

            ScenePrefabs.register(AddonPrefabSource(addonNamespace, jarPath.toFile()))
            val pack = PathPackResources(
                PackLocationInfo("vfx-catalog-test", Component.literal("Test"), PackSource.DEFAULT, Optional.empty()),
                packDir,
            )
            MultiPackResourceManager(PackType.CLIENT_RESOURCES, listOf(pack)).use { manager ->
                ScenePrefabs.reloadResourcePrefabs(LogicalSide.CLIENT, manager)
                val catalog = ScenePrefabs.list()
                assertTrue("$packNamespace:prop".rl in catalog)
                assertTrue("$addonNamespace:hero".rl in catalog)
                assertFalse("$packNamespace:vfx/spark.vfx".rl in catalog)
                assertFalse("$addonNamespace:vfx/flare.vfx".rl in catalog)

                val sparkId = "$packNamespace:vfx/spark.vfx".rl
                val flareId = "$addonNamespace:vfx/flare.vfx".rl
                assertTrue(sparkId in ScenePrefabs.clientEffects())
                assertNotNull(ScenePrefabs.get(sparkId, LogicalSide.CLIENT))
                assertNotNull(ScenePrefabs.get(flareId, LogicalSide.CLIENT))

                ScenePrefabs.reloadEffect(sparkId, LogicalSide.CLIENT, manager)
                assertFalse(sparkId in ScenePrefabs.list())
            }
        } finally {
            ScenePrefabs.unregister(addonNamespace)
            ScenePrefabs.clearResourcePrefabs()
            VfxAssets.onAssetsReloaded()
            jarPath.toFile().delete()
            packDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `reloadEffect prefers saved local sandbox file and reloads matching VfxScene and SceneVfx playbacks`() {
        val packDir = Files.createTempDirectory("vfx-hot-reload-pack")
        val ns = "test_vfx_hot"
        val hotId = "$ns:vfx/hot.vfx".rl
        val derivedId = "$ns:vfx/derived.vfx".rl
        val otherId = "$ns:vfx/other.vfx".rl
        val sandboxHot = DirectoryManager.HOLLOW_ENGINE.resolve("assets/$ns/vfx/hot.vfx")
        val sandboxDerived = DirectoryManager.HOLLOW_ENGINE.resolve("assets/$ns/vfx/derived.vfx")

        fun bytesFor(rate: Float): ByteArray {
            val prefab = captureVfxPrefab { root ->
                val emitter = root.create("emitter")
                emitter.attach(
                    VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(rate))),
                    id = VfxBranch.settingsId,
                )
                val plane = emitter.create("plane")
                val spec = VfxPlaneSpec()
                plane.attach(spec, id = VfxBranch.settingsId)
                VfxBranch.mesh(spec)?.let { plane.attach(it, id = VfxBranch.meshId) }
            }
            return ByteArrayOutputStream().also(prefab::write).toByteArray()
        }

        val unregister = ClientSceneContext.registerSystem(VfxComponent::class, ::SceneVfx)
        val context = ClientSceneContext()
        val scene = Scene(context)
        val vfxScene = VfxScene(VfxEnvironment.EMPTY)
        try {
            packDir.resolve("assets/$ns/vfx").createDirectories().apply {
                resolve("hot.vfx").writeBytes(bytesFor(12f))
                resolve("other.vfx").writeBytes(bytesFor(5f))
            }
            Files.createDirectories(sandboxDerived.parent)
            Files.newOutputStream(sandboxDerived).use(ScenePrefab.of(base = hotId.toString())::write)

            val pack = PathPackResources(
                PackLocationInfo("vfx-hot-test", Component.literal("Hot"), PackSource.DEFAULT, Optional.empty()),
                packDir,
            )
            MultiPackResourceManager(PackType.CLIENT_RESOURCES, listOf(pack)).use { manager ->
                ScenePrefabs.reloadResourcePrefabs(LogicalSide.CLIENT, manager)

                val hotPlayback = assertNotNull(vfxScene.play(1, hotId.toString(), Vec3.ZERO, null, CompoundTag()))
                val derivedPlayback =
                    assertNotNull(vfxScene.play(2, derivedId.toString(), Vec3.ZERO, null, CompoundTag()))
                val otherPlayback = assertNotNull(vfxScene.play(3, otherId.toString(), Vec3.ZERO, null, CompoundTag()))
                val initialHotInstance = hotPlayback.instance
                val initialDerivedInstance = derivedPlayback.instance
                val initialOtherInstance = otherPlayback.instance

                val owner = scene.create("emitter_holder")
                owner.setSceneSource(SceneSource(hotId.toString()))
                val system = assertNotNull(context.vfx)
                system.updatePreview(0.1f, null)
                val beforeFrame = RenderFrame(isPreview = true)
                context.collect(beforeFrame, Matrix4f())
                val initialBoundInstance = beforeFrame.vfxOrNull()!!.bindings.single().instance
                VfxInstance.fromPrefab(assertNotNull(VfxAssets.prefab(hotId)), hotId.toString()).use { loaded ->
                    val emitter = assertNotNull(loaded.allNodes.firstOrNull { it.sceneObject.name == "emitter" })
                    assertEquals(VfxValue.Const(12f), assertIs<VfxEmitterSpec>(emitter.spec).emission.rate)
                }

                // Modify only the local sandbox file while ResourceManager still serves rate = 12f.
                Files.createDirectories(sandboxHot.parent)
                Files.write(sandboxHot, bytesFor(77f))
                ScenePrefabs.reloadEffect(hotId, LogicalSide.CLIENT, manager)
                vfxScene.reloadEffect(hotId)

                VfxInstance.fromPrefab(assertNotNull(VfxAssets.prefab(hotId)), hotId.toString()).use { reloaded ->
                    val emitter = assertNotNull(reloaded.allNodes.firstOrNull { it.sceneObject.name == "emitter" })
                    assertEquals(VfxValue.Const(77f), assertIs<VfxEmitterSpec>(emitter.spec).emission.rate)
                }
                assertFalse(hotPlayback.instance === initialHotInstance)
                assertFalse(derivedPlayback.instance === initialDerivedInstance)
                assertTrue(otherPlayback.instance === initialOtherInstance)
                assertEquals(
                    VfxValue.Const(77f),
                    assertIs<VfxEmitterSpec>(
                        hotPlayback.instance.allNodes.first { it.sceneObject.name == "emitter" }.spec,
                    ).emission.rate,
                )

                system.updatePreview(0.1f, null)
                val afterFrame = RenderFrame(isPreview = true)
                context.collect(afterFrame, Matrix4f())
                val updatedBoundInstance = afterFrame.vfxOrNull()!!.bindings.single().instance
                assertFalse(updatedBoundInstance === initialBoundInstance)
                assertEquals(
                    VfxValue.Const(77f),
                    assertIs<VfxEmitterSpec>(
                        updatedBoundInstance.allNodes.first { it.sceneObject.name == "emitter" }.spec,
                    ).emission.rate,
                )
            }
        } finally {
            vfxScene.clear()
            scene.close()
            unregister.close()
            Files.deleteIfExists(sandboxHot)
            Files.deleteIfExists(sandboxDerived)
            DirectoryManager.HOLLOW_ENGINE.resolve("assets/$ns").toFile().deleteRecursively()
            ScenePrefabs.clearResourcePrefabs()
            VfxAssets.onAssetsReloaded()
            packDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `Vfx document handles colliding renames, colliding move_out, and prunes empty VfxCurves`() {
        val prefab = captureVfxPrefab { root ->
            val emitterA = root.create("A")
            emitterA.attach(VfxEmitterSpec(), id = VfxBranch.settingsId)
            val childP = emitterA.create("shared")
            val planeSpec = VfxPlaneSpec()
            childP.attach(planeSpec, id = VfxBranch.settingsId)
            VfxBranch.mesh(planeSpec)?.let { childP.attach(it, id = VfxBranch.meshId) }

            val emitterB = root.create("shared")
            val emitterBSettings = UUID.randomUUID()
            emitterB.attach(VfxEmitterSpec(), id = emitterBSettings)
            emitterB.attach(
                VfxCurves(
                    listOf(
                        VfxNodeCurve(
                            VfxProperty.RATE,
                            listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 5f)))),
                            binding = emitterBSettings,
                        ),
                    ),
                ),
                id = VfxBranch.curvesId,
            )
        }
        val bytes = ByteArrayOutputStream().also(prefab::write).toByteArray()
        HollowIdeVfxDocument(bytes).use { document ->
            val emitterBAddress = assertNotNull(document.root.children.firstOrNull { it.name == "shared" }).address
            assertFalse(document.renameNode(emitterBAddress, "A"))
            assertEquals("shared", assertNotNull(document.node(emitterBAddress)).name)

            val childP = assertNotNull(document.root.findNamed("A")?.findNamed("shared"))
            val childAddress = childP.address
            assertTrue(document.moveNode(childAddress, null, 0))
            assertTrue(document.node(childAddress)?.parent === document.root)
            val moved = assertNotNull(document.node(childAddress))
            assertEquals("shared (2)", moved.name)
            val allNodes = collectTreeNodes(document.root)
            assertEquals(allNodes.size, allNodes.map { it.name }.distinct().size)

            val emitterNode = assertNotNull(document.node(emitterBAddress))
            document.editNodeCurves(emitterBAddress, VfxBranch.settingsBinding(emitterNode), emptyList())
            assertTrue(emitterNode.components.values.none { it is VfxCurves })
            assertTrue(document.prefab.ops.none {
                it is PrefabOp.SetComponent && it.id !in emitterNode.components && it.component.toString()
                    .contains("VfxCurves")
            })

            HollowIdeVfxDocument(document.encode()).use { reopened ->
                assertTrue(assertNotNull(reopened.node(emitterBAddress)).components.values.none { it is VfxCurves })
                assertEquals("shared (2)", assertNotNull(reopened.node(childAddress)).name)
            }
        }
    }

    @Test
    fun `resolveRelative stays read-only and ScenePrefab applyOps attempts pending mount once`() {
        val modelId = "test_pending_once:models/hero.glb".rl
        var pendingCalls = 0
        ModelPrefabImporter.setProvider(
            LogicalSide.CLIENT,
            object : ModelAssetProvider {
                override fun resolve(location: ResourceLocation): AssetModel? = null
                override fun isPending(location: ResourceLocation): Boolean {
                    if (location == modelId) pendingCalls++
                    return location == modelId
                }
            },
        ).use {
            val prefab = ScenePrefab.of(
                base = modelId.toString(),
                ops = listOf(
                    PrefabOp.SetEnabled(listOf(ScenePathSegment("BoneA")), false),
                    PrefabOp.SetEnabled(listOf(ScenePathSegment("BoneB")), false),
                    PrefabOp.SetEnabled(listOf(ScenePathSegment("BoneC")), false),
                ),
            )
            Scene(SceneContext.CLIENT_DATA).use { scene ->
                val owner = scene.create("holder")
                prefab.applyTo(owner)
                assertEquals(1, pendingCalls)

                assertNull(owner.resolveRelative(listOf(ScenePathSegment("BoneA"))))
                assertEquals(1, pendingCalls)
            }
        }
    }

    @Test
    fun `native VFX on an animated bone runs on owning branch without mutating scene transforms or node count`() {
        val prefab = captureVfxPrefab { root ->
            val group = root.create("group")
            val emitter = group.create("emitter")
            emitter.attach(
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.Const(40f), burst = 4),
                    spawn = VfxSpawn(lifetime = VfxValue.Const(2f), speed = VfxValue.ZERO),
                ),
                id = VfxBranch.settingsId,
            )
            val marker = group.create("marker")
            val spec = VfxPlaneSpec()
            marker.attach(spec, id = VfxBranch.settingsId)
            VfxBranch.mesh(spec)?.let { marker.attach(it, id = VfxBranch.meshId) }
            marker.attach(
                VfxCurves(
                    listOf(
                        VfxNodeCurve(
                            VfxProperty.POSITION,
                            listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 2f)))),
                        ),
                    ),
                ),
                id = VfxBranch.curvesId,
            )
        }
        ClientSceneContext.registerSystem(VfxComponent::class, ::SceneVfx).use {
            val context = ClientSceneContext()
            Scene(context).use { scene ->
                val actor = scene.create("actor")
                val bone = actor.importChild("bone")
                bone.setModelSource(NodeDefinition(0, "bone", mutableListOf(), TrsTransformF()))
                bone.localTransform.translation.set(10f, 0f, 0f)
                bone.localTransform.markDirty()
                val holder = bone.create("fx")
                prefab.applyTo(holder)

                val group = holder.children.single()
                val marker = group.children.last()
                val initialChildrenCount = group.children.size
                val revisionBefore = scene.revision
                val system = assertNotNull(context.vfx)

                system.updatePreview(0.2f, null)
                val frame1 = RenderFrame(isPreview = true)
                context.collect(frame1, Matrix4f())
                val binding = frame1.vfxOrNull()!!.bindings.single()
                val instance = binding.instance
                assertTrue(instance.node(marker.address)?.sceneObject === marker)
                assertEquals(0f, marker.localTransform.translation.x)
                assertEquals(revisionBefore, scene.revision)
                assertEquals(initialChildrenCount, group.children.size)

                val draws1 = VfxDrawList()
                instance.collect(draws1, Matrix4f(binding.placement))
                assertEquals(12f, draws1.quads.single().batch.matrix.m30(), 1e-4f)
                assertTrue(instance.particleCount > 0)

                // Move animated bone and confirm playback tracks without resetting or mutating holder.
                bone.localTransform.translation.set(25f, 0f, 0f)
                bone.localTransform.markDirty()
                val countBeforeMove = instance.particleCount
                system.updatePreview(0.45f, null)
                val frame2 = RenderFrame(isPreview = true)
                context.collect(frame2, Matrix4f())
                assertTrue(frame2.vfxOrNull()!!.bindings.single().instance === instance)
                assertTrue(instance.particleCount > countBeforeMove)
                assertEquals(revisionBefore, scene.revision)
                assertEquals(initialChildrenCount, group.children.size)

                val draws2 = VfxDrawList()
                instance.collect(draws2, Matrix4f(frame2.vfxOrNull()!!.bindings.single().placement))
                assertEquals(27f, draws2.quads.single().batch.matrix.m30(), 1e-4f)
            }
        }
    }

    @Test
    fun `two instances from the same prefab run pause and close independently`() {
        val prefab = VfxBranch.read(legacy())
        val first = VfxInstance.fromPrefab(prefab, "test:independent", VfxEnvironment.EMPTY)
        val second = VfxInstance.fromPrefab(prefab, "test:independent", VfxEnvironment.EMPTY)
        try {
            assertFalse(first.sceneRoot === second.sceneRoot)
            second.pause()
            first.update(0.4f)
            second.update(0.4f)
            assertTrue(first.particleCount > 0)
            assertEquals(0, second.particleCount)
            assertTrue(first.time > 0f)
            assertEquals(0f, second.time)

            first.seek(0.4f, 0.9f)
            assertEquals(0.9f, first.timelineTime, 1e-4f)
            assertEquals(0f, second.timelineTime)

            first.close()
            assertTrue(first.isClosed)
            assertFalse(second.isClosed)
            second.resume()
            second.update(0.25f)
            assertTrue(second.particleCount > 0)
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun `VfxPreviewState and VfxTimelineSession edit and hold by SceneAddress without mutating scene during sampling`() {
        HollowIdeVfxDocument(legacy()).use { document ->
            val missing = VfxTrack("missing", VfxProperty.POSITION, listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 9f)))))
            document.editTimeline { it.copy(tracks = it.tracks + missing) }
            val plane = assertNotNull(document.root.findNamed("plane"))
            val address = plane.address

            val preview = VfxPreviewState()
            val session = VfxTimelineSession(document, preview)
            document.onNodeEdit = session::recordNodeEdit
            preview.held = session::held
            session.sync()

            val branchRevBefore = document.root.branchRevision
            assertTrue(preview.sync(document.root, "editor:native"))
            val instance = assertNotNull(preview.instance)
            assertTrue(instance.node(address)?.sceneObject === plane)
            preview.advanceBy(0.25f)
            preview.seek(0.5f)
            assertEquals(branchRevBefore, document.root.branchRevision)
            assertFalse(preview.sync(document.root, "editor:native"))

            session.timeline.isRecording = true
            document.editNodePose(address, VfxTransform(position = Vec3f(5f, 1f, 0f)))
            val recordedCurve = assertNotNull(VfxBranch.curves(plane).firstOrNull { it.property == VfxProperty.POSITION })
            assertEquals(5f, recordedCurve.curves[0].keys.last().value)
            assertTrue(missing in document.timelineSpec().tracks)

            session.timeline.isRecording = false
            document.editNodePose(address, VfxTransform(position = Vec3f(8f, 1f, 0f)))
            val held = assertNotNull(preview.held(address, VfxProperty.POSITION))
            assertEquals(8f, held[0])
            session.commit()
            assertTrue(missing in document.timelineSpec().tracks)
        }
    }

    @Test
    fun `HollowIdeVfxDocument direct SceneAddress operations create, edit, duplicate, reorder, move, and remove`() {
        HollowIdeVfxDocument(legacy()).use { document ->
            val added = assertNotNull(
                document.addChildNode(
                    parent = null,
                    spec = VfxPlaneSpec(),
                    name = "added",
                    transform = VfxTransform(position = Vec3f(1f, 2f, 3f)),
                ),
            )
            val addedNode = assertNotNull(document.node(added))
            assertTrue(document.canEditStructure(added))
            assertEquals(1f, addedNode.localTransform.translation.x)

            assertTrue(document.renameNode(added, "spark"))
            assertTrue(document.setNodeEnabled(added, false))
            assertEquals("spark", assertNotNull(document.node(added)).name)
            assertFalse(assertNotNull(document.node(added)).enabled)

            val duplicate = assertNotNull(document.duplicateNode(added))
            val dupNode = assertNotNull(document.node(duplicate))
            assertEquals("spark (2)", dupNode.name)

            assertTrue(document.shiftNode(duplicate, -1))
            val topChildren = VfxBranch.children(document.root)
            assertTrue(topChildren.indexOf(document.node(duplicate)) < topChildren.indexOf(document.node(added)))

            val emitterAddress = assertNotNull(document.root.findNamed("emitter")).address
            assertTrue(document.moveNode(duplicate, emitterAddress))
            assertTrue(document.node(duplicate)?.parent === document.node(emitterAddress))

            assertTrue(document.removeNode(duplicate))
            assertNull(document.node(duplicate))
            assertTrue(document.history.undo())
            assertNotNull(document.node(duplicate))

            HollowIdeVfxDocument(document.encode()).use { reopened ->
                assertNotNull(reopened.node(added))
                assertNotNull(reopened.node(duplicate))
            }
        }
    }

    private fun captureVfxPrefab(build: (SceneObject) -> Unit): ScenePrefab =
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("effect")
            root.attach(VfxComponent(), id = VfxBranch.clockId)
            build(root)
            ScenePrefab.capture(root)
        }

    private fun collectTreeNodes(root: SceneObject): List<SceneObject> = buildList {
        fun visit(owner: SceneObject) {
            for (child in VfxBranch.children(owner)) {
                add(child)
                visit(child)
            }
        }
        visit(root)
    }

    private fun SceneObject.findNamed(targetName: String): SceneObject? {
        for (child in children) {
            if (child.name == targetName) return child
            child.findNamed(targetName)?.let { return it }
        }
        return null
    }

    private fun legacy(): ByteArray = """
        {
          "nodes": [
            {
              "type": "hollowengine:vfx/emitter",
              "id": "emitter",
              "emission": {
                "rate": { "type": "const", "value": 24.0 },
                "burst": 4
              },
              "children": [
                {
                  "type": "hollowengine:vfx/plane",
                  "id": "plane"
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
                  { "channel": 0, "keys": [ { "time": 0.0, "value": 2.0 } ] }
                ]
              },
              {
                "node": "emitter",
                "property": "emission.rate",
                "curves": [
                  { "channel": 0, "keys": [ { "time": 0.0, "value": 24.0 } ] }
                ]
              }
            ]
          }
        }
    """.trimIndent().encodeToByteArray()
}
