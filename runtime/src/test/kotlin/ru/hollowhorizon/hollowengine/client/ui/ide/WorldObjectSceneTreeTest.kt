package ru.hollowhorizon.hollowengine.client.ui.ide

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import ru.hollowhorizon.hollowengine.client.editor.GizmoEditMode
import ru.hollowhorizon.hollowengine.client.editor.GizmoTransformValues
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.renderModel
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.collectDraws
import ru.hollowhorizon.hollowengine.client.render.hasDraws
import ru.hollowhorizon.hollowengine.client.scene.*
import ru.hollowhorizon.hollowengine.client.sounds.SceneSounds
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeVfxDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.bytes
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.BrokenOpRebindPicker
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneEditorState
import ru.hollowhorizon.hollowengine.client.ui.ide.files.scene.SceneObjectGizmoTarget
import ru.hollowhorizon.hollowengine.client.ui.inspector.SceneAddressPicker
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiTreeItem
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.client.vfx.vfxOrNull
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxBranch
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import java.util.*
import kotlin.test.*
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelAssetScene

class WorldObjectSceneTreeTest {
    @Serializable
    private data class Marker(val label: String)

    companion object {
        private val descriptors = listOf(
            ComponentDescriptor(ModelArmature.TYPE_ID, ModelArmature::class, ModelArmature.serializer()),
            ComponentDescriptor("test:scene_marker".rl, Marker::class, Marker.serializer()),
            ComponentDescriptor("test:scene_sound".rl, Sound::class, Sound.serializer()),
            ComponentDescriptor("test:scene_effect".rl, VfxComponent::class, VfxComponent.serializer()),
        )

        @JvmStatic
        @BeforeAll
        fun registerComponents() {
            descriptors.forEach(ComponentDescriptorRegistry::register)
        }

        @JvmStatic
        @AfterAll
        fun unregisterComponents() {
            descriptors.forEach { ComponentDescriptorRegistry.unregisterDescriptor(it.id) }
        }
    }

    @Test
    fun `a registered draw system reads current bindings independently of the owner hierarchy`() {
        val events = mutableListOf<String>()
        ClientSceneContext.registerSystem(Marker::class) {
            object : SceneDrawSystem {
                private val active = linkedSetOf<SceneComponentKey>()
                override val hasDraws: Boolean get() = active.isNotEmpty()

                override fun onStateChanged(binding: SceneComponentKey, state: ComponentActivity) {
                    if (state == ComponentActivity.ACTIVE) active.add(binding) else active.remove(binding)
                    events += "${binding.owner.name} $state"
                }

                override fun collect(frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
                    for (binding in active) events += "draw ${(binding.value as Marker).label} $light"
                }
            }
        }.use {
            val context = ClientSceneContext()
            Scene(context).use { scene ->
                val owner = scene.create("empty")
                val id = owner.attach(Marker("active"))
                val other = scene.create("other")
                other.attach(Marker("second"), id = id)
                assertTrue(scene.hasDraws)
                assertEquals(id, WorldObjectParts.visibleComponents(owner).single().key)
                owner.setComponent(id, Marker("edited"))
                val frame = RenderFrame(isPreview = true)
                scene.collectDraws(frame, Matrix4f(), 1)
                owner.setEnabled(false)
                scene.collectDraws(frame, Matrix4f(), 2)
                owner.detach(id)
                other.detach(id)
                assertFalse(scene.hasDraws)
            }
        }
        assertEquals(
            listOf(
                "empty ACTIVE", "other ACTIVE", "draw edited 1", "draw second 1", "empty SUSPENDED",
                "draw second 2", "empty REMOVED", "other SUSPENDED", "other REMOVED",
            ),
            events,
        )
    }

