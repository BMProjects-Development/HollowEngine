import androidx.compose.runtime.SideEffect
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.internal.*
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.common.scene.TestComponentTypes
import ru.hollowhorizon.hollowengine.client.models.internal.v2.poseChildren
import ru.hollowhorizon.hollowengine.client.models.renderModelNode
import ru.hollowhorizon.hollowengine.client.scene.*
import ru.hollowhorizon.hollowengine.client.ui.HollowUiSurface
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorSelection
import ru.hollowhorizon.hollowengine.client.ui.inspector.InspectorTarget
import ru.hollowhorizon.hollowengine.client.ui.inspector.PublishInspector
import ru.hollowhorizon.hollowengine.client.ui.widgets.ModelViewerInfo
import ru.hollowhorizon.hollowengine.client.ui.widgets.ModelViewerState
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.pose.NodePoseDriver
import ru.hollowhorizon.hollowengine.common.scene.SceneSource
import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.utils.math.Mat4f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.*
import ru.hollowhorizon.hollowengine.common.models.Mesh as MeshComponent
import ru.hollowhorizon.hollowengine.common.scene.Scene as ObjectScene

class ModelInstanceIsolationTests {
    private val meshId = "test:isolation_mesh".rl
    private val types = TestComponentTypes()
    private var registeredMesh = false
    private var registeredArmature = false

    @BeforeTest
    fun setUp() {
        types.register(MaterialInstance::class)
        if (ComponentRegistry.ofOrNull(MeshComponent::class) == null) {
            ComponentRegistry.register(meshId, MeshComponent::class, synced = true)
            registeredMesh = true
        }
        if (ComponentRegistry.ofOrNull(ModelArmature::class) == null) {
            ComponentRegistry.register(ModelArmature.TYPE_ID, ModelArmature::class, synced = true)
            registeredArmature = true
        }
    }

    @AfterTest
    fun tearDown() {
        types.close()
        if (registeredArmature) ComponentRegistry.unregister(ModelArmature.TYPE_ID)
        if (registeredMesh) ComponentRegistry.unregister(meshId)
    }

