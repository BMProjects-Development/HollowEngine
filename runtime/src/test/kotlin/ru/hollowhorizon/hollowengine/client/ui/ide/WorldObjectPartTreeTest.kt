package ru.hollowhorizon.hollowengine.client.ui.ide

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.Serializable
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelAssetScene
import ru.hollowhorizon.hollowengine.client.scene.mountModelFlow
import ru.hollowhorizon.hollowengine.client.models.renderModel
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.SceneComponentKey
import ru.hollowhorizon.hollowengine.client.scene.SceneDrawSystem
import ru.hollowhorizon.hollowengine.client.scene.testModelFlowResolver
import ru.hollowhorizon.hollowengine.client.sounds.SceneSounds
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfx
import ru.hollowhorizon.hollowengine.client.vfx.vfx
import ru.hollowhorizon.hollowengine.client.vfx.vfxOrNull
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.attachments.components.Model
import ru.hollowhorizon.hollowengine.common.models.MaterialSource
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.models.ModelRig
import ru.hollowhorizon.hollowengine.common.models.RigBone
import ru.hollowhorizon.hollowengine.common.scene.ComponentActivity
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import ru.hollowhorizon.hollowengine.common.vfx.VfxEffect
import java.util.*
import kotlin.test.*

class WorldObjectPartTreeTest {
    @Serializable
    private data class Marker(val label: String)