    @Test
    fun `effect collection uses the same playback state for several views`() {
        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val node = scene.create("effect")
            node.localTransform.translate(2f, 0f, 0f)
            val spec = VfxComponent()
            val id = node.attach(spec)
            val system = checkNotNull(scene.vfxEffects)
            system.updatePreview(0.25f, null)
            val firstFrame = RenderFrame(isPreview = true)
            scene.collectDraws(firstFrame, Matrix4f())
            val first = firstFrame.vfxOrNull()!!.bindings.single()
            assertEquals(0.25f, first.effect.time, 0.001f)
            assertEquals(2f, first.placement.m30())

            val secondFrame = RenderFrame(isPreview = true)
            scene.collectDraws(secondFrame, Matrix4f().translate(5f, 0f, 0f))
            val second = secondFrame.vfxOrNull()!!.bindings.single()
            assertSame(first.effect, second.effect)
            assertEquals(0.25f, second.effect.time, 0.001f)
            assertEquals(7f, second.placement.m30())
            assertEquals(2f, first.placement.m30())

            node.setComponent(id, spec.copy(autoPlay = false))
            val pausedFrame = RenderFrame(isPreview = true)
            scene.collectDraws(pausedFrame, Matrix4f())
            assertTrue(pausedFrame.vfxOrNull()?.bindings.orEmpty().isEmpty())
            node.setComponent(id, spec)
            node.setEnabled(false)
            assertFalse(scene.hasDraws)
            node.setEnabled(true)
            system.updatePreview(0.25f, null)
            val resumedFrame = RenderFrame(isPreview = true)
            scene.collectDraws(resumedFrame, Matrix4f())
            assertSame(first.effect, resumedFrame.vfxOrNull()!!.bindings.single().effect)
            node.detach(id)
            assertFalse(scene.hasDraws)
        }
    }

    @Test
    fun `root attachments are direct rows with root SceneAddress even without a model`() {
        Scene(ClientSceneContext()).use { scene ->
            val entityUuid = UUID.randomUUID()
            val root = scene.create("root")
            val soundId = root.attach(Sound())
            val vfxId = root.attach(VfxComponent())
            assertFalse(WorldObjectParts.isModelLoading(root))

            val rows = buildList {
                WorldObjectParts.appendRows(this, entityUuid, entityId = 42, root, depth = 2, open = { true })
            }
            assertEquals(2, rows.size)
            assertTrue(rows.none { it.hasChildren })
            val decoded = rows.map { checkNotNull(WorldObjectParts.parse(it.id)) }
            assertEquals(
                listOf(
                    Triple(entityUuid, root.address, soundId),
                    Triple(entityUuid, root.address, vfxId),
                ),
                decoded,
            )
            assertEquals(
                root.address to soundId,
                WorldObjectParts.decodePartKey(WorldObjectParts.encodePartKey(root.address, soundId)),
            )
        }
    }

    @Test
    fun `model hierarchy follows the scene when a render binding is absent`() {
        val joint = NodeDefinition(1, "joint", mutableListOf(), TrsTransformF())
        val parent = NodeDefinition(0, "parent", mutableListOf(joint), TrsTransformF())
        renderModel(parent).use { instance ->
            val owner = instance.sceneRoot.children.single().children.single()
            owner.observer?.let(owner::unobserve)
            assertNull(owner.observer)

            val rows = buildList {
                WorldObjectParts.appendRows(this, UUID.randomUUID(), 1, instance.sceneRoot, 2, open = { true })
            }
            val parentRow = rows.single { it.depth == 2 && it.label == "parent" }
            val jointRow = rows.single { it.depth == 3 }
            assertEquals("joint", jointRow.label)
            assertTrue(parentRow.hasChildren)
        }
    }

    @Test
    fun `scene effects belong to bones and stay separate from object level rows`() {
        val sound = Sound()
        val vfx = VfxComponent()
        ClientSceneContext.registerSystem(Sound::class, ::SceneSounds).use {
            renderModel(NodeDefinition(0, "speaker", mutableListOf(), TrsTransformF())).use { instance ->
                val entityUuid = UUID.randomUUID()
                val rootSoundId = instance.sceneRoot.attach(sound)
                val bone = instance.sceneRoot.children.single()
                val vfxId = bone.attach(vfx)
                assertTrue(instance.meshesOf(instance.nodes.single()).isEmpty())

                val rows = buildList {
                    WorldObjectParts.appendRows(this, entityUuid, 1, instance.sceneRoot, 2, open = { true })
                }
                val rootSoundRow =
                    rows.single { it.depth == 2 && WorldObjectParts.parse(it.id)?.third == rootSoundId }
                val vfxRow = rows.single { it.depth == 3 && WorldObjectParts.parse(it.id)?.third == vfxId }
                assertNotEquals(rootSoundRow.id, vfxRow.id)
                assertEquals(Triple(entityUuid, bone.address, vfxId), WorldObjectParts.parse(vfxRow.id))
            }
        }
    }

    @Test
    fun `nested SceneSource models expand inline with native SceneAddress rows and scoped lookups`() {
        val matBody = PbrMaterial().apply { name = "body_mat" }
        val matBlade = PbrMaterial().apply { name = "blade_mat" }
        val bodyMesh = AssetMesh(listOf(Primitive(material = matBody)), floatArrayOf())
        val bladeMesh = AssetMesh(listOf(Primitive(material = matBlade)), floatArrayOf())
        val asset1 = AssetModel(
            0,
            listOf(
                ModelAssetScene(
                    listOf(
                        NodeDefinition(
                            0, "hand", mutableListOf(), TrsTransformF(), mesh = bodyMesh
                        )
                    )
                )
            ),
            setOf(matBody),
        )
        val asset2 = AssetModel(
            0,
            listOf(
                ModelAssetScene(
                    listOf(
                        NodeDefinition(
                            0, "blade", mutableListOf(), TrsTransformF(), mesh = bladeMesh
                        )
                    )
                )
            ),
            setOf(matBlade),
        )
        val flows = mapOf(
            "test:models/body.gltf" to MutableStateFlow(asset1),
            "test:models/blade.gltf" to MutableStateFlow(asset2),
        )
        testModelFlowResolver = flows::get
        ModelPrefabImporter.invalidate()
        try {
            Scene(ClientSceneContext()).use { scene ->
                val entityUuid = UUID.randomUUID()
                val worldRoot = scene.create("object")
                worldRoot.setSceneSource(SceneSource("test:models/body.gltf"))
                val handBone = worldRoot.children.single { it.name == "hand" }

                val weapon = handBone.create("weapon")
                weapon.setSceneSource(SceneSource("test:models/blade.gltf"))
                val bladeBone = weapon.children.single { it.name == "blade" }

                val rows = buildList {
                    WorldObjectParts.appendRows(this, entityUuid, 1, worldRoot, 2, open = { true })
                }

                fun findAddress(address: SceneAddress): UiTreeItem<Any?> =
                    rows.single { WorldObjectParts.parse(it.id) == Triple(entityUuid, address, null) }

                val handRow = findAddress(handBone.address)
                val weaponRow = findAddress(weapon.address)
                val bladeRow = findAddress(bladeBone.address)
                assertEquals(2, handRow.depth)
                assertEquals(3, weaponRow.depth)
                assertEquals(4, bladeRow.depth)
                assertEquals(PartIcons.MODEL, weaponRow.icon)
                assertEquals(PartIcons.MESH, bladeRow.icon)
            }
        } finally {
            testModelFlowResolver = null
        }
    }

    @Test
    fun `builtin prefab project action registers on extension point only for directories`() {
        registerBuiltinProjectActions()
        val provider = assertNotNull(HollowIdeExtensionPoints.PROJECT_ACTIONS.find("hollowengine:prefab".rl))
        val fakeIde = object : HollowIdeContext {
            override val focusedFile: HollowIdeOpenFile? = null
            override val activeFile: HollowIdeOpenFile? = null
            override fun openFile(path: String) = false
            override fun createFile(
                directory: String,
                title: String,
                suggestedName: String,
                extension: String,
                content: (String) -> ByteArray,
            ) = Unit

            override fun openPanel(id: String) = false
            override fun closePanel(id: String) = false
            override fun isPanelOpen(id: String) = false
            override fun saveAll() = 0
            override fun refreshProject() = Unit
            override fun setStatus(message: String) = Unit
        }

        fun actionsFor(targetPath: String, directory: Boolean) =
            provider.actions(object : HollowIdeProjectActionContext {
                override val ide = fakeIde
                override val path = targetPath
                override val isDirectory = directory
            }).map { it.id }

        assertEquals(listOf("new_prefab"), actionsFor("prefabs", directory = true))
        assertEquals(listOf("new_prefab"), actionsFor("prefabs/npcs", directory = true))
        assertTrue(actionsFor("", directory = true).isEmpty())
        assertTrue(actionsFor("data/test", directory = true).isEmpty())
        assertTrue(actionsFor("scripts", directory = true).isEmpty())
        assertTrue(actionsFor("prefabs/sample.prefab", directory = false).isEmpty())
    }

    @Test
    fun `WorldObjectParts walks arbitrary SceneObject hierarchies including root and nested SceneSource models`() {
        val rootAsset = AssetModel(
            0,
            listOf(ModelAssetScene(listOf(NodeDefinition(0, "spine", mutableListOf(), TrsTransformF())))),
            emptySet(),
        )
        val propAsset = AssetModel(
            0,
            listOf(ModelAssetScene(listOf(NodeDefinition(0, "barrel", mutableListOf(), TrsTransformF())))),
            emptySet(),
        )
        val flows = mapOf(
            "test:models/root.gltf" to MutableStateFlow(rootAsset),
            "test:models/prop.gltf" to MutableStateFlow(propAsset),
        )
        testModelFlowResolver = flows::get
        ModelPrefabImporter.invalidate()
        try {
            Scene(ClientSceneContext()).use { scene ->
                val entityUuid = UUID.randomUUID()
                val root = scene.create("root")
                root.setSceneSource(SceneSource("test:models/root.gltf"))
                val rootMount = assertNotNull(ClientModelMount.ofRoot(root))

                val prop = root.create("prop")
                prop.setSceneSource(SceneSource("test:models/prop.gltf"))
                val propMount = assertNotNull(ClientModelMount.ofRoot(prop))
                val soundId = prop.attach(Sound(source = "minecraft:block.bell.use"))

                assertFalse(
                    WorldObjectParts.isModelLoading(root) { owner ->
                        when {
                            owner === root -> rootMount
                            owner === prop -> propMount
                            else -> null
                        }
                    },
                )

                val rows = buildList {
                    WorldObjectParts.appendRows(this, entityUuid, 1, root, 2, open = { true })
                }
                val spineBone = root.children.single { it.name == "spine" }
                val barrelBone = prop.children.single { it.name == "barrel" }
                assertEquals(setOf("spine", "prop"), rows.filter { it.depth == 2 }.map { it.label }.toSet())
                val propRow = rows.single { WorldObjectParts.parse(it.id) == Triple(entityUuid, prop.address, null) }
                assertEquals(PartIcons.MODEL, propRow.icon)
                assertEquals(
                    setOf("barrel", componentLabel(Sound(source = "minecraft:block.bell.use"))),
                    rows.filter { it.depth == 3 }.map { it.label }.toSet(),
                )
                assertTrue(rows.any { WorldObjectParts.parse(it.id) == Triple(entityUuid, spineBone.address, null) })
                assertTrue(rows.any { WorldObjectParts.parse(it.id) == Triple(entityUuid, barrelBone.address, null) })
                assertTrue(rows.any { WorldObjectParts.parse(it.id) == Triple(entityUuid, prop.address, soundId) })
            }
        } finally {
            testModelFlowResolver = null
        }
    }

    @Test
    fun `SceneAddressPicker collects hierarchical options uses portable SELF within source scope and formats paths`() {
        val mainAsset = AssetModel(
            0,
            listOf(
                ModelAssetScene(
                    listOf(
                        NodeDefinition(
                            0,
                            "hand",
                            mutableListOf(NodeDefinition(1, "wrist", mutableListOf(), TrsTransformF())),
                            TrsTransformF(),
                        ),
                    ),
                ),
            ),
            emptySet(),
        )
        val turretAsset = AssetModel(
            0,
            listOf(ModelAssetScene(listOf(NodeDefinition(0, "barrel", mutableListOf(), TrsTransformF())))),
            emptySet(),
        )
        val flows = mapOf(
            "test:models/picker.gltf" to MutableStateFlow(mainAsset),
            "test:models/picker_turret.gltf" to MutableStateFlow(turretAsset),
        )
        testModelFlowResolver = flows::get
        ModelPrefabImporter.invalidate()
        try {
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("actor")
                root.setSceneSource(SceneSource("test:models/picker.gltf"))
                val hand = root.children.single { it.name == "hand" }
                val wrist = hand.children.single { it.name == "wrist" }
                val external = root.create("turret")
                external.setSceneSource(SceneSource("test:models/picker_turret.gltf"))
                val barrel = external.children.single { it.name == "barrel" }

                val options = SceneAddressPicker.collectOptions(hand)
                assertEquals(listOf("actor", "hand", "wrist", "turret", "barrel"), options.map { it.displayName })
                val handOption = options[1]
                assertTrue(handOption.isSelf)
                assertEquals(1, handOption.depth)
                assertEquals(SceneAddress(SceneAddress.SELF, listOf(ScenePathSegment("hand"))), handOption.address)

                val wristOption = options[2]
                assertFalse(wristOption.isSelf)
                assertEquals("actor / hand / wrist", wristOption.pathLabel)
                assertEquals(
                    SceneAddress(SceneAddress.SELF, listOf(ScenePathSegment("hand"), ScenePathSegment("wrist"))),
                    wristOption.address,
                )

                // Node inside a child source root is resolved relative to `hand`'s enclosing source scope (`actor`),
                // whereas `SceneAddressPicker` inside `barrel` uses `SELF` relative to `turret` and falls back to absolute outside.
                val externalOption = options[4]
                assertEquals(barrel, hand.resolveAddress(externalOption.address))
                val barrelOptions = SceneAddressPicker.collectOptions(barrel)
                assertEquals(
                    SceneAddress(SceneAddress.SELF, listOf(ScenePathSegment("barrel"))),
                    barrelOptions.single { it.isSelf }.address,
                )
                assertEquals(hand.address, barrelOptions.first { it.displayName == "hand" }.address)

                assertEquals(
                    "none",
                    SceneAddressPicker.formatDisplay(hand, null, "none", "self", "missing"),
                )
                assertEquals(
                    "actor / hand (self)",
                    SceneAddressPicker.formatDisplay(hand, handOption.address, "none", "self", "missing"),
                )
                assertEquals(
                    "actor / hand / wrist",
                    SceneAddressPicker.formatDisplay(hand, wristOption.address, "none", "self", "missing"),
                )
                assertEquals(
                    "ghost#2 (missing)",
                    SceneAddressPicker.formatDisplay(
                        hand,
                        SceneAddress(SceneAddress.SELF, listOf(ScenePathSegment("ghost", 2))),
                        "none",
                        "self",
                        "missing",
                    ),
                )
            }
        } finally {
            testModelFlowResolver = null
        }
    }

    @Test
    fun `prefab inspector validates merges and saves rename and enable without a VFX timeline`() {
        HollowIdePrefabDocument(byteArrayOf()).use { prefab ->
            val document = HollowIdeVfxDocument(prefab)
            val state = SceneEditorState(prefab, document, isVfxFile = false)
            val node = prefab.addNode(prefab.root, "Socket")
            prefab.addNode(prefab.root, "Occupied")
            assertFalse(state.hasVfxTimeline)
            assertFalse(document.renameNode(node.address, "  "))
            assertFalse(document.renameNode(node.address, " Occupied "))
            assertFalse(document.setNodeEnabled(node.address, true))
            assertEquals(0, prefab.history.position)

            assertTrue(document.renameNode(node.address, "Joi"))
            assertTrue(document.renameNode(node.address, " Joint "))
            assertTrue(document.setNodeEnabled(node.address, false))
            assertEquals(2, prefab.history.position)
            assertTrue(prefab.history.undo())
            assertTrue(node.enabled)
            assertEquals("Joint", node.name)
            assertTrue(prefab.history.undo())
            assertEquals("Socket", node.name)
            assertTrue(prefab.history.redo())
            assertEquals("Joint", node.name)
            assertTrue(prefab.history.redo())
            assertFalse(node.enabled)

            HollowIdePrefabDocument(prefab.encode()).use { reopened ->
                val saved = assertNotNull(reopened.root.scene.resolve(node.address))
                assertEquals("Joint", saved.name)
                assertFalse(saved.enabled)
                assertNull(VfxBranch.clock(reopened.root))
            }
        }
    }

    @Test
    fun `unified SceneEditorState shares prefab document activates contextual VFX timeline and supports SceneObjectGizmoTarget`() {
        HollowIdePrefabDocument(ScenePrefab.empty().bytes()).use { prefabDoc ->
            val vfxDoc = HollowIdeVfxDocument(prefabDoc)
            val state = SceneEditorState(prefabDoc, vfxDoc, isVfxFile = false)

            assertFalse(state.hasVfxTimeline)
            assertFalse(prefabDoc.root.isRemoved)

            // Closing the non-owning VFX wrapper keeps the underlying prefab document open.
            vfxDoc.close()
            assertFalse(prefabDoc.root.isRemoved)

            val socket = prefabDoc.addNode(prefabDoc.root, "Socket", TrsTransformF().translate(1f, 0f, 0f))
            val mount = prefabDoc.addNode(socket, "Mount", TrsTransformF().translate(0f, 2f, 0f))

            // SceneObjectGizmoTarget converts world-space edits to local pose and supports reset/undo/redo.
            val gizmoTarget = SceneObjectGizmoTarget(prefabDoc, mount)
            assertEquals(1f, gizmoTarget.values.translation.x, 0.001f)
            assertEquals(2f, gizmoTarget.values.translation.y, 0.001f)

            gizmoTarget.beginEdit()
            gizmoTarget.place(
                GizmoTransformValues(Vec3f(4f, 5f, 0f), QuatF.IDENTITY, Vec3f.ONES),
                GizmoEditMode.TRANSLATE,
            )
            gizmoTarget.endEdit()
            assertEquals(3f, mount.localTransform.translation.x, 0.001f)
            assertEquals(5f, mount.localTransform.translation.y, 0.001f)

            val rotateTarget = SceneObjectGizmoTarget(prefabDoc, mount)
            rotateTarget.reset(GizmoEditMode.TRANSLATE)
            assertEquals(0f, mount.localTransform.translation.x, 0.001f)
            assertEquals(0f, mount.localTransform.translation.y, 0.001f)

            assertTrue(prefabDoc.history.undo())
            assertEquals(3f, mount.localTransform.translation.x, 0.001f)
            assertEquals(5f, mount.localTransform.translation.y, 0.001f)

            // Attaching VfxComponent activates the contextual VFX timeline in place.
            val clockTag = checkNotNull(SceneComponentData.encode(VfxComponent(), enabled = true))
            assertTrue(prefabDoc.edit(SceneEdit.Component(prefabDoc.root.address, VfxBranch.clockId, null, clockTag)))
            assertTrue(state.hasVfxTimeline)

            // BrokenOpRebindPicker collects persistent nodes for rebinding broken prefab operations.
            val targets = BrokenOpRebindPicker.collectTargets(prefabDoc.root)
            assertEquals(listOf("prefab", "Socket", "Mount"), targets.map { it.displayName })
            assertEquals(
                listOf(
                    emptyList(),
                    listOf(ScenePathSegment("Socket")),
                    listOf(ScenePathSegment("Socket"), ScenePathSegment("Mount"))
                ), targets.map { it.path })

            val brokenPrefab = ScenePrefab.of(
                ops = listOf(
                    PrefabOp.AddNode(name = "Mount"),
                    PrefabOp.SetPose(
                        listOf(ScenePathSegment("MissingNode")),
                        SceneTreeData.writePose(prefabDoc.root.localTransform)
                    ),
                ),
            )
            HollowIdePrefabDocument(brokenPrefab.bytes()).use { brokenDoc ->
                val diag = brokenDoc.diagnostics.single()
                assertEquals(PrefabDiagnosticKind.MISSING_TARGET_NODE, diag.kind)
                val target = BrokenOpRebindPicker.collectTargets(brokenDoc.root).single { it.displayName == "Mount" }
                assertTrue(brokenDoc.rebindBrokenOp(diag, target.path))
                assertTrue(brokenDoc.diagnostics.isEmpty())
            }
        }
    }
}
