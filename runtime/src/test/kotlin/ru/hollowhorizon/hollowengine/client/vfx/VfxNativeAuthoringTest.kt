package ru.hollowhorizon.hollowengine.client.vfx

import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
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
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.collectDraws
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.ui.ide.HollowIdeFileDrag
import ru.hollowhorizon.hollowengine.client.ui.ide.SceneAssetDrop
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.vfx.VfxPreviewState
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDrawList
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager
import ru.hollowhorizon.hollowengine.common.files.DirectoryManager.toReadablePath
import ru.hollowhorizon.hollowengine.common.files.EngineAssets
import ru.hollowhorizon.hollowengine.common.files.JarAssetSource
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
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel

class VfxNativeAuthoringTest {
    private val registeredHandles = ArrayList<ExtensionHandle>()

    @BeforeTest
    fun register() {
        registeredHandles += registerVfxDescriptorsForTest(
            Mesh::class.java,
        )
    }

    @AfterTest
    fun unregister() {
        registeredHandles.forEach(ExtensionHandle::close)
        registeredHandles.clear()
    }

    @Test
    fun `derived effect fields and undo preserve base and unresolved operations`() {
        val prefabId = "native_edit:prefabs/base.prefab".rl
        val source = TestPrefabSource(prefabId.namespace)
        source.files[prefabId] = effect()
        source.register().use {
            val missing = PrefabOp.SetEnabled(listOf("missing_bone"), false)
            val prefab = ScenePrefab.of(base = prefabId.toString(), ops = listOf(missing))
            val bytes = ByteArrayOutputStream().also(prefab::write).toByteArray()
            var saved: ByteArray
            HollowIdeVfxDocument(bytes).use { document ->
                assertNull(document.error)
                val plane = assertNotNull(document.root.findNamed("plane"))
                assertTrue(plane.isImported)
                val address = plane.address
                assertTrue(document.setNodeEnabled(address, false))
                assertEquals(address, document.root.findNamed("plane")?.address)
                assertFalse(assertNotNull(document.root.findNamed("plane")).enabled)
                assertTrue(missing in document.prefab.ops)
                assertTrue(document.diagnostics.any { it.op == missing })

                document.history.breakMerge()
                document.editNodePose(address, VfxTransform(position = Vec3f(7f, 0f, 0f)))
                assertEquals(7f, assertNotNull(document.root.findNamed("plane")).localTransform.translation.x, 1e-4f)
                assertTrue(document.history.undo())
                assertEquals(0f, assertNotNull(document.root.findNamed("plane")).localTransform.translation.x, 1e-4f)
                assertTrue(document.history.redo())
                assertEquals(7f, assertNotNull(document.root.findNamed("plane")).localTransform.translation.x, 1e-4f)
                saved = document.encode()
                assertEquals(prefabId.toString(), ScenePrefab.read(saved.inputStream()).base)
                assertTrue(missing in ScenePrefab.read(saved.inputStream()).ops)
            }

            // A source edit remains visible alongside the local enable and pose overrides.
            source.files[prefabId] = captureVfxPrefab { root ->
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
            Scene.reloadDependentSources(LogicalSide.CLIENT, prefabId)
            HollowIdeVfxDocument(saved).use { reopened ->
                assertNull(reopened.error)
                val plane = assertNotNull(reopened.root.findNamed("plane"))
                assertFalse(plane.enabled)
                assertEquals(7f, plane.localTransform.translation.x, 1e-4f)
                val emitterSpec =
                    assertNotNull(reopened.root.findNamed("emitter")?.config<VfxEmitterSpec>())
                assertEquals(VfxValue.Const(50f), emitterSpec[VfxEmitterSpec::emission].rate)
                assertTrue(reopened.diagnostics.any { it.op == missing })
            }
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
            Files.write(path, effectBytes())
            Files.write(nestedPath, effectBytes())

            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("world")
                val edit = assertNotNull(SceneAssetDrop.mountInsertion(file, root))
                assertTrue(edit.applyTo(root, syncOnly = true))
                val linked = assertNotNull(scene.resolve(edit.target.child(edit.name)))
                assertEquals(location.toString(), linked.sceneSource?.location)
                val copied = assertNotNull(SceneAssetDrop.copyInsertion(file, root))
                assertTrue(copied.applyTo(root, syncOnly = true))
                val independent = assertNotNull(scene.resolve(copied.target.child(copied.name)))
                assertNull(independent.sceneSource)
                val nested = "nested"
                val emitter = linked.children.single().name
                val variantPrefab = ScenePrefab.of(
                    base = location.toString(), ops = listOf(
                        PrefabOp.AddNode(name = nested, source = nestedId.toString()),
                        PrefabOp.SetEnabled(listOf(nested, emitter), false),
                    )
                )
                Files.newOutputStream(variant).use(variantPrefab::write)
                val variantEdit =
                    assertNotNull(SceneAssetDrop.copyInsertion(HollowIdeFileDrag(variant.toReadablePath()), root))
                assertTrue(variantEdit.applyTo(root, syncOnly = true))
                val variantCopy = assertNotNull(scene.resolve(variantEdit.target.child(variantEdit.name)))
                assertNull(variantCopy.sceneSource)
                assertFalse(assertNotNull(variantCopy.resolveRelative(listOf(nested, emitter))).enabled)
                val saved = PrefabOpEditor.applySceneEdit(ScenePrefab.empty(), root, variantEdit)
                val bytes = ByteArrayOutputStream().also(saved::write).toByteArray()
                val reopened = scene.create("reopened")
                ScenePrefab.read(bytes.inputStream()).applyTo(reopened)
                assertFalse(assertNotNull(reopened.children.single().resolveRelative(listOf(nested, emitter))).enabled)
                scene.vfxEffects?.repose()
                val local = linked.create("local")
                val updated = captureVfxPrefab { updateRoot ->
                    val node = updateRoot.create("updated")
                    val spec = VfxPlaneSpec()
                    node.attach(spec, id = VfxBranch.settingsId)
                    VfxBranch.mesh(spec)?.let { node.attach(it, id = VfxBranch.meshId) }
                }
                Files.newOutputStream(path).use(updated::write)
                ScenePrefabs.reloadEffect(location, LogicalSide.CLIENT)
                assertTrue(linked.children.any { it.name == "updated" })
                assertTrue(local in linked.children)
                assertFalse(independent.children.any { it.name == "updated" })
                assertNotNull(independent.findNamed("emitter"))
                assertNotNull(variantCopy.findNamed("emitter"))
            }
        } finally {
            Files.deleteIfExists(nestedPath)
            ScenePrefabs.reloadEffect(nestedId, LogicalSide.CLIENT)
            Files.deleteIfExists(variant)
            Files.deleteIfExists(path)
            ScenePrefabs.reloadEffect(location, LogicalSide.CLIENT)
        }
    }