    companion object {
        private val descriptors = listOf(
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
                assertTrue(context.hasDraws)
                assertEquals(id, PartsReader().read(null, null, owner.components).roots.single().path.componentId)
                owner.setComponent(id, Marker("edited"))
                val frame = RenderFrame(isPreview = true)
                context.collect(frame, Matrix4f(), 1)
                owner.setEnabled(false)
                context.collect(frame, Matrix4f(), 2)
                owner.detach(id)
                other.detach(id)
                assertFalse(context.hasDraws)
            }
        }
        assertEquals(
            listOf("empty ACTIVE", "other ACTIVE", "draw edited 1", "draw second 1", "empty SUSPENDED",
                "draw second 2", "empty REMOVED", "other SUSPENDED", "other REMOVED"),
            events,
        )
    }

    @Test
    fun `effect collection uses the same playback state for several views`() {
        ClientSceneContext.registerSystem(VfxComponent::class, ::SceneVfx).use {
            val context = ClientSceneContext()
            Scene(context).use { scene ->
                val node = scene.create("effect")
                node.localTransform.translate(2f, 0f, 0f)
                val spec = VfxComponent(ownEffect = VfxEffect())
                val id = node.attach(spec)
                val system = checkNotNull(context.vfx)
                system.updatePreview(0.25f, null)
                val firstFrame = RenderFrame(isPreview = true)
                context.collect(firstFrame, Matrix4f())
                val first = firstFrame.vfxOrNull()!!.bindings.single()
                assertEquals(0.25f, first.instance.time, 0.001f)
                assertEquals(2f, first.placement.m30())

                val secondFrame = RenderFrame(isPreview = true)
                context.collect(secondFrame, Matrix4f().translate(5f, 0f, 0f))
                val second = secondFrame.vfxOrNull()!!.bindings.single()
                assertSame(first.instance, second.instance)
                assertEquals(0.25f, second.instance.time, 0.001f)
                assertEquals(7f, second.placement.m30())
                assertEquals(2f, first.placement.m30())

                node.setComponent(id, spec.copy(autoPlay = false))
                val pausedFrame = RenderFrame(isPreview = true)
                context.collect(pausedFrame, Matrix4f())
                assertTrue(pausedFrame.vfxOrNull()?.bindings.orEmpty().isEmpty())
                node.setComponent(id, spec)
                node.setEnabled(false)
                assertFalse(context.hasDraws)
                node.setEnabled(true)
                system.updatePreview(0.25f, null)
                val resumedFrame = RenderFrame(isPreview = true)
                context.collect(resumedFrame, Matrix4f())
                assertSame(first.instance, resumedFrame.vfxOrNull()!!.bindings.single().instance)
                node.detach(id)
                assertFalse(context.hasDraws)
            }
        }
    }

    @Test
    fun `root attachments are direct children even without a model`() {
        val sound = Sound()
        val vfx = VfxComponent()
        val parts = PartsReader().read(null, null, mapOf(UUID.randomUUID() to sound, UUID.randomUUID() to vfx))
        assertFalse(parts.loading)
        assertEquals(listOf(PartKind.COMPONENT, PartKind.COMPONENT), parts.roots.map { it.kind })
        for (row in parts.roots) {
            assertTrue(row.path.componentId != null)
            assertEquals(row.path, PartPath.decode(row.path.encode()))
            assertSame(row, parts.find(row.path))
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
            val parts = PartsReader().read(Model("test:models/branch.gltf"), instance, emptyMap())
            val root = parts.roots.single().children.single()
            assertEquals("parent", root.path.bone)
            assertEquals("joint", root.children.single().path.bone)
        }
    }

    @Test
    fun `rig effects belong to scene bones and stay separate from object level rows`() {
        val sound = Sound()
        val vfx = VfxComponent()
        val rig = ModelRig(attachments = listOf(sound), bones = mapOf("speaker" to RigBone(attachments = listOf(vfx))))
        val model = Model("test:models/speaker.gltf", rig)
        ClientSceneContext.registerSystem(Sound::class, ::SceneSounds).use {
            ClientSceneContext.registerSystem(VfxComponent::class, ::SceneVfx).use {
                renderModel(NodeDefinition(0, "speaker", mutableListOf(), TrsTransformF())).use { instance ->
                    instance.rig = rig
                    val bone = instance.sceneRoot.children.single()
                    assertEquals(sound, instance.sceneRoot.components.values.single())
                    assertEquals(vfx, bone.components.values.single())
                    assertTrue(instance.meshesOf(instance.nodes.single()).isEmpty())

                    val parts = PartsReader().read(model, instance, mapOf(UUID.randomUUID() to sound))
                    val rootSound = parts.roots.single { it.path.componentId != null }
                    val rigPart = parts.roots.single { it.kind == PartKind.MODEL }
                    assertNotEquals(rootSound.path.encode(), rigPart.children.first().path.encode())
                    val boneRow = rigPart.children.single { it.kind == PartKind.BONE }
                    assertEquals(vfx.id, boneRow.children.single().path.attachment)
                }
            }
        }
    }

    @Test
    fun `model components expand inline with native bone paths and scoped lookups`() {
        val modelDescriptorId = "test:scene_model".rl
        ComponentDescriptorRegistry.register(ComponentDescriptor(modelDescriptorId, Model::class, Model.serializer()))
        try {
            Scene(ClientSceneContext()).use { scene ->
                val worldRoot = scene.create("object")
                val rig1 = ModelRig(materials = mapOf("body_mat" to MaterialSource.Texture("test:textures/body.png".rl)))
                val model1 = Model("test:models/body.gltf", rig1)
                val model1Id = worldRoot.attach(model1)
                val mount1 = worldRoot.createModelMount("model1", model1Id)
                val asset1 = AssetModel(0, listOf(ModelAssetScene(listOf(NodeDefinition(0, "hand", mutableListOf(), TrsTransformF())))), emptySet())
                val attachment1 = mountModelFlow(MutableStateFlow(asset1), location = null, root = mount1)
                attachment1.rig = model1.rig
                val handBone = mount1.children.single()

                val rig2 = ModelRig(materials = mapOf("blade_mat" to MaterialSource.Texture("test:textures/blade.png".rl)))
                val model2 = Model("test:models/blade.gltf", rig2)
                val model2Id = handBone.attach(model2)
                val mount2 = handBone.createModelMount("model2", model2Id)
                val asset2 = AssetModel(0, listOf(ModelAssetScene(listOf(NodeDefinition(0, "blade", mutableListOf(), TrsTransformF())))), emptySet())
                val attachment2 = mountModelFlow(MutableStateFlow(asset2), location = null, root = mount2)
                attachment2.rig = model2.rig
                val bladeBone = mount2.children.single()

                val parts = PartsReader().read(
                    model = null,
                    instance = null,
                    components = worldRoot.components,
                    scene = worldRoot,
                ) { owner, binding, _ ->
                    when {
                        owner === worldRoot && binding == model1Id -> attachment1
                        owner === handBone && binding == model2Id -> attachment2
                        else -> null
                    }
                }

                assertTrue(parts.roots.none { it.kind == PartKind.MODEL })
                val rootComponent = parts.roots.single()
                assertEquals(PartKind.COMPONENT, rootComponent.kind)
                assertEquals(PartPath(componentId = model1Id), rootComponent.path)
                assertFalse(rootComponent.path.isRigPart)

                val handRow = rootComponent.children.single { it.kind == PartKind.BONE }
                assertEquals(PartPath(sceneAddress = handBone.address), handRow.path)

                val nestedComponent = handRow.children.single { it.kind == PartKind.COMPONENT }
                assertEquals(PartPath(componentId = model2Id, sceneAddress = handBone.address), nestedComponent.path)
                assertFalse(nestedComponent.path.isRigPart)
                assertNull(parts.modelFor(nestedComponent.path))

                val bladeRow = nestedComponent.children.single { it.kind == PartKind.BONE }
                assertEquals(PartPath(sceneAddress = bladeBone.address), bladeRow.path)

                val bodyMatRow = rootComponent.children.single { it.kind == PartKind.MATERIALS }.children.single()
                assertTrue(bodyMatRow.path.isRigPart)
                assertEquals(listOf("hand"), parts.bonesFor(bodyMatRow.path))
                assertEquals(listOf("body_mat"), parts.modelInfoFor(bodyMatRow.path).materials)
                assertEquals(model1, parts.modelFor(bodyMatRow.path))

                val bladeMatRow = nestedComponent.children.single { it.kind == PartKind.MATERIALS }.children.single()
                assertTrue(bladeMatRow.path.isRigPart)
                assertEquals(listOf("blade"), parts.bonesFor(bladeMatRow.path))
                assertEquals(listOf("blade_mat"), parts.modelInfoFor(bladeMatRow.path).materials)
                assertEquals(model2, parts.modelFor(bladeMatRow.path))
            }
        } finally {
            ComponentDescriptorRegistry.unregisterDescriptor(modelDescriptorId)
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
        fun actionsFor(targetPath: String, directory: Boolean) = provider.actions(object : HollowIdeProjectActionContext {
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
    fun `PartsReader walks arbitrary SceneObject hierarchies including root and nested SceneSource models`() {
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
                val root = scene.create("root")
                root.setSceneSource(SceneSource("test:models/root.gltf"))
                val rootMount = assertNotNull(ClientModelMount.ofRoot(root))

                val prop = root.create("prop")
                prop.setSceneSource(SceneSource("test:models/prop.gltf"))
                val propMount = assertNotNull(ClientModelMount.ofRoot(prop))
                val soundId = prop.attach(Sound(source = "minecraft:block.bell.use"))

                val parts = PartsReader().read(root) { owner, binding ->
                    when {
                        binding != null -> null
                        owner === root -> rootMount
                        owner === prop -> propMount
                        else -> null
                    }
                }

                val spineBone = root.children.single { it.name == "spine" }
                val barrelBone = prop.children.single { it.name == "barrel" }
                assertEquals(setOf("spine", "prop"), parts.roots.map { it.label }.toSet())
                val propRow = parts.roots.single { it.path.sceneAddress == prop.address }
                assertEquals(PartKind.SCENE_NODE, propRow.kind)
                assertEquals(setOf("barrel", componentLabel(Sound(source = "minecraft:block.bell.use"))), propRow.children.map { it.label }.toSet())
                assertNotNull(parts.find(PartPath(sceneAddress = spineBone.address)))
                assertNotNull(parts.find(PartPath(sceneAddress = barrelBone.address)))
                assertNotNull(parts.find(PartPath(componentId = soundId, sceneAddress = prop.address)))
            }
        } finally {
            testModelFlowResolver = null
            ModelPrefabImporter.invalidate()
        }
    }
}
