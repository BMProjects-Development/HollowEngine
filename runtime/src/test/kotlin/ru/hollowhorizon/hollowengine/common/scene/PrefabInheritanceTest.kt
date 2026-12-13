package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.client.models.internal.manager.HollowModelManager
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.ensureModelsReady
import ru.hollowhorizon.hollowengine.client.scene.testModelFlowResolver
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ItemSlot
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.ModelAssetProvider
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.models.RigItemSlot
import ru.hollowhorizon.hollowengine.common.models.assetMeshComponentId
import ru.hollowhorizon.hollowengine.common.models.hasModelArmature
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.io.ByteArrayOutputStream
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class PrefabInheritanceTest {
    @SchemaType
    @Serializable
    private data class ColorCfg(val r: Int = 0, val g: Int = 0, val b: Int = 0)

    @SchemaType
    @Syncable
    private class StyledNote(
        var label: String = "",
        var color: ColorCfg = ColorCfg(),
        var tags: Map<String, String> = emptyMap(),
    ) : Component()

    @SchemaType
    @Syncable
    private class TargetLink(var target: SceneAddress? = null) : Component()

    private fun assertNote(expectedLabel: String, expectedColor: ColorCfg = ColorCfg(), actual: Any?) {
        val note = assertNotNull(actual as? StyledNote)
        assertEquals(expectedLabel, note.label)
        assertEquals(expectedColor, note.color)
    }

    private val namespace = "test_inherit"
    private val stored = LinkedHashMap<net.minecraft.resources.ResourceLocation, ScenePrefab>()
    private val prefabSource = object : PrefabSource {
        override val namespace: String = this@PrefabInheritanceTest.namespace
        override fun list() = stored.keys.toList()
        override fun read(id: net.minecraft.resources.ResourceLocation): ScenePrefab? = stored[id]
    }
    private val types = listOf(
        "test:inherit_note".rl to StyledNote::class,
        "test:inherit_link".rl to TargetLink::class,
        "test:inherit_mesh".rl to Mesh::class,
        "test:inherit_sound".rl to Sound::class,
        "test:inherit_collider".rl to Collider::class,
        ModelArmature.TYPE_ID to ModelArmature::class,
    )
    private val registered = ArrayList<net.minecraft.resources.ResourceLocation>()

    @BeforeTest
    fun setUp() {
        if (ComponentRegistry.ofOrNull(ItemSlot::class) == null) {
            ComponentRegistry.registerAnnotated(ItemSlot::class.java)
            registered += "hollowengine:rig/item".rl
        }
        for ((id, type) in types) {
            if (ComponentRegistry.ofOrNull(id) == null && ComponentRegistry.ofOrNull(type) == null) {
                ComponentRegistry.register(id, type, synced = true)
                registered += id
            }
        }
        ScenePrefabs.register(prefabSource)
    }

    @AfterTest
    fun tearDown() {
        testModelFlowResolver = null
        ModelPrefabImporter.invalidate()
        ScenePrefabs.unregister(namespace)
        stored.clear()
        registered.forEach(ComponentRegistry::unregister)
        registered.clear()
    }

    private fun primitive(materialName: String) = Primitive(
        material = PbrMaterial().apply { name = materialName },
    )

    private fun assetMesh(materialName: String) = AssetMesh(listOf(primitive(materialName)), floatArrayOf())

    private fun buildModel(vararg roots: NodeDefinition): AssetModel =
        AssetModel(0, listOf(ModelScene(roots.toList())), emptySet())

    private fun encodeComponent(value: Any, enabled: Boolean = true): CompoundTag =
        checkNotNull(SceneComponentData.encode(value, enabled, syncOnly = false))

    @Test
    fun `single base chain supports overrides nested sources and live scene reload`() {
        val heroLoc = "$namespace:models/hero.glb"
        val roboArmLoc = "$namespace:models/robo_arm.glb"
        val swordId = "$namespace:weapon_sword".rl
        val riggedId = "$namespace:hero_rigged".rl
        val cyborgId = "$namespace:hero_cyborg".rl

        val heroModel = buildModel(
            NodeDefinition(0, "Body", mutableListOf(), TrsTransformF()),
            NodeDefinition(1, "Arm_R", mutableListOf(), TrsTransformF(), mesh = assetMesh("cloth")),
            NodeDefinition(2, "Cape", mutableListOf(), TrsTransformF(), mesh = assetMesh("cape")),
        )
        val roboArmModel = buildModel(
            NodeDefinition(
                0,
                "Shoulder",
                mutableListOf(
                    NodeDefinition(1, "Wrist", mutableListOf(), TrsTransformF(), mesh = assetMesh("steel")),
                ),
                TrsTransformF(),
            ),
        )
        val colliderId = UUID.nameUUIDFromBytes("collider".toByteArray())
        val noteId = UUID.nameUUIDFromBytes("note".toByteArray())
        val soundId = UUID.nameUUIDFromBytes("sound".toByteArray())
        val mesh0Id = assetMeshComponentId(0)

        stored[swordId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "Blade"),
                PrefabOp.SetComponent(listOf("Blade"), soundId, encodeComponent(Sound(source = "sheath"))),
            ),
        )
        stored[riggedId] = ScenePrefab.of(
            base = heroLoc,
            ops = listOf(
                PrefabOp.SetComponent(emptyList(), colliderId, encodeComponent(Collider())),
                PrefabOp.SetComponent(listOf("Arm_R"), noteId, encodeComponent(StyledNote("arm"))),
                PrefabOp.SetPose(listOf("Arm_R"), SceneTreeData.writePose(TrsTransformF().translate(1f, 0f, 0f))),
                PrefabOp.SetEnabled(listOf("Cape"), false),
                PrefabOp.RemoveComponent(listOf("Cape"), mesh0Id),
                PrefabOp.AddNode(
                    name = "ArmSocket",
                    source = roboArmLoc,
                    pose = SceneTreeData.writePose(TrsTransformF().translate(0.5f, 0f, 0f)),
                ),
                PrefabOp.AddNode(name = "HandSocket_R", source = swordId.toString()),
            ),
        )
        stored[cyborgId] = ScenePrefab.of(
            base = riggedId.toString(),
            ops = listOf(
                PrefabOp.SetComponent(
                    listOf("Arm_R"),
                    noteId,
                    encodeComponent(StyledNote("cyborg-arm", ColorCfg(255, 64, 0))),
                ),
                PrefabOp.SetEnabled(listOf("Cape"), true),
                PrefabOp.AddNode(
                    parent = listOf("ArmSocket", "Shoulder", "Wrist"),
                    name = "LaserEmitter",
                ),
                PrefabOp.SetComponent(
                    listOf("HandSocket_R", "Blade"),
                    soundId,
                    encodeComponent(Sound(source = "hum")),
                ),
            ),
        )

        ModelPrefabImporter.setProvider(
            ModelAssetProvider { loc ->
                when (loc.toString()) {
                    heroLoc -> heroModel
                    roboArmLoc -> roboArmModel
                    else -> null
                }
            },
        ).use {
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("cyborg")
                root.setSceneSource(SceneSource(cyborgId.toString()))

                assertNotNull(root.component(colliderId) as? Collider)
                assertEquals(heroLoc, (root.component(ModelArmature.COMPONENT_ID) as ModelArmature).model)
                assertTrue(root.hasMountedModel)

                val armR = assertNotNull(root.importedChild("Arm_R"))
                assertNote("cyborg-arm", ColorCfg(255, 64, 0), armR.component(noteId))
                assertEquals(1f, armR.localTransform.translation.x)

                val cape = assertNotNull(root.importedChild("Cape"))
                assertTrue(cape.enabled)
                assertNull(cape.component(mesh0Id))

                val armSocket = assertNotNull(root.importedChild("ArmSocket"))
                assertEquals(0.5f, armSocket.localTransform.translation.x)
                val shoulder = assertNotNull(armSocket.importedChild("Shoulder"))
                val wrist = assertNotNull(shoulder.importedChild("Wrist"))
                val wristMesh = wrist.component(mesh0Id) as Mesh
                assertEquals(MeshSource.Asset(roboArmLoc, "Wrist", 0), wristMesh.source)
                assertEquals(MaterialRef.Model("steel"), wristMesh.material)
                assertNotNull(wrist.importedChild("LaserEmitter"))

                val handSocket = assertNotNull(root.importedChild("HandSocket_R"))
                val blade = assertNotNull(handSocket.importedChild("Blade"))
                assertEquals("hum", (blade.component(soundId) as Sound).source)

                // Updating base layer updates untouched inherited pose on live instance while preserving cyborg ops.
                stored[riggedId] = stored.getValue(riggedId).withOps(
                    stored.getValue(riggedId).ops.map { op ->
                        if (op is PrefabOp.SetPose && op.path == listOf("Arm_R")) {
                            op.copy(pose = SceneTreeData.writePose(TrsTransformF().translate(2.5f, 0f, 0f)))
                        } else op
                    },
                )
                Scene.reloadAll(LogicalSide.SERVER)

                assertEquals(2.5f, armR.localTransform.translation.x)
                assertNote("cyborg-arm", ColorCfg(255, 64, 0), armR.component(noteId))
                assertEquals("hum", (blade.component(soundId) as Sound).source)
            }
        }
    }

    @Test
    fun `explicit ops preserve same-value overrides and resetting removes op to restore live inheritance`() {
        val baseId = "$namespace:base_explicit".rl
        val derivedId = "$namespace:derived_explicit".rl
        val noteId = UUID.nameUUIDFromBytes("explicit-note".toByteArray())
        val headPath = listOf("Head")

        val initialNote = StyledNote("shared", ColorCfg(1, 2, 3))
        val initialPose = SceneTreeData.writePose(TrsTransformF().translate(1f, 0f, 0f))

        stored[baseId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.SetComponent(emptyList(), noteId, encodeComponent(initialNote)),
                PrefabOp.AddNode(name = "Head", pose = initialPose),
            ),
        )
        // Overrides explicitly set to identical values as base must stay recorded.
        var derivedPrefab = ScenePrefab.of(
            base = baseId.toString(),
            ops = listOf(
                PrefabOp.SetComponent(emptyList(), noteId, encodeComponent(initialNote)),
                PrefabOp.SetPose(headPath, initialPose),
            ),
        )
        stored[derivedId] = derivedPrefab
        assertEquals(2, derivedPrefab.ops.size)

        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("actor")
            root.setSceneSource(SceneSource(derivedId.toString()))

            // Update base: explicit overrides keep old values instead of drifting.
            val updatedNote = StyledNote("updated-base", ColorCfg(9, 9, 9))
            stored[baseId] = ScenePrefab.of(
                ops = listOf(
                    PrefabOp.SetComponent(emptyList(), noteId, encodeComponent(updatedNote)),
                    PrefabOp.AddNode(name = "Head", pose = SceneTreeData.writePose(TrsTransformF().translate(5f, 0f, 0f))),
                ),
            )
            Scene.reloadAll(LogicalSide.SERVER)

            assertNote("shared", ColorCfg(1, 2, 3), root.component(noteId))
            assertEquals(1f, root.importedChild("Head")!!.localTransform.translation.x)

            // Reset removes the explicit ops and restores live base inheritance on reload.
            derivedPrefab = PrefabOpEditor.resetComponent(derivedPrefab, emptyList(), noteId)
            derivedPrefab = PrefabOpEditor.resetPose(derivedPrefab, headPath)
            assertTrue(derivedPrefab.ops.isEmpty())
            stored[derivedId] = derivedPrefab
            Scene.reloadAll(LogicalSide.SERVER)

            assertNote("updated-base", ColorCfg(9, 9, 9), root.component(noteId))
            assertEquals(5f, root.importedChild("Head")!!.localTransform.translation.x)
        }
    }

    @Test
    fun `broken paths emit diagnostics without deleting ops and support rebinding and cyclic base detection`() {
        val baseId = "$namespace:rebind_base".rl
        val childId = "$namespace:rebind_child".rl
        val noteId = UUID.nameUUIDFromBytes("rebind-note".toByteArray())
        val missingCompId = UUID.nameUUIDFromBytes("missing-comp".toByteArray())

        stored[baseId] = ScenePrefab.of(
            ops = listOf(PrefabOp.AddNode(name = "NewBone")),
        )
        var brokenChild = ScenePrefab.of(
            base = baseId.toString(),
            ops = listOf(
                PrefabOp.SetPose(listOf("OldBone"), SceneTreeData.writePose(TrsTransformF().translate(3f, 0f, 0f))),
                PrefabOp.SetComponent(listOf("OldBone"), noteId, encodeComponent(StyledNote("preserved"))),
                PrefabOp.RemoveComponent(listOf("NewBone"), missingCompId),
            ),
        )
        stored[childId] = brokenChild

        val evaluated = ScenePrefabs.evaluate(childId, side = LogicalSide.SERVER)!!
        assertEquals(3, evaluated.diagnostics.size)
        assertEquals(PrefabDiagnosticKind.MISSING_TARGET_NODE, evaluated.diagnostics[0].kind)
        assertEquals(0, evaluated.diagnostics[0].opIndex)
        assertEquals(PrefabDiagnosticKind.MISSING_TARGET_NODE, evaluated.diagnostics[1].kind)
        assertEquals(1, evaluated.diagnostics[1].opIndex)
        assertEquals(PrefabDiagnosticKind.MISSING_COMPONENT, evaluated.diagnostics[2].kind)
        assertEquals(2, evaluated.diagnostics[2].opIndex)
        // Ops are never silently dropped on failed resolution.
        assertEquals(3, brokenChild.ops.size)

        Scene(SceneContext.SERVER).use { scene ->
            val node = scene.create("actor")
            node.setSceneSource(SceneSource(childId.toString()))
            assertNull(node.importedChild("OldBone"))
            assertNotNull(node.importedChild("NewBone"))
        }

        // Rebind broken bone paths to NewBone and drop the bad component removal.
        val newBonePath = listOf("NewBone")
        brokenChild = PrefabOpEditor.rebindOp(brokenChild, 0, newBonePath)
        brokenChild = PrefabOpEditor.rebindOp(brokenChild, 1, newBonePath)
        brokenChild = PrefabOpEditor.removeOp(brokenChild, 2)
        stored[childId] = brokenChild

        Scene.reloadDependentSources(LogicalSide.SERVER, childId)
        val repairedEval = ScenePrefabs.evaluate(childId, side = LogicalSide.SERVER)!!
        assertTrue(repairedEval.diagnostics.isEmpty())

        Scene(SceneContext.SERVER).use { scene ->
            val node = scene.create("repaired")
            node.setSceneSource(SceneSource(childId.toString()))
            val newBone = assertNotNull(node.importedChild("NewBone"))
            assertEquals(3f, newBone.localTransform.translation.x)
            assertNote("preserved", actual = newBone.component(noteId))
        }

        // Cyclic base detection.
        val cycA = "$namespace:cycle_a".rl
        val cycB = "$namespace:cycle_b".rl
        stored[cycA] = ScenePrefab.of(base = cycB.toString())
        stored[cycB] = ScenePrefab.of(base = cycA.toString())
        val cycleEval = ScenePrefabs.evaluate(cycA, side = LogicalSide.SERVER)!!
        assertTrue(cycleEval.diagnostics.any { it.kind == PrefabDiagnosticKind.CYCLIC_BASE })
    }

    @Test
    fun `source edits on inherited children survive undo redo and saving`() {
        val baseId = "$namespace:source_base".rl
        val srcAId = "$namespace:source_a".rl
        val srcBId = "$namespace:source_b".rl

        stored[srcAId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "PartA")))
        stored[srcBId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "PartB")))
        stored[baseId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "InheritedSlot")))

        val initialBytes = ByteArrayOutputStream().also {
            ScenePrefab.of(base = baseId.toString()).write(it)
        }.toByteArray()

        HollowIdePrefabDocument(initialBytes).use { doc ->
            // Inherited child -> SceneEdit.Source records PrefabOp.SetSource, supports undo/redo and survives encode/read.
            val inherited = assertNotNull(doc.root.importedChild("InheritedSlot"))
            val srcA = SceneSource(srcAId.toString())
            val srcB = SceneSource(srcBId.toString())
            assertTrue(doc.edit(SceneEdit.Source(inherited.address, null, srcA)))
            assertEquals(srcA, inherited.sceneSource)
            assertNotNull(inherited.importedChild("PartA"))
            assertTrue(doc.prefab.ops.any {
                it is PrefabOp.SetSource && it.path == listOf("InheritedSlot") && it.source == srcA.location
            })

            // Changing source replaces imported subtree cleanly, and clearing restores empty node.
            assertTrue(doc.edit(SceneEdit.Source(inherited.address, srcA, srcB)))
            assertEquals(srcB, inherited.sceneSource)
            assertNull(inherited.importedChild("PartA"))
            assertNotNull(inherited.importedChild("PartB"))

            assertTrue(doc.history.undo())
            assertEquals(srcA, inherited.sceneSource)
            assertNotNull(inherited.importedChild("PartA"))

            assertTrue(doc.history.redo())
            assertEquals(srcB, inherited.sceneSource)

            // Round-trip encoded SNBT and verify evaluation in a live Scene.
            val encoded = doc.encode()
            val decoded = ScenePrefab.read(encoded.inputStream())
            val docId = "$namespace:source_doc".rl
            stored[docId] = decoded
            Scene(SceneContext.SERVER).use { scene ->
                val instance = scene.create("actor")
                instance.setSceneSource(SceneSource(docId.toString()))
                assertNotNull(instance.importedChild("InheritedSlot")?.importedChild("PartB"))
            }
        }
    }

    @Test
    fun `mounted prefab can change source and move with child overrides before reopening`() {
        val sourceA = SceneSource("$namespace:initial_source")
        val sourceB = SceneSource("$namespace:replacement_source")
        stored[sourceA.location.rl] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "Part")))
        stored[sourceB.location.rl] = ScenePrefab.of(
            ops = listOf(PrefabOp.AddNode(name = "Part"), PrefabOp.AddNode(name = "Replacement")),
        )
        val fixture = assertNotNull(javaClass.getResourceAsStream("/prefabs/mount.prefab")).use { it.readBytes() }
        val socketId = UUID(1L, 2L)
        val saved = HollowIdePrefabDocument(fixture).use { doc ->
            assertNull(doc.error)
            val socket = assertNotNull(doc.root.scene.resolve(SceneAddress(socketId)))
            val destination = doc.root.children.single { it.name == "Destination" }
            assertEquals(sourceA, socket.sceneSource)
            assertFalse(assertNotNull(socket.importedChild("Part")).enabled)

            assertTrue(doc.edit(SceneEdit.Source(socket.address, sourceA, sourceB)))
            assertNotNull(socket.importedChild("Replacement"))
            assertTrue(doc.edit(SceneEdit.Rename(socket.address, "Socket", "renamed")))
            assertTrue(doc.edit(SceneEdit.Move(socket.address, doc.root.address, destination.address)))
            doc.encode()
        }

        val cleared = HollowIdePrefabDocument(saved).use { doc ->
            assertNull(doc.error)
            assertTrue(doc.diagnostics.isEmpty(), doc.diagnostics.toString())
            val socket = assertNotNull(doc.root.scene.resolve(SceneAddress(socketId)))
            assertEquals("renamed", socket.name)
            assertEquals("Destination", socket.parent?.name)
            assertEquals(sourceB, socket.sceneSource)
            assertNotNull(socket.importedChild("Replacement"))
            assertFalse(assertNotNull(socket.importedChild("Part")).enabled)
            assertFalse(socket.children.single { it.name == "OwnChild" }.enabled)

            assertTrue(doc.edit(SceneEdit.Source(socket.address, sourceB, null)))
            doc.encode()
        }
        HollowIdePrefabDocument(cleared).use { doc ->
            assertNull(doc.error)
            val socket = assertNotNull(doc.root.scene.resolve(SceneAddress(socketId)))
            assertNull(socket.sceneSource)
            assertNull(socket.importedChild("Part"))
            assertFalse(socket.children.single { it.name == "OwnChild" }.enabled)
        }
    }

    @Test
    fun `live capture retains explicit inherited source clear and absent override restores the default`() {
        val nested = SceneSource("$namespace:nested")
        val base = SceneSource("$namespace:baseline")
        val socketPath = listOf("Socket")
        stored[nested.location.rl] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "Part")))
        stored[base.location.rl] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "Socket", source = nested.location)))

        val captured = Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("original")
            root.setSceneSource(base)
            val socket = assertNotNull(root.resolveRelative(socketPath))
            assertNotNull(socket.importedChild("Part"))
            socket.setSceneSource(null)
            assertNull(socket.sceneSource)
            ScenePrefab.capture(root)
        }
        val saved = ByteArrayOutputStream().also(captured::write).toByteArray()
        val loaded = ScenePrefab.read(saved.inputStream())
        val sourceOp = loaded.ops.filterIsInstance<PrefabOp.SetSource>().single()
        assertEquals(socketPath, sourceOp.path)
        assertNull(sourceOp.source)

        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("reopened")
            loaded.applyTo(root)
            val socket = assertNotNull(root.resolveRelative(socketPath))
            assertNull(socket.sceneSource)
            root.reloadSceneSource()
            assertNull(socket.sceneSource)
            SceneTreeData.apply(root, CompoundTag().apply { putString("base", base.location) }, syncOnly = false)
            assertEquals(nested, socket.sceneSource)
            assertNotNull(socket.importedChild("Part"))
        }
    }

    @Test
    fun `overrides after inherited source replacement resolve against the new source`() {
        val first = "$namespace:first_source".rl
        val replacement = "$namespace:second_source".rl
        val base = "$namespace:socket_base".rl
        val variant = "$namespace:socket_variant".rl
        val socket = listOf("Socket")
        val firstPart = socket + "First"
        val secondPart = socket + "Second"
        stored[first] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "First")))
        stored[replacement] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "Second")))
        stored[base] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "Socket", source = first.toString())))
        stored[variant] = ScenePrefab.of(
            base = base.toString(),
            ops = listOf(
                PrefabOp.SetEnabled(firstPart, false),
                PrefabOp.SetSource(socket, replacement.toString()),
                PrefabOp.SetEnabled(secondPart, false),
            ),
        )
        val evaluated = assertNotNull(ScenePrefabs.evaluate(variant, side = LogicalSide.SERVER))
        assertTrue(evaluated.diagnostics.isEmpty(), evaluated.diagnostics.toString())
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("variant")
            root.setSceneSource(SceneSource(variant.toString()))
            assertNull(root.resolveRelative(firstPart))
            assertFalse(assertNotNull(root.resolveRelative(secondPart)).enabled)
        }
    }

    @Test
    fun `ModelPrefabImporter caches by asset invalidates cleanly and handles async pending to full reload and unpack`() {
        val modelLoc = "$namespace:models/async_hero.glb".rl
        val initialModel = buildModel(
            NodeDefinition(0, "Root", mutableListOf(), TrsTransformF()),
            NodeDefinition(1, "RightHandItem", mutableListOf(), TrsTransformF(), mesh = assetMesh("hand")),
        )
        val updatedModel = buildModel(
            NodeDefinition(0, "Root", mutableListOf(), TrsTransformF()),
            NodeDefinition(1, "RightHandItem", mutableListOf(), TrsTransformF(), mesh = assetMesh("hand")),
            NodeDefinition(2, "Backpack", mutableListOf(), TrsTransformF()),
        )

        var resolveCalls = 0
        ModelPrefabImporter.setProvider(
            ModelAssetProvider { loc ->
                if (loc == modelLoc) {
                    resolveCalls++
                    initialModel
                } else null
            },
        ).use {
            val first = assertNotNull(ModelPrefabImporter.getOrImport(modelLoc, LogicalSide.SERVER))
            val second = assertNotNull(ModelPrefabImporter.getOrImport(modelLoc, LogicalSide.SERVER))
            assertEquals(1, resolveCalls)
            assertEquals(first, second)
            assertTrue(first.ops.any { it is PrefabOp.SetComponent && it.id == ModelArmature.COMPONENT_ID })
            assertTrue(first.ops.any {
                it is PrefabOp.SetComponent && it.path == listOf("RightHandItem") &&
                    (SceneComponentData.readPrefab(it.component).data as? ItemSlot)?.slot == RigItemSlot.MAINHAND
            })

            ModelPrefabImporter.invalidate(modelLoc)
            ModelPrefabImporter.getOrImport(modelLoc, LogicalSide.SERVER)
            assertEquals(2, resolveCalls)
        }

        // Client async loading: EMPTY flow produces pending ModelArmature, transitioning to loaded model populates tree.
        val flow = MutableStateFlow(AssetModel.EMPTY)
        testModelFlowResolver = { loc -> if (loc == modelLoc.toString()) flow else null }
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("client_actor")
            root.setSceneSource(SceneSource(modelLoc.toString()))

            assertFalse(root.sourceReady)
            assertTrue(root.hasModelArmature())
            val mount = assertNotNull(ClientModelMount.ofRoot(root))
            assertTrue(root.children.isEmpty())

            flow.value = initialModel
            HollowModelManager.notifyModelPublished(modelLoc)

            assertTrue(root.sourceReady)
            assertNotNull(root.importedChild("Root"))
            val hand = assertNotNull(root.importedChild("RightHandItem"))
            assertNotNull(hand.component(assetMeshComponentId(0)) as? Mesh)
            assertEquals(RigItemSlot.MAINHAND, hand.components.values.filterIsInstance<ItemSlot>().single().slot)
            assertEquals(initialModel, mount.model)

            // Unpack promotes bones while keeping ModelArmature active across asset reloads.
            root.unpackSceneSource()
            assertNull(root.sceneSource)
            assertTrue(root.hasModelArmature())
            assertNotNull(hand.createdId)

            flow.value = updatedModel
            root.ensureModelsReady()
            assertEquals(updatedModel, mount.model)
            assertSame(hand, root.children.first { it.name == "RightHandItem" })
            assertNotNull(root.children.firstOrNull { it.name == "Backpack" })
        }
    }

    @Test
    fun `recovery only changes an operation belonging to the open layer`() {
        val baseId = "$namespace:invalid_base".rl
        val missing = listOf("missing")
        val op = PrefabOp.SetComponent(missing, UUID.randomUUID(), encodeComponent(StyledNote("old")))
        stored[baseId] = ScenePrefab.of(ops = listOf(op))
        val child = ScenePrefab.of(baseId.toString(), listOf(op))
        val bytes = ByteArrayOutputStream().also(child::write).toByteArray()
        HollowIdePrefabDocument(bytes).use { doc ->
            val inherited = doc.diagnostics.single { it.prefabId == baseId.toString() }
            val local = doc.diagnostics.single(doc::ownsBrokenOp)
            assertFalse(doc.removeBrokenOp(inherited))
            assertFalse(doc.rebindBrokenOp(inherited, emptyList()))
            assertTrue(doc.removeBrokenOp(local))
            assertFalse(doc.removeBrokenOp(local))
            assertEquals(listOf(op), stored.getValue(baseId).ops)
            assertTrue(doc.history.undo())
            assertEquals(listOf(op), doc.prefab.ops)
        }
    }

    @Test
    fun `integrated client and server cache different skeletons at the same location`() {
        val client = buildModel(NodeDefinition(0, "cape", mutableListOf(), TrsTransformF()))
        val server = buildModel(NodeDefinition(0, "collider", mutableListOf(), TrsTransformF()))
        ModelPrefabImporter.setProvider(LogicalSide.SERVER, ModelAssetProvider { server }).use {
            ModelPrefabImporter.setProvider(LogicalSide.CLIENT, ModelAssetProvider { client }).use {
                for (firstSide in LogicalSide.entries) {
                    val id = "$namespace:models/${firstSide.name.lowercase()}.glb".rl
                    ModelPrefabImporter.getOrImport(id, firstSide)
                    fun load(side: LogicalSide) = assertNotNull(ModelPrefabImporter.getOrImport(id, side))
                    val authoritative = load(LogicalSide.SERVER)
                    assertEquals("collider", authoritative.ops.filterIsInstance<PrefabOp.AddNode>().single().name)
                    assertEquals("cape", load(LogicalSide.CLIENT).ops.filterIsInstance<PrefabOp.AddNode>().single().name)
                    ModelPrefabImporter.invalidate(LogicalSide.CLIENT)
                    assertSame(authoritative, load(LogicalSide.SERVER))
                }
            }
        }
    }

    @Test
    fun `HollowIdePrefabDocument tracks explicit ops base diagnostics resets undo redo and SELF normalization`() {
        val baseId = "$namespace:doc_base".rl
        val noteId = UUID.nameUUIDFromBytes("doc-note".toByteArray())
        val linkId = UUID.nameUUIDFromBytes("doc-link".toByteArray())

        stored[baseId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(name = "BaseBone"),
                PrefabOp.SetComponent(listOf("BaseBone"), noteId, encodeComponent(StyledNote("from-base"))),
            ),
        )

        val initialBytes = ByteArrayOutputStream().also { out ->
            ScenePrefab.of(
                base = baseId.toString(),
                ops = listOf(
                    PrefabOp.SetComponent(listOf("MissingBone"), noteId, encodeComponent(StyledNote("broken"))),
                ),
            ).write(out)
        }.toByteArray()

        HollowIdePrefabDocument(initialBytes).use { doc ->
            assertEquals(1, doc.diagnostics.size)
            assertEquals(PrefabDiagnosticKind.MISSING_TARGET_NODE, doc.diagnostics.single().kind)

            // Rebind broken op to BaseBone and test undo/redo.
            assertTrue(doc.rebindBrokenOp(doc.diagnostics.single(), listOf("BaseBone")))
            assertTrue(doc.diagnostics.isEmpty())
            assertNote("broken", actual = doc.root.importedChild("BaseBone")!!.component(noteId))

            assertTrue(doc.history.undo())
            assertEquals(1, doc.diagnostics.size)
            assertNote("from-base", actual = doc.root.importedChild("BaseBone")!!.component(noteId))

            assertTrue(doc.history.redo())
            assertTrue(doc.diagnostics.isEmpty())
            val baseBone = assertNotNull(doc.root.importedChild("BaseBone"))
            assertNote("broken", actual = baseBone.component(noteId))

            // Add an authored child and attach a TargetLink pointing at it -> encode normalizes to SceneAddress.SELF.
            val targetId = UUID.randomUUID()
            assertTrue(
                doc.edit(
                    SceneEdit.Branch(
                        doc.root.address,
                        targetId,
                        null,
                        CompoundTag().apply { putString("name", "Sensor"); putBoolean("enabled", true) },
                    ),
                ),
            )
            val sensor = assertNotNull(doc.root.scene.resolve(SceneAddress(targetId)))
            assertTrue(
                doc.edit(
                    SceneEdit.Component(
                        doc.root.address,
                        linkId,
                        null,
                        encodeComponent(TargetLink(sensor.address)),
                    ),
                ),
            )

            // Reset component override on BaseBone removes explicit SetComponent and restores inherited base value.
            assertTrue(doc.resetComponentToBase(baseBone, noteId))
            assertNote("from-base", actual = doc.root.importedChild("BaseBone")!!.component(noteId))

            val savedBytes = doc.encode()
            val savedPrefab = ScenePrefab.read(savedBytes.inputStream())
            assertEquals(baseId.toString(), savedPrefab.base)
            val savedLinkOp = savedPrefab.ops.filterIsInstance<PrefabOp.SetComponent>().single { it.id == linkId }
            val linkValue = SceneComponentData.readPrefab(savedLinkOp.component).data as TargetLink
            assertEquals(SceneAddress.self(listOf("Sensor")), linkValue.target)

            // Instantiate saved prefab into a live scene and confirm SELF resolves to that scene's own Sensor child.
            val liveId = "$namespace:doc_saved".rl
            stored[liveId] = savedPrefab
            Scene(SceneContext.SERVER).use { scene ->
                val instance = scene.create("instance")
                instance.setSceneSource(SceneSource(liveId.toString()))
                val instSensor = assertNotNull(instance.importedChild("Sensor"))
                val resolvedLink = instance.component(linkId) as TargetLink
                assertEquals(instSensor.address, resolvedLink.target)
                assertSame(instSensor, resolvedLink.target?.let(instance::resolveAddress))
            }
        }
    }

    @Test
    fun `SceneEdit Source and SceneTreeData round-trip single source`() {
        val aId = "$namespace:src_a".rl
        val bId = "$namespace:src_b".rl
        stored[aId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "PartA")))
        stored[bId] = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "PartB")))

        val editTag = Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val node = root.create("prop")
            val sourceA = SceneSource(aId.toString())
            val edit = SceneEdit.Source(node.address, null, sourceA)
            assertTrue(edit.applyTo(root))
            assertEquals(sourceA, node.sceneSource)
            assertNotNull(node.importedChild("PartA"))

            assertTrue(edit.inverse().applyTo(root))
            assertNull(node.sceneSource)
            assertTrue(edit.applyTo(root))

            val written = SceneTreeData.write(root, syncOnly = false)
            written
        }

        Scene(SceneContext.SERVER).use { replicaScene ->
            val replica = replicaScene.create("replica")
            SceneTreeData.apply(replica, editTag, syncOnly = false)
            val prop = replica.children.single()
            assertEquals(SceneSource(aId.toString()), prop.sceneSource)
            assertNotNull(prop.importedChild("PartA"))
        }
    }
}