    @Test
    fun `editing and reopening an effect preserves its animator`() {
        HollowIdeVfxDocument(effectBytes()).use { document ->
            assertNull(document.error)
            val plane = assertNotNull(document.root.findNamed("plane"))
            val mesh = assertNotNull(plane.configEntry<Mesh>())
            val before = plane.editComponentData(mesh.key, syncOnly = true)
            val replacement = assertIs<ComponentConfig>(mesh.value)
                .with(Mesh::source, MeshSource.Procedural(BuiltInMeshIds.CUBE.toString()))
                .with(Mesh::material, MaterialRef.Inline(MaterialSpec(colors = mapOf("Tint" to Color(0.5f, 1f, 1f)))))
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
                val actualMesh = assertIs<ComponentConfig>(target.component(mesh.key))
                assertEquals(replacement[Mesh::source], actualMesh[Mesh::source])
                assertEquals(replacement[Mesh::material], actualMesh[Mesh::material])
                val animator =
                    assertNotNull(reopened.root.config<AnimatorComponent>())
                val clip = assertNotNull(
                    AnimationAssets.of(
                        assertIs<ClipAnimationLayerSpec>(animator[AnimatorComponent::layers].single()).animation,
                        client = true
                    )
                )
                assertTrue(clip.nodes.any { it.property == NodeTrackProperty.POSITION })
                assertEquals(target.address, reopened.root.scene.resolve(target.address)?.address)
                assertNull(reopened.root.scene.vfxEffects)
                val preview = VfxPreviewState()
                try {
                    preview.sync(reopened, "editor:native")
                    val runtime = assertNotNull(preview.runtime)
                    runtime.update(0.2f)
                    val draws = VfxDrawList()
                    runtime.collect(draws, Matrix4f())
                    assertEquals(BuiltInMeshIds.CUBE, draws.meshes.single().geometry.id)
                } finally {
                    preview.close()
                }
            }
        }
    }

    @Test
    fun `the same effect plays on a tracked plain node and on an imported bone`() {
        val prefab = effect()
        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val root = scene.create("world")
            val bone = root.importChild("bone")
            val plain = root.create("plain")
            prefab.applyTo(plain)
            val insertion = prefab.insertion(bone, "effect")
            assertTrue(insertion.applyTo(root, syncOnly = true))
            val address = insertion.target.child(insertion.name)
            assertNotNull(scene.resolve(address))
            assertTrue(insertion.inverse().applyTo(root, syncOnly = true))
            assertNull(scene.resolve(address))
            assertTrue(insertion.applyTo(root, syncOnly = true))
            val placed = assertNotNull(scene.resolve(address))
            val system = assertNotNull(scene.vfxEffects)
            system.updatePreview(0.25f)
            val frame = RenderFrame(isPreview = true)
            scene.collectDraws(frame, Matrix4f())
            val entries = frame.vfxOrNull()!!.entries
            assertEquals(2, entries.size)
            assertEquals(2, system.emitters.size)
            assertTrue(system.emitters.all { it.particles.count > 0 })

            val replicaContext = ClientSceneContext()
            Scene(replicaContext).use { replicaScene ->
                val replica = replicaScene.create("world")
                replica.importChild("bone")
                SceneFieldSync().baseline(root).applyTo(replica)
                val actual = assertNotNull(replicaScene.resolve(placed.address))
                assertEquals(
                    SceneComponentData.encode(assertNotNull(VfxBranch.surfaceSpec(assertNotNull(placed.findNamed("plane")))), true),
                    SceneComponentData.encode(assertNotNull(VfxBranch.surfaceSpec(assertNotNull(actual.findNamed("plane")))), true),
                )
                assertEquals(
                    SceneComponentData.encode(assertNotNull(VfxBranch.surfaceSpec(assertNotNull(placed.findNamed("emitter")))), true),
                    SceneComponentData.encode(assertNotNull(VfxBranch.surfaceSpec(assertNotNull(actual.findNamed("emitter")))), true),
                )
            }
        }
    }

    @Test
    fun `property tracks bind to the component and removed geometry is not recreated by playback`() {
        val prefab = effect()
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
            prefab.applyTo(root)
            val emitter = root.children.single()
            val emitterBinding = emitter.components.entries.single { it.value is VfxEmitterSpec }.key
            val animator = assertNotNull(root.components.values.filterIsInstance<AnimatorComponent>().singleOrNull())
            val clip = assertNotNull(
                AnimationAssets.of(
                    assertIs<ClipAnimationLayerSpec>(animator.layers.single()).animation,
                    client = true
                )
            )
            val propTrack = clip.properties.single()
            assertEquals("emission.rate", propTrack.property)
            assertEquals(emitterBinding, propTrack.componentId)

            val runtime = assertNotNull(scene.vfxEffects)
            val plane = checkNotNull(root.findNamed("plane"))
            val matrix = plane.worldTransform
            repeat(20) {
                runtime.update(0.05f)
                assertTrue(matrix === plane.worldTransform)
            }

            emitter.setComponentEnabled(emitterBinding, false)
            runtime.update(0.2f)
            val drawList = VfxDrawList()
            runtime.collect(drawList, Matrix4f())
            assertTrue(drawList.quads.isEmpty())

            emitter.setComponentEnabled(emitterBinding, true)

            val authorPlane = emitter.children.single()
            authorPlane.detach(assertNotNull(VfxBranch.meshBinding(authorPlane)))
            assertNull(VfxBranch.meshBinding(authorPlane))
            runtime.update(0.05f)
            drawList.clear()
            runtime.collect(drawList, Matrix4f())
            assertTrue(drawList.quads.isEmpty())
        }
    }

    @Test
    fun `effect snapshots match across SNBT and binary NBT`() {
        val prefab = effect()
        fun snapshot(source: ScenePrefab): List<Any?> = Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("effect")
            source.applyTo(root)
            fun describe(node: SceneObject): List<Any?> = listOf(
                node.name,
                node.enabled,
                VfxBranch.nodeTransform(node),
                VfxBranch.surfaceSpec(node)?.let { SceneComponentData.encode(it, enabled = true) },
                node.children.map(::describe),
            )
            listOf(
                root.components.values.filterIsInstance<AnimatorComponent>().map { SceneComponentData.encode(it, enabled = true) },
                root.children.map(::describe),
            )
        }

        val expected = snapshot(prefab)

        val snbtBytes = ByteArrayOutputStream().also { prefab.write(it) }.toByteArray()
        assertFalse(ScenePrefab.isBinaryNbt(snbtBytes))

        val tag = NBTFormat.serialize(ScenePrefab.serializer(), prefab)
        val binaryBytes = ByteArrayOutputStream().also { out ->
            DataOutputStream(out).use { NbtIo.writeUnnamedTag(tag, it) }
        }.toByteArray()
        assertTrue(ScenePrefab.isBinaryNbt(binaryBytes))

        assertEquals(expected, snapshot(ScenePrefab.read(snbtBytes)))
        assertEquals(expected, snapshot(ScenePrefab.read(binaryBytes)))
    }

    @Test
    fun `plain mesh is not treated as VFX geometry`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")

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
    fun `SceneVfxEffects pauses on suspend and cleans up on remove or close`() {
        val prefab = effect()
        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val plain = scene.create("plain")
            prefab.applyTo(plain)
            val planeObj = assertNotNull(plain.findNamed("plane"))
            val system = assertNotNull(scene.vfxEffects)
            system.updatePreview(0.25f)
            val initialFrame = RenderFrame(isPreview = true)
            scene.collectDraws(initialFrame, Matrix4f())
            val entry = initialFrame.vfxOrNull()!!.entries.single()
            assertSame(planeObj, entry.behavior.owner)
            assertFalse(system.isClosed)
            assertFalse(scene.isClosed)

            plain.enabled = false
            assertFalse(system.isClosed)
            val suspendedFrame = RenderFrame(isPreview = true)
            scene.collectDraws(suspendedFrame, Matrix4f())
            assertTrue(suspendedFrame.vfxOrNull()?.entries.orEmpty().isEmpty())

            plain.enabled = true
            val resumedFrame = RenderFrame(isPreview = true)
            scene.collectDraws(resumedFrame, Matrix4f())
            assertSame(entry.behavior, resumedFrame.vfxOrNull()!!.entries.single().behavior)
            assertFalse(system.isClosed)

            plain.remove()
            assertFalse(system.hasDraws)
            assertFalse(scene.isClosed)
        }
    }

    @Test
    fun `Vfx document modified state tracks edits across undo, redo, and markSaved`() {
        HollowIdeVfxDocument(effectBytes()).use { document ->
            assertFalse(document.isModified)
            val emitter = assertNotNull(document.root.findNamed("emitter")).address
            document.editNodePose(emitter, VfxTransform(position = Vec3f(2f, 0f, 0f)))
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
            packDir.resolve("assets/$packNamespace/vfx").createDirectories().resolve("spark.vfx").writeBytes(effectBytes())

            ZipOutputStream(Files.newOutputStream(jarPath)).use { zip ->
                zip.putNextEntry(ZipEntry("assets/$addonNamespace/prefabs/hero.prefab"))
                zip.closeEntry()
                zip.putNextEntry(ZipEntry("assets/$addonNamespace/vfx/flare.vfx"))
                zip.write(effectBytes())
                zip.closeEntry()
            }

            EngineAssets.registerSource(JarAssetSource(addonNamespace, jarPath.toFile())).use {
                val pack = PathPackResources(
                    PackLocationInfo("vfx-catalog-test", Component.literal("Test"), PackSource.DEFAULT, Optional.empty()),
                    packDir,
                )
                MultiPackResourceManager(PackType.CLIENT_RESOURCES, listOf(pack)).use { manager ->
                    EngineAssets.onClientReload(manager)
                    ScenePrefabs.invalidateAll()
                    val catalog = ScenePrefabs.list()
                    assertTrue("$packNamespace:prefabs/prop.prefab".rl in catalog)
                    assertTrue("$addonNamespace:prefabs/hero.prefab".rl in catalog)
                    assertFalse("$packNamespace:vfx/spark.vfx".rl in catalog)
                    assertFalse("$addonNamespace:vfx/flare.vfx".rl in catalog)

                    val sparkId = "$packNamespace:vfx/spark.vfx".rl
                    val flareId = "$addonNamespace:vfx/flare.vfx".rl
                    assertTrue(sparkId in ScenePrefabs.clientEffects())
                    assertNotNull(ScenePrefabs.get(sparkId, LogicalSide.CLIENT))
                    assertNotNull(ScenePrefabs.get(flareId, LogicalSide.CLIENT))

                    ScenePrefabs.reloadEffect(sparkId, LogicalSide.CLIENT)
                    assertFalse(sparkId in ScenePrefabs.list())
                }
            }
        } finally {
            EngineAssets.clearClientResources()
            ScenePrefabs.invalidateAll()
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
                EngineAssets.onClientReload(manager)
                ScenePrefabs.invalidateAll()

                val hotPlayback = assertNotNull(vfxScene.play(1, hotId.toString(), Vec3.ZERO, null, CompoundTag()))
                val derivedPlayback =
                    assertNotNull(vfxScene.play(2, derivedId.toString(), Vec3.ZERO, null, CompoundTag()))
                val otherPlayback = assertNotNull(vfxScene.play(3, otherId.toString(), Vec3.ZERO, null, CompoundTag()))
                val initialHotRuntime = hotPlayback.runtime
                val initialDerivedRuntime = derivedPlayback.runtime
                val initialOtherRuntime = otherPlayback.runtime

                val owner = scene.create("emitter_holder")
                owner.setSceneSource(SceneSource(hotId.toString()))
                val system = assertNotNull(scene.vfxEffects)
                system.updatePreview(0.1f)
                val beforeFrame = RenderFrame(isPreview = true)
                scene.collectDraws(beforeFrame, Matrix4f())
                val initialBoundBehavior = beforeFrame.vfxOrNull()!!.entries.single().behavior
                Scene(ClientSceneContext()).use { tempScene ->
                    val tempRoot = tempScene.create("loaded")
                    assertNotNull(VfxAssets.prefab(hotId)).applyTo(tempRoot)
                    val emitter = assertNotNull(tempRoot.findNamed("emitter"))
                    assertEquals(
                        VfxValue.Const(12f),
                        assertIs<VfxEmitterSpec>(VfxBranch.settings(emitter)).emission.rate
                    )
                }

                // Modify only the local sandbox file while ResourceManager still serves rate = 12f.
                Files.createDirectories(sandboxHot.parent)
                Files.write(sandboxHot, bytesFor(77f))
                ScenePrefabs.reloadEffect(hotId, LogicalSide.CLIENT)
                vfxScene.reloadEffect(hotId)

                Scene(ClientSceneContext()).use { tempScene ->
                    val tempRoot = tempScene.create("reloaded")
                    assertNotNull(VfxAssets.prefab(hotId)).applyTo(tempRoot)
                    val emitter = assertNotNull(tempRoot.findNamed("emitter"))
                    assertEquals(
                        VfxValue.Const(77f),
                        assertIs<VfxEmitterSpec>(VfxBranch.settings(emitter)).emission.rate
                    )
                }
                assertFalse(hotPlayback.runtime === initialHotRuntime)
                assertFalse(derivedPlayback.runtime === initialDerivedRuntime)
                assertTrue(otherPlayback.runtime === initialOtherRuntime)
                assertEquals(
                    VfxValue.Const(77f),
                    assertIs<VfxEmitterSpec>(
                        VfxBranch.settings(assertNotNull(hotPlayback.root.findNamed("emitter"))),
                    ).emission.rate,
                )

                system.updatePreview(0.1f)
                val afterFrame = RenderFrame(isPreview = true)
                scene.collectDraws(afterFrame, Matrix4f())
                val updatedBoundBehavior = afterFrame.vfxOrNull()!!.entries.single().behavior
                assertSame(initialBoundBehavior, updatedBoundBehavior)
                assertEquals(VfxValue.Const(77f), system.emitters.single().spec.emission.rate)
                assertEquals(
                    VfxValue.Const(77f),
                    assertIs<VfxEmitterSpec>(
                        VfxBranch.settings(assertNotNull(owner.findNamed("emitter"))),
                    ).emission.rate,
                )
            }
        } finally {
            vfxScene.clear()
            scene.close()
            Files.deleteIfExists(sandboxHot)
            Files.deleteIfExists(sandboxDerived)
            DirectoryManager.HOLLOW_ENGINE.resolve("assets/$ns").toFile().deleteRecursively()
            EngineAssets.clearClientResources()
            ScenePrefabs.invalidateAll()
            VfxAssets.onAssetsReloaded()
            packDir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `Vfx document handles colliding renames and colliding move_out`() {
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
        }
        val bytes = ByteArrayOutputStream().also(prefab::write).toByteArray()
        HollowIdeVfxDocument(bytes).use { document ->
            val emitterBAddress = assertNotNull(document.root.children.firstOrNull { it.name == "shared" }).address
            assertFalse(document.renameNode(emitterBAddress, "A"))
            assertEquals("shared", assertNotNull(document.node(emitterBAddress)).name)

            val childP = assertNotNull(document.root.findNamed("A")?.findNamed("shared"))
            val childAddress = childP.address
            assertTrue(document.moveNode(childAddress, null, 0))
            assertNull(document.node(childAddress))
            val moved = assertNotNull(document.root.child("shared (2)"))
            assertSame(document.root, moved.parent)
            assertEquals("shared (2)", moved.name)

            HollowIdeVfxDocument(document.encode()).use { reopened ->
                assertEquals("shared (2)", assertNotNull(reopened.node(moved.address)).name)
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
                    PrefabOp.SetEnabled(listOf("BoneA"), false),
                    PrefabOp.SetEnabled(listOf("BoneB"), false),
                    PrefabOp.SetEnabled(listOf("BoneC"), false),
                ),
            )
            Scene(SceneContext.CLIENT_DATA).use { scene ->
                val owner = scene.create("holder")
                prefab.applyTo(owner)
                assertEquals(1, pendingCalls)

                assertNull(owner.resolveRelative(listOf("BoneA")))
                assertEquals(1, pendingCalls)
            }
        }
    }

    @Test
    fun `native VFX on an animated bone runs on owning branch without mutating scene node count`() {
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
            marker.localTransform.set(TrsTransformF().translate(2f, 0f, 0f))
            val spec = VfxPlaneSpec()
            marker.attach(spec, id = VfxBranch.settingsId)
            VfxBranch.mesh(spec)?.let { marker.attach(it, id = VfxBranch.meshId) }
        }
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
            var saveEvents = 0
            scene.onChanged.register { if (it.replicate) saveEvents++ }
            val system = assertNotNull(scene.vfxEffects)

            system.updatePreview(0.2f)
            val frame1 = RenderFrame(isPreview = true)
            scene.collectDraws(frame1, Matrix4f())
            val entry = frame1.vfxOrNull()!!.entries.single()
            assertSame(marker, entry.behavior.owner)
            assertEquals(2f, marker.localTransform.translation.x)
            assertEquals(0, saveEvents)
            assertEquals(initialChildrenCount, group.children.size)

            val draws1 = VfxDrawList()
            entry.behavior.collect(draws1, Matrix4f(entry.placement))
            assertEquals(12f, draws1.quads.single().batch.matrix.m30(), 1e-4f)
            assertTrue(system.particleCount > 0)

            // Move animated bone via localTransform and confirm playback tracks without triggering saving.
            bone.localTransform.set(TrsTransformF().translate(25f, 0f, 0f))
            val countBeforeMove = system.particleCount
            system.updatePreview(0.45f)
            val frame2 = RenderFrame(isPreview = true)
            scene.collectDraws(frame2, Matrix4f())
            val entry2 = frame2.vfxOrNull()!!.entries.single()
            assertSame(entry.behavior, entry2.behavior)
            assertTrue(system.particleCount > countBeforeMove)
            assertEquals(0, saveEvents)
            assertEquals(initialChildrenCount, group.children.size)

            val draws2 = VfxDrawList()
            entry2.behavior.collect(draws2, Matrix4f(entry2.placement))
            assertEquals(27f, draws2.quads.single().batch.matrix.m30(), 1e-4f)
        }
    }

    @Test
    fun `two instances from the same prefab run pause and close independently`() {
        val prefab = effect()
        val firstScene = Scene(ClientSceneContext())
        val secondScene = Scene(ClientSceneContext())
        try {
            val firstRoot = firstScene.create("first")
            val secondRoot = secondScene.create("second")
            prefab.applyTo(firstRoot)
            prefab.applyTo(secondRoot)
            val first = assertNotNull(firstScene.vfxEffects)
            val second = assertNotNull(secondScene.vfxEffects)

            assertFalse(firstRoot === secondRoot)
            second.pause()
            first.update(0.4f)
            second.update(0.4f)
            assertTrue(first.particleCount > 0)
            assertEquals(0, second.particleCount)
            assertTrue(first.time > 0f)
            assertEquals(0f, second.time)

            first.seek(0.4f, 0.9f)
            assertEquals(0.9f, first.time, 1e-4f)
            assertEquals(0f, second.time)

            firstScene.close()
            assertTrue(first.isClosed)
            assertFalse(second.isClosed)
            second.resume()
            second.update(0.25f)
            assertTrue(second.particleCount > 0)
        } finally {
            firstScene.close()
            secondScene.close()
        }
    }

    @Test
    fun `VfxPreviewState simulates in an isolated preview scene without mutating document nodes`() {
        HollowIdeVfxDocument(effectBytes()).use { document ->
            val plane = assertNotNull(document.root.findNamed("plane"))
            val address = plane.address

            val preview = VfxPreviewState()
            var documentEvents = 0
            document.root.scene.onChanged.register { documentEvents++ }
            assertTrue(preview.sync(document, "editor:native"))
            val runtime = assertNotNull(preview.runtime)
            val displayed = assertNotNull(preview.node(address))
            assertNotSame(plane.scene, displayed.scene)
            val authored = document.encode()
            val temporary = displayed.create("preview-only").attachLocal(Mesh())
            assertNull(plane.component(temporary))
            assertContentEquals(authored, document.encode())
            assertNull(plane.child("preview-only"))
            preview.advanceBy(0.25f)
            preview.seek(0.5f)
            assertEquals(0, documentEvents)
            assertFalse(preview.sync(document, "editor:native"))
            assertSame(runtime, preview.runtime)
            assertEquals(0.5f, preview.time, 1e-5f)
            preview.close()
            assertTrue(displayed.scene.isClosed)
            assertFalse(plane.scene.isClosed)
        }
    }

    @Test
    fun `authored node addresses order and parent survive reopening and removal undo`() {
        HollowIdeVfxDocument(effectBytes()).use { document ->
            val emitter = assertNotNull(document.root.findNamed("emitter")).address
            val added = assertNotNull(
                document.addChildNode(
                    parent = null,
                    spec = ComponentConfig.of<VfxPlaneSpec>(),
                    name = "emitter",
                    transform = VfxTransform(position = Vec3f(1f, 2f, 3f)),
                ),
            )
            val addedNode = assertNotNull(document.node(added))
            assertTrue(document.canEditStructure(added))
            assertEquals("emitter (2)", addedNode.name)
            assertEquals(1f, addedNode.localTransform.translation.x)

            val duplicate = assertNotNull(document.duplicateNode(added))
            assertEquals("emitter (2) (2)", assertNotNull(document.node(duplicate)).name)
            assertTrue(document.shiftNode(added, -1))
            assertTrue(document.moveNode(duplicate, emitter))
            val moved = emitter.child(duplicate.path.last())
            assertNull(document.node(duplicate))

            HollowIdeVfxDocument(document.encode()).use { reopened ->
                assertEquals(listOf(added, emitter), reopened.root.children.map { it.address })
                assertEquals(emitter, assertNotNull(reopened.node(moved)).parent?.address)
                assertTrue(reopened.removeNode(moved))
                assertNull(reopened.node(moved))
                assertTrue(reopened.history.undo())
                assertEquals(emitter, assertNotNull(reopened.node(moved)).parent?.address)
                assertTrue(reopened.history.redo())
                assertNull(reopened.node(moved))
            }
        }
    }

    private fun captureVfxPrefab(build: (SceneObject) -> Unit): ScenePrefab =
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("effect")
            build(root)
            ScenePrefab.capture(root)
        }

    private fun SceneObject.findNamed(targetName: String): SceneObject? {
        for (child in children) {
            if (child.name == targetName) return child
            child.findNamed(targetName)?.let { return it }
        }
        return null
    }

    private fun effect(): ScenePrefab = captureVfxPrefab { root ->
        val emitter = root.create("emitter")
        emitter.attach(VfxEmitterSpec(emission = VfxEmission(rate = VfxValue.Const(24f), burst = 4)), VfxBranch.settingsId)
        val plane = emitter.create("plane")
        val spec = VfxPlaneSpec()
        plane.attach(spec, VfxBranch.settingsId)
        plane.attach(checkNotNull(VfxBranch.mesh(spec)), VfxBranch.meshId)

        val id = "test:emitter.anim"
        val position = NodeAnimationTrack(
            node = "plane", property = NodeTrackProperty.POSITION, target = SceneAddress.self("emitter", "plane"),
            curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 2f, CurveInterpolation.LINEAR)))),
        )
        val rate = PropertyAnimationTrack(
            target = SceneAddress.self("emitter"), componentId = VfxBranch.settingsId, property = "emission.rate",
            curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 24f, CurveInterpolation.LINEAR)))),
        )
        AnimationAssets.put(id, AnimationAsset(nodes = listOf(position), properties = listOf(rate)))
        root.attach(AnimatorComponent(layers = listOf(ClipAnimationLayerSpec(id = "effect", animation = id))))
    }

    private fun effectBytes() = ByteArrayOutputStream().also(effect()::write).toByteArray()
}
