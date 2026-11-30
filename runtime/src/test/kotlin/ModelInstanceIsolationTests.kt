import ru.hollowhorizon.hollowengine.client.models.renderModelNode
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.internal.*
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimationPose
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.MontageLayer
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.models.internal.animator.applyAnimationPose
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ModelInstanceMaterials
import ru.hollowhorizon.hollowengine.client.models.internal.v2.poseChildren
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.ModelPoseDriver
import ru.hollowhorizon.hollowengine.client.scene.mountModelFlow
import ru.hollowhorizon.hollowengine.client.scene.testModelFlowResolver
import ru.hollowhorizon.hollowengine.client.ui.widgets.ModelViewerState
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.Animator
import ru.hollowhorizon.hollowengine.common.models.ClipAnimationLayerSpec
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.models.Mesh as MeshComponent
import ru.hollowhorizon.hollowengine.common.models.ModelArmature
import ru.hollowhorizon.hollowengine.common.models.Montage
import ru.hollowhorizon.hollowengine.common.models.MontageAssets
import ru.hollowhorizon.hollowengine.common.models.MontageBoneProperty
import ru.hollowhorizon.hollowengine.common.models.MontageBoneTrack
import ru.hollowhorizon.hollowengine.common.models.MontageLayerSpec
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.scene.Scene as ObjectScene
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxInterpolation
import ru.hollowhorizon.hollowengine.common.vfx.VfxKey
import ru.hollowhorizon.hollowengine.common.vfx.VfxTrackCurve
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelInstanceIsolationTests {
    private val meshDescriptor = ComponentDescriptor(
        "test:isolation_mesh".rl,
        MeshComponent::class,
        MeshComponent.serializer(),
        syncPolicy = ComponentSyncPolicy.SYNC,
    )
    private var registeredMesh = false
    private var registeredArmature = false

    @BeforeTest
    fun setUp() {
        if (ComponentDescriptorRegistry.descriptorOrNull(MeshComponent::class) == null) {
            ComponentDescriptorRegistry.register(meshDescriptor)
            registeredMesh = true
        }
        if (ComponentDescriptorRegistry.descriptorOrNull(ModelArmature::class) == null) {
            ComponentDescriptorRegistry.register(
                ComponentDescriptor(ModelArmature.TYPE_ID, ModelArmature::class, ModelArmature.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
            )
            registeredArmature = true
        }
    }

    @AfterTest
    fun tearDown() {
        if (registeredArmature) ComponentDescriptorRegistry.unregisterDescriptor(ModelArmature.TYPE_ID)
        if (registeredMesh) ComponentDescriptorRegistry.unregisterDescriptor(meshDescriptor.id)
    }
    @Test
    fun `moving the node carrying a model refreshes its render bounds before posing`() {
        val material = PbrMaterial()
        val mesh = Mesh(listOf(Primitive(positions = arrayOf(Vec3f.ZERO, Vec3f.ONES), material = material)), floatArrayOf())
        val bone = NodeDefinition(0, "bone", mutableListOf(), TrsTransformF().translate(2f, 0f, 0f), mesh)
        val model = Model(0, listOf(Scene(listOf(bone))), setOf(material))

        ObjectScene(ClientSceneContext()).use { scene ->
            val owner = scene.create("owner")
            mountModelFlow(MutableStateFlow(model), root = owner.create("model")).use { mount ->
                assertEquals(2f, mount.calculateBounds()?.min?.x)
                owner.localTransform.translate(9f, 0f, 0f)
                assertEquals(11f, mount.nodes.single().worldTransform.getTranslation().x)
                assertEquals(11f, mount.calculateBounds()?.min?.x)
                assertEquals(12f, mount.calculateBounds()?.max?.x)
            }
            assertFalse(owner.isRemoved)
        }
    }

    @Test
    fun `montage keeps its last visibility until another montage writes it`() {
        val mount = mountModelFlow(MutableStateFlow(modelWith(PbrMaterial(), floatArrayOf())))
        val driver = ModelPoseDriver()
        val node = mount.sceneRoot.children.single()
        val key = "test:montages/scene_visibility"
        MontageAssets.put(key, Montage(duration = 1f, bones = listOf(
            MontageBoneTrack("Root", MontageBoneProperty.VISIBLE, listOf(
                VfxTrackCurve(0, keys = listOf(VfxKey(0f, 0f), VfxKey(0.9f, 1f), VfxKey(1f, 0f)))
            )),
        )))
        fun at(tick: Long) = contextAt(tick.toFloat()).also { it.gameTicks = tick }
        val layer = MontageLayer(MontageLayerSpec(montage = key, fadeIn = 0f, fadeOut = 0f, startGameTime = 0))
        driver.animator.add(layer)
        driver.update(mount, at(0), frame = 0L)
        assertFalse(node.visible)
        assertTrue(node.isActive)

        node.visible = true
        assertTrue(node.visible)
        driver.update(mount, at(5), frame = 1L)
        assertFalse(node.visible)

        driver.update(mount, at(19), frame = 2L)
        assertTrue(node.visible)
        driver.update(mount, at(22), frame = 3L)
        driver.update(mount, at(24), frame = 4L)
        assertFalse(node.visible)

        val show = "$key/show"
        MontageAssets.put(show, Montage(duration = 1f, bones = listOf(
            MontageBoneTrack("Root", MontageBoneProperty.VISIBLE, listOf(
                VfxTrackCurve(0, keys = listOf(VfxKey(0f, 1f)))
            )),
        )))
        driver.animator.add(MontageLayer(MontageLayerSpec(montage = show, fadeIn = 0f, fadeOut = 0f)))
        driver.update(mount, at(26), frame = 5L)
        assertTrue(node.visible)
        mount.close()
    }

    @Test
    fun `settled rendered model follows an external parent transform`() {
        ObjectScene(ClientSceneContext()).use { scene ->
            val parent = scene.create("parent")
            val mount = mountModelFlow(MutableStateFlow(modelWith(PbrMaterial(), floatArrayOf())), root = parent.create("model"))
            val driver = ModelPoseDriver()
            driver.update(mount, contextAt(0f), frame = 0L)
            val node = mount.findNode("Root")!!

            parent.localTransform.translate(4f, 0f, 0f)
            driver.update(mount, contextAt(1f), frame = 1L)

            assertEquals(4f, node.worldTransform.getTranslation().x)
            mount.close()
        }
    }

    @Test
    fun `removed model scene is not recreated by resource updates`() {
        val flow = MutableStateFlow(modelWith(PbrMaterial(), floatArrayOf()))
        val mount = mountModelFlow(flow)
        val driver = ModelPoseDriver()
        val root = mount.sceneRoot
        driver.update(mount, contextAt(0f), frame = 0L)
        root.remove()
        flow.value = modelWith(PbrMaterial(), floatArrayOf())

        driver.update(mount, contextAt(1f), frame = 1L)
        mount.ensureReady()

        assertTrue(root.isRemoved)
        assertNull(mount.findNode("Root"))
        mount.close()
    }

    @Test
    fun `model tree toggles a child's local visibility while its parent is hidden`() {
        val model = "test:models/visibility.gltf"
        val previousResolver = testModelFlowResolver
        testModelFlowResolver = { path -> if (path == model) MutableStateFlow(Model.EMPTY) else null }
        try {
            val viewer = ModelViewerState(model)
            viewer.mount.use { mount ->
                val parent = mount.sceneRoot.create("parent")
                val child = parent.create("child")

                viewer.toggleNodeVisibility(parent)
                viewer.toggleNodeVisibility(child)
                viewer.toggleNodeVisibility(parent)
                assertTrue(parent.visible)
                assertFalse(child.visible)

                viewer.toggleNodeVisibility(child)
                assertTrue(child.visible)
            }
        } finally {
            testModelFlowResolver = previousResolver
        }
    }

    @Test
    fun `scene activity and removal update model node hierarchy and appearance`() {
        val child = NodeDefinition(1, "child", mutableListOf(), TrsTransformF())
        val parent = NodeDefinition(0, "parent", mutableListOf(child), TrsTransformF())
        child.parent = parent
        val attachment = mountModelFlow(MutableStateFlow(Model(0, listOf(Scene(listOf(parent))), emptySet())))
        val parentNode = attachment.findNode("parent")!!
        val childNode = attachment.findNode("child")!!
        assertEquals(listOf(childNode), parentNode.poseChildren)

        parentNode.visible = false
        assertFalse(childNode.visible)
        assertTrue(childNode.isActive)
        childNode.visible = false
        parentNode.visible = true
        assertFalse(childNode.visible)
        childNode.visible = true
        assertTrue(childNode.visible)

        val before = attachment.appearanceVersion
        childNode.setEnabled(false)
        assertFalse(childNode.isActive)
        assertTrue(attachment.appearanceVersion > before)

        childNode.setEnabled(true)
        assertTrue(childNode.isActive)

        childNode.remove()
        assertTrue(parentNode.poseChildren.isEmpty())
        assertNull(attachment.findNode("child"))
        attachment.close()
    }

    @Test
    fun `nested model scene survives parent asset rebuilds`() {
        val swordAsset = Model(0, listOf(Scene(listOf(NodeDefinition(0, "blade", mutableListOf(), TrsTransformF())))), emptySet())
        val swordLoc = "test:models/sword_nested.gltf"
        testModelFlowResolver = { loc -> if (loc == swordLoc) MutableStateFlow(swordAsset) else null }
        try {
            fun model(offset: Float): Model {
                val hand = NodeDefinition(1, "hand", mutableListOf(), TrsTransformF())
                val pivot = NodeDefinition(0, null, mutableListOf(hand), TrsTransformF().translate(offset, 0f, 0f)).also {
                    it.isSynthetic = true
                    hand.parent = it
                }
                return Model(0, listOf(Scene(listOf(pivot))), emptySet())
            }
            val flow = MutableStateFlow(model(1f))
            val attachment = mountModelFlow(flow)
            val hand = attachment.findNode("hand")!!
            val nestedRoot = hand.create("sword").apply {
                setSceneSource(SceneSource(swordLoc))
            }
            val first = ClientModelMount.ofRoot(nestedRoot)!!
            assertSame(hand, nestedRoot.physicalParent)
            first.transform.translate(0f, 1f, 0f)
            val addition = nestedRoot.create("added")
            attachment.sceneInstance.resetPose()
            hand.localTransform.translate(0f, 2f, 0f)
            attachment.sceneInstance.applyAuthoredConstraints()

            assertSame(hand, attachment.findNode("hand"))
            assertSame(first, ClientModelMount.ofRoot(nestedRoot))
            assertEquals(3f, nestedRoot.worldTransform.getTranslation().y)
            assertSame(nestedRoot.worldTransform, first.globalMatrix)

            flow.value = model(3f)

            attachment.ensureReady()

            val afterReload = ClientModelMount.ofRoot(attachment.findNode("hand")!!.children.single { it === nestedRoot })!!
            assertSame(first, afterReload)
            assertSame(nestedRoot, afterReload.sceneRoot)
            assertTrue(addition in nestedRoot.children)

            attachment.findNode("hand")!!.remove()
            assertTrue(nestedRoot.isRemoved)
            assertNull(attachment.findNode("hand"))
            attachment.close()
        } finally {
            testModelFlowResolver = null
        }
    }

    @Test
    fun `rendered model uses scene transforms and preserves additions through reload`() {
        fun model(offset: Float): Model {
            val hand = NodeDefinition(1, "hand", mutableListOf(), TrsTransformF())
            val pivot = NodeDefinition(0, null, mutableListOf(hand), TrsTransformF().translate(offset, 0f, 0f)).also {
                it.isSynthetic = true
                hand.parent = it
            }
            return Model(0, listOf(Scene(listOf(pivot))), emptySet())
        }
        val flow = MutableStateFlow(model(2f))
        val mount = mountModelFlow(flow)
        val driver = ModelPoseDriver()
        val root = mount.sceneRoot
        val hand = root.scene.resolve(root.address.copy(importedPath = listOf(ScenePathSegment("hand"))))!!
        val sword = hand.create("sword")
        val node = mount.findNode("hand")!!
        assertSame(hand, node)

        driver.update(mount, contextAt(0f), frame = 0L)
        hand.localTransform.translate(0f, 3f, 0f)
        driver.update(mount, contextAt(1f), frame = 1L)
        assertEquals(Vec3f(2f, 3f, 0f), node.worldTransform.getTranslation())
        hand.setEnabled(false)
        driver.update(mount, contextAt(2f), frame = 2L)
        assertFalse(node.isActive)
        hand.setEnabled(true)

        flow.value = model(5f)
        driver.update(mount, contextAt(3f), frame = 3L)
        assertSame(hand, root.scene.resolve(hand.address))
        assertSame(sword, hand.children.single())
        assertSame(hand, mount.findNode("hand"))
        assertEquals(5f, mount.findNode("hand")!!.worldTransform.getTranslation().x)
        mount.close()
    }

    @Test
    fun `material changes stay inside one model instance`() {
        val sourceMaterial = PbrMaterial(texture = ModelTexture.of("test:source".rl))
        val model = modelWith(sourceMaterial, floatArrayOf())
        val first = ModelInstanceMaterials(model)
        val second = ModelInstanceMaterials(model)

        first.values.single().texture = ModelTexture.of("test:replacement".rl)

        assertNotSame(sourceMaterial, first.values.single())
        assertEquals(ModelTexture.of("test:source".rl), sourceMaterial.texture)
        assertEquals(ModelTexture.of("test:source".rl), second.values.single().texture)
    }

    @Test
    fun `morph weights stay inside one runtime node`() {
        val sourceWeights = floatArrayOf(0.25f, 0.75f)
        val definition = modelWith(PbrMaterial(), sourceWeights).scenes.single().nodes.single()
        val first = renderModelNode(definition)
        val second = renderModelNode(definition)
        val firstTarget = PoseTarget(mapOf(definition.index to first), emptyMap())
        val secondTarget = PoseTarget(mapOf(definition.index to second), emptyMap())
        val pose = AnimationPose().apply {
            bone(definition.index).weights = floatArrayOf(1f, 0f)
        }

        applyAnimationPose(
            pose = pose,
            target = firstTarget,
            blendMode = LayerBlendMode.Override,
            weight = 1f,
        )

        assertContentEquals(floatArrayOf(1f, 0f), firstTarget.morphWeights(definition.index))
        assertContentEquals(sourceWeights, secondTarget.morphWeights(definition.index))
        assertContentEquals(sourceWeights, definition.mesh!!.primitives.single().weights)
    }

    @Test
    fun `skin poses keep joint matrices per instance and reuse their storage`() {
        val skin = Skin(listOf(0), arrayOf<Mat4f>(MutableMat4f().translate(Vec3f(-1f, 0f, 0f))))
        val definition = NodeDefinition(0, "joint", mutableListOf(), TrsTransformF())
        val firstJoint = renderModelNode(definition)
        val secondJoint = renderModelNode(definition)
        firstJoint.localTransform.translate(5f, 0f, 0f)
        secondJoint.localTransform.translate(9f, 0f, 0f)
        val root = MutableMat4f().translate(Vec3f(2f, 0f, 0f))
        val first = skin.pose()
        val second = skin.pose()

        val firstMatrices = first.compute(root, mapOf(0 to firstJoint))
        val firstMatrix = firstMatrices[0]
        val secondMatrices = second.compute(root, mapOf(0 to secondJoint))
        assertNotSame(firstMatrices, secondMatrices)
        assertNotSame(firstMatrix, secondMatrices[0])
        assertEquals(2f, firstMatrix.m30)
        assertEquals(6f, secondMatrices[0].m30)

        firstJoint.localTransform.translate(2f, 0f, 0f)
        assertSame(firstMatrices, first.compute(root, mapOf(0 to firstJoint)))
        assertSame(firstMatrix, firstMatrices[0])
        assertEquals(4f, firstMatrix.m30)
        assertEquals(6f, secondMatrices[0].m30)
    }

    @Test
    fun `model animation advances once per render frame`() {
        val animation = AnimationClip(name = "clock", nodes = emptyMap(), duration = 10f)
        val model = Model(
            scene = 0,
            scenes = listOf(
                Scene(
                    listOf(
                        NodeDefinition(
                            index = 0,
                            name = "Root",
                            children = mutableListOf(),
                            transform = TrsTransformF(),
                        )
                    )
                )
            ),
            materials = emptySet(),
            animations = listOf(animation),
        )
        val mount = mountModelFlow(MutableStateFlow(model))
        val driver = ModelPoseDriver()
        driver.animator.configure(
            Animator(
                layers = listOf(
                    ClipAnimationLayerSpec(
                        id = "clock",
                        animation = animation.name,
                        playMode = AnimationPlayMode.Loop,
                    )
                )
            )
        )

        val step = 20f / 60f
        repeat(31) { frame -> driver.update(mount, contextAt(frame * step), frame = frame.toLong()) }
        val halfway = driver.animator.layerTime("clock")!!

        driver.update(mount, contextAt(60f), frame = 30L)

        driver.update(mount, contextAt(30 * step), frame = 31L)

        assertEquals(0.5f, halfway, 0.0001f)
        assertEquals(halfway, driver.animator.layerTime("clock")!!, 0.0001f)
        mount.close()
    }

    @Test
    fun `settled model rebuilds when its resource changes`() {
        val original = modelWith(PbrMaterial(), floatArrayOf())
        val replacement = modelWith(PbrMaterial(), floatArrayOf())
        val flow = MutableStateFlow(original)
        val mount = mountModelFlow(flow)
        val driver = ModelPoseDriver()
        driver.update(mount, contextAt(0f), frame = 0L)

        flow.value = replacement
        driver.update(mount, contextAt(1f), frame = 1L)

        assertSame(replacement, mount.model)
        mount.close()
    }

    private fun contextAt(ticks: Float) = AnimatorEvaluationContext().also { it.time = ticks }

    private fun modelWith(material: PbrMaterial, morphWeights: FloatArray): Model {
        val primitive = Primitive(
            material = material,
            morphTargets = List(morphWeights.size) { emptyMap() },
            weights = morphWeights.copyOf(),
        )
        val node = NodeDefinition(
            index = 0,
            name = "Root",
            children = mutableListOf(),
            transform = TrsTransformF(),
            mesh = Mesh(listOf(primitive), morphWeights.copyOf()),
        )
        return Model(
            scene = 0,
            scenes = listOf(Scene(listOf(node))),
            materials = setOf(material),
        )
    }
}