    @Test
    fun `moving the node carrying a model refreshes its render bounds before posing`() {
        val material = PbrMaterial()
        val mesh =
            Mesh(listOf(Primitive(positions = arrayOf(Vec3f.ZERO, Vec3f.ONES), material = material)), floatArrayOf())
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
    fun `animation drives node visibility transiently and restores the initial switch when the clip ends`() {
        val mount = mountModelFlow(MutableStateFlow(modelWith(PbrMaterial(), floatArrayOf())))
        val driver = NodePoseDriver()
        val node = mount.sceneRoot.children.single()
        val key = "test:animations/scene_visibility"
        AnimationAssets.put(
            key, AnimationAsset(
                duration = 1f, nodes = listOf(
                    NodeAnimationTrack(
                        "Root", NodeTrackProperty.ENABLED, listOf(
                            TrackCurve(0, keys = listOf(CurveKey(0f, 0f), CurveKey(0.9f, 1f), CurveKey(1f, 0f)))
                        )
                    ),
                )
            )
        )
        fun at(tick: Long) = contextAt(tick.toFloat()).also { it.gameTicks = tick }
        val layer = ClipLayer(
            ClipAnimationLayerSpec(
                animation = key,
                playMode = AnimationPlayMode.Once,
                fadeIn = 0f,
                fadeOut = 0f,
                startGameTime = 0
            )
        )
        driver.animator.add(layer)
        driver.update(mount, at(0), frame = 0L)
        assertFalse(node.enabled)
        assertFalse(node.isActive)

        node.enabled = true
        assertTrue(node.enabled)
        driver.update(mount, at(5), frame = 1L)
        assertFalse(node.enabled)

        driver.update(mount, at(19), frame = 2L)
        assertTrue(node.enabled)
        driver.update(mount, at(22), frame = 3L)
        driver.update(mount, at(24), frame = 4L)
        assertTrue(node.enabled)

        val holdLayer = ClipLayer(
            ClipAnimationLayerSpec(
                animation = key,
                playMode = AnimationPlayMode.ClampForever,
                fadeIn = 0f,
                fadeOut = 0f,
                startGameTime = 0
            )
        )
        driver.animator.add(holdLayer)
        driver.update(mount, at(26), frame = 5L)
        assertFalse(node.enabled)

        driver.animator.remove(holdLayer.id)
        driver.update(mount, at(27), frame = 6L)
        assertTrue(node.enabled)
        mount.close()
    }

    @Test
    fun `settled rendered model follows an external parent transform`() {
        ObjectScene(ClientSceneContext()).use { scene ->
            val parent = scene.create("parent")
            val mount = mountModelFlow(
                MutableStateFlow(modelWith(PbrMaterial(), floatArrayOf())),
                root = parent.create("model")
            )
            val driver = NodePoseDriver()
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
        val driver = NodePoseDriver()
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
    fun `an already open inspector follows model loading and replacement without reselecting it`() {
        val source = "test:models/inspection.gltf"
        val flow = MutableStateFlow(Model.EMPTY)
        val previous = testModelFlowResolver
        testModelFlowResolver = { path -> flow.takeIf { path == source } }
        try {
            val viewer = ModelViewerState(source)
            viewer.mount.use {
                HollowUiSurface().use { surface ->
                    lateinit var shown: ModelViewerInfo
                    surface.setContent {
                        val info = viewer.collectInfo()
                        PublishInspector(source, Unit) {
                            InspectorTarget(source, source) {
                                val current = info.value
                                SideEffect { shown = current }
                            }
                        }
                        InspectorSelection.current?.takeIf { it.id == source }?.content?.invoke()
                    }
                    var tick = 0L
                    fun frames() = repeat(4) { surface.frame(400f, 250f, -1f, -1f, ++tick * 16_000_000L) }
                    frames()
                    val target = assertNotNull(InspectorSelection.current)
                    assertEquals(0, shown.nodeCount)
                    val material = PbrMaterial()
                    val primitive = Primitive(
                        positions = arrayOf(Vec3f.ZERO, Vec3f.X_AXIS, Vec3f.Y_AXIS), material = material,
                        morphTargets = listOf(emptyMap()), weights = floatArrayOf(0f),
                    )
                    val bone = NodeDefinition(0, "root", mutableListOf(), TrsTransformF(), Mesh(listOf(primitive), floatArrayOf(0f)))
                    flow.value = Model(
                        0, listOf(Scene(listOf(bone))), setOf(material),
                        listOf(AnimationClip(name = "idle", nodes = emptyMap(), duration = 1f)),
                    )
                    frames()
                    assertSame(target, InspectorSelection.current)
                    assertEquals(1, shown.nodeCount)
                    assertEquals(1, shown.triangles)
                    assertEquals(1, shown.shapekeys)
                    assertEquals(listOf("idle"), shown.animations.map { it.name })
                    flow.value = modelWith(material, floatArrayOf())
                    frames()
                    assertSame(flow.value, shown.model)
                    assertEquals(0, shown.shapekeys)
                    assertTrue(shown.animations.isEmpty())
                }
            }
        } finally {
            InspectorSelection.release(source)
            testModelFlowResolver = previous
        }
    }

    @Test
    fun `retiring a preview releases its old material instances without closing a reopened model`() {
        val source = "test:models/reopen.gltf"
        val flow = MutableStateFlow(modelWith(PbrMaterial(name = "skin"), floatArrayOf()))
        val previous = testModelFlowResolver
        testModelFlowResolver = { path -> flow.takeIf { path == source } }
        try {
            ModelViewerState(source).use { viewer ->
                val old = viewer.mount.sceneRoot
                assertTrue(old.components.values.any { it is MaterialInstance })
                val detached = viewer.detach()
                assertNull(viewer.mountedRoot)
                val reopened = viewer.mount.sceneRoot
                detached.close()
                assertTrue(old.scene.isClosed)
                assertNull(ClientModelMount.ofRoot(old))
                assertSame(viewer.mount, ClientModelMount.ofRoot(reopened))
                assertTrue(reopened.components.values.any { it is MaterialInstance })
                assertFalse(reopened.scene.isClosed)
            }
        } finally {
            testModelFlowResolver = previous
        }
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
                assertTrue(parent.isVisible)
                assertFalse(child.isVisible)

                viewer.toggleNodeVisibility(child)
                assertTrue(child.isVisible)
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

        parentNode.isVisible = false
        assertFalse(childNode.isVisible)
        assertTrue(childNode.isActive)
        childNode.isVisible = false
        parentNode.isVisible = true
        assertFalse(childNode.isVisible)
        childNode.isVisible = true
        assertTrue(childNode.isVisible)

        val before = attachment.appearanceVersion
        childNode.enabled = false
        assertFalse(childNode.isActive)
        assertTrue(attachment.appearanceVersion > before)

        childNode.enabled = true
        assertTrue(childNode.isActive)

        childNode.remove()
        assertTrue(parentNode.poseChildren.isEmpty())
        assertNull(attachment.findNode("child"))
        attachment.close()
    }

    @Test
    fun `nested model scene survives parent asset rebuilds`() {
        val swordAsset =
            Model(0, listOf(Scene(listOf(NodeDefinition(0, "blade", mutableListOf(), TrsTransformF())))), emptySet())
        val swordLoc = "test:models/sword_nested.gltf"
        testModelFlowResolver = { loc -> if (loc == swordLoc) MutableStateFlow(swordAsset) else null }
        try {
            fun model(offset: Float): Model {
                val hand = NodeDefinition(1, "hand", mutableListOf(), TrsTransformF())
                val pivot =
                    NodeDefinition(0, null, mutableListOf(hand), TrsTransformF().translate(offset, 0f, 0f)).also {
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

            val afterReload =
                ClientModelMount.ofRoot(attachment.findNode("hand")!!.children.single { it === nestedRoot })!!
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
        val driver = NodePoseDriver()
        val root = mount.sceneRoot
        val hand = root.scene.resolve(root.address.child("hand"))!!
        val sword = hand.create("sword")
        val node = mount.findNode("hand")!!
        assertSame(hand, node)

        driver.update(mount, contextAt(0f), frame = 0L)
        hand.localTransform.translate(0f, 3f, 0f)
        driver.update(mount, contextAt(1f), frame = 1L)
        assertEquals(Vec3f(2f, 3f, 0f), node.worldTransform.getTranslation())
        hand.enabled = false
        driver.update(mount, contextAt(2f), frame = 2L)
        assertFalse(node.isActive)
        hand.enabled = true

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
        mountModelFlow(MutableStateFlow(model)).use { first ->
            mountModelFlow(MutableStateFlow(model)).use { second ->
                val id = model.materialId(sourceMaterial)
                val instance = assertIs<MaterialInstance>(first.sceneRoot.component(id))
                val other = assertIs<MaterialInstance>(second.sceneRoot.component(id))
                assertNotSame(instance, other)
                instance.material = instance.material.copy(textures = mapOf("Albedo" to TextureSource.Asset("test:replacement")))
                assertEquals(TextureSource.Asset("test:source"), other.material.textures["Albedo"])
                assertEquals(ModelTexture.of("test:source".rl), sourceMaterial.texture)
            }
        }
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
        val driver = NodePoseDriver()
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
        val driver = NodePoseDriver()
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
