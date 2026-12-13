package ru.hollowhorizon.hollowengine.common.models

import kotlinx.coroutines.flow.MutableStateFlow
import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ClipLayer
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.mountModelFlow
import ru.hollowhorizon.hollowengine.client.scene.testModelFlowResolver
import ru.hollowhorizon.hollowengine.client.scene.update
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.NodePoseDriver
import ru.hollowhorizon.hollowengine.common.sounds.LowPassFilter
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxPlaneSpec
import java.util.*
import kotlin.test.*
import ru.hollowhorizon.hollowengine.client.models.internal.Mesh as AssetMesh
import ru.hollowhorizon.hollowengine.client.models.internal.Model as AssetModel
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

class MontageScenePlayerTest {
    private val namespace = "test_montage"
    private val storedPrefabs = LinkedHashMap<ResourceLocation, ScenePrefab>()
    private val prefabSource = object : PrefabSource {
        override val namespace: String = this@MontageScenePlayerTest.namespace
        override fun list(): List<ResourceLocation> = storedPrefabs.keys.toList()
        override fun read(id: ResourceLocation): ScenePrefab? = storedPrefabs[id]
    }
    private val descriptors = listOf(
        ComponentDescriptor(
            "test:montage_sound".rl, Sound::class, Sound.serializer(), syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:montage_collider".rl, Collider::class, Collider.serializer(), syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:montage_vfx".rl, VfxPlaneSpec::class, VfxPlaneSpec.serializer(), syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:montage_ik".rl, IkChain::class, IkChain.serializer(), syncPolicy = ComponentSyncPolicy.SYNC
        ),
    )
    private val registeredDescriptors = ArrayList<ResourceLocation>()

    @BeforeTest
    fun setUp() {
        val all = descriptors + ComponentDescriptor(
            ModelArmature.TYPE_ID,
            ModelArmature::class,
            ModelArmature.serializer(),
            syncPolicy = ComponentSyncPolicy.SYNC,
        )
        for (descriptor in all) {
            if (ComponentDescriptorRegistry.descriptorOrNull(descriptor.id) == null && ComponentDescriptorRegistry.descriptorOrNull(
                    descriptor.value
                ) == null
            ) {
                ComponentDescriptorRegistry.register(descriptor)
                registeredDescriptors += descriptor.id
            }
        }
        ScenePrefabs.register(prefabSource)
    }

    @AfterTest
    fun tearDown() {
        testModelFlowResolver = null
        ModelPrefabImporter.invalidate()
        ScenePrefabs.unregister(namespace)
        storedPrefabs.clear()
        registeredDescriptors.forEach(ComponentDescriptorRegistry::unregisterDescriptor)
        registeredDescriptors.clear()
    }

    @Test
    fun `non-persistent created nodes are standard SceneObject children ignored by saves, prefabs, and unrelated syncs`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            hand.localTransform.translate(1f, 0f, 0f)
            var saveEvents = 0
            scene.onChanged.register { if (it.persistent) saveEvents++ }
            val baselineSave = SceneTreeData.write(root, syncOnly = false)
            val baselinePrefab = ScenePrefab.capture(root)

            val pivotId = UUID.randomUUID()
            val tipId = UUID.randomUUID()
            val handPath = listOf(ScenePathSegment("hand"))
            val pivotPath = handPath + ScenePathSegment("pivot")
            val asset = AnimationAsset(
                duration = 2f,
                sceneOps = listOf(
                    AnimationSceneOp(
                        PrefabOp.AddNode(
                            parent = handPath,
                            name = "pivot",
                            pose = SceneTreeData.writePose(TrsTransformF().translate(2f, 0.5f, 0f)),
                            id = pivotId,
                        ),
                    ),
                    AnimationSceneOp(
                        PrefabOp.AddNode(
                            parent = pivotPath,
                            name = "tip",
                            pose = SceneTreeData.writePose(TrsTransformF().translate(0f, 1f, 0f)),
                            id = tipId,
                        ),
                    ),
                ),
            )

            val player = AnimationScenePlayer()
            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 0f, weight = 1f)))
            assertTrue(player.isActive)

            val resolvedPivot = root.resolveAddress(SceneAddress.self("hand", "pivot"))
            val resolvedTip = root.resolveAddress(SceneAddress.self("hand", "pivot", "tip"))
            assertNotNull(resolvedPivot)
            assertNotNull(resolvedTip)
            assertFalse(resolvedPivot.isPersistent)
            assertFalse(resolvedTip.isPersistent)
            assertSame(resolvedPivot, hand.children.single())
            assertSame(resolvedTip, resolvedPivot.children.single())
            assertSame(resolvedPivot, scene.resolve(resolvedPivot.address))
            assertEquals(Vec3f(2f, 0.5f, 0f), resolvedPivot.localTransform.translation)
            assertEquals(Vec3f(3f, 1.5f, 0f), resolvedTip.worldTransform.getTranslation())

            assertEquals(0, saveEvents)
            assertEquals(baselineSave, SceneTreeData.write(root, syncOnly = false))
            assertSamePrefab(baselinePrefab, ScenePrefab.capture(root))

            SceneTreeData.apply(root, baselineSave, syncOnly = true)
            assertFalse(resolvedPivot.isRemoved)
            assertFalse(resolvedTip.isRemoved)
            assertEquals(0, saveEvents)

            player.apply(root, target = null, moments = emptyList())
            assertFalse(player.isActive)
            assertNull(root.resolveAddress(SceneAddress.self("hand", "pivot")))
            assertTrue(resolvedPivot.isRemoved)
            assertTrue(resolvedTip.isRemoved)
            assertEquals(0, saveEvents)

            player.apply(root, null, listOf(AnimationMoment(asset, time = 0f, weight = 1f)))
            assertTrue(player.isActive)
            val other = AnimationScenePlayer()
            val otherRoot = scene.create("other")
            otherRoot.create("hand")
            other.apply(otherRoot, null, listOf(AnimationMoment(asset, time = 0f, weight = 1f)))
            val otherTip = assertNotNull(otherRoot.resolveAddress(SceneAddress.self("hand", "pivot", "tip")))
            root.remove()
            assertFalse(player.isActive)
            assertFalse(otherTip.isRemoved)
            other.clear()
            assertTrue(otherTip.isRemoved)
        }
    }

    @Test
    fun `sceneOp windows manage sound, vfx, collider and mounted model with driven tracks and zero revision noise`() {
        val cupModel = singleBoneModel("cup_mesh")
        testModelFlowResolver = { id -> if (id == "test:models/cup.gltf") MutableStateFlow(cupModel) else null }

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            var saveEvents = 0
            scene.onChanged.register { if (it.persistent) saveEvents++ }

            val handPath = listOf(ScenePathSegment("hand"))
            val soundId = UUID.randomUUID()
            val vfxId = UUID.randomUUID()
            val colliderId = UUID.randomUUID()
            val cupNodeId = UUID.randomUUID()

            val soundSpec = Sound(
                source = "minecraft:block.beacon.ambient",
                playback = SoundPlayback(filters = listOf(LowPassFilter(cutoff = 1000f))),
            )
            val asset = AnimationAsset(
                duration = 4f,
                sceneOps = listOf(
                    AnimationSceneOp(
                        PrefabOp.SetComponent(
                            handPath, soundId, checkNotNull(SceneComponentData.encode(soundSpec, enabled = true))
                        ),
                        windows = listOf(AnimationWindow(1f, 2f)),
                    ),
                    AnimationSceneOp(
                        PrefabOp.SetComponent(
                            handPath, vfxId, checkNotNull(SceneComponentData.encode(VfxPlaneSpec(), enabled = true))
                        ),
                        windows = listOf(AnimationWindow(1f, 2f)),
                    ),
                    AnimationSceneOp(
                        PrefabOp.SetComponent(
                            handPath,
                            colliderId,
                            checkNotNull(SceneComponentData.encode(Collider(id = "hit"), enabled = true))
                        ),
                        windows = listOf(AnimationWindow(1f, 2f)),
                    ),
                    AnimationSceneOp(
                        PrefabOp.AddNode(
                            parent = handPath, name = "cup", source = "test:models/cup.gltf", id = cupNodeId
                        ),
                        windows = listOf(AnimationWindow(1f, 2f)),
                    ),
                ),
                properties = listOf(
                    PropertyAnimationTrack(
                        target = SceneAddress.self(handPath),
                        componentId = soundId,
                        property = "playback.volume",
                        curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 0.25f, CurveInterpolation.LINEAR)))),
                    ),
                    PropertyAnimationTrack(
                        target = SceneAddress.self(handPath),
                        componentId = soundId,
                        property = "playback.filters.0.cutoff",
                        curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 400f, CurveInterpolation.LINEAR)))),
                    ),
                ),
            )

            val player = AnimationScenePlayer()

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 0.5f, weight = 1f)))
            assertTrue(hand.components.isEmpty())
            assertTrue(hand.children.isEmpty())

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 1.5f, weight = 1f)))
            val activeSound = hand.components.values.filterIsInstance<Sound>().single()
            assertEquals(0.25f, activeSound.playback.volume, 1e-5f)
            assertEquals(400f, (activeSound.playback.filters.single() as LowPassFilter).cutoff, 1e-5f)
            assertEquals(1, hand.components.values.filterIsInstance<VfxPlaneSpec>().size)
            assertEquals(1, hand.components.values.filterIsInstance<Collider>().size)
            val modelHolder = hand.children.single { !it.isPersistent }
            assertEquals(SceneSource("test:models/cup.gltf"), modelHolder.sceneSource)
            assertEquals(ModelArmature("test:models/cup.gltf"), modelHolder.component(ModelArmature.COMPONENT_ID))
            assertTrue(hand.persistedComponents().isEmpty())

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 3f, weight = 1f)))
            assertTrue(hand.components.isEmpty())
            assertTrue(modelHolder.isRemoved)

            player.apply(root, target = null, moments = emptyList())
            assertTrue(hand.components.isEmpty())
            assertTrue(hand.children.isEmpty())
            assertEquals(0, saveEvents)
        }
    }

    @Test
    fun `component tracks blend from the current value and leave the last write on stop`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            val handPath = listOf(ScenePathSegment("hand"))
            val chainId = UUID.randomUUID()
            val soundId = UUID.randomUUID()
            val savedChain = IkChain(bones = 2, weight = AnimationExpression("0.2"))
            val savedSound = Sound(playback = SoundPlayback(volume = 0.2f))
            hand.attach(savedChain, chainId)
            hand.attach(savedSound, soundId)

            var saveEvents = 0
            scene.onChanged.register { if (it.persistent) saveEvents++ }
            val savedBefore = SceneTreeData.write(root, syncOnly = false)
            val prefabBefore = ScenePrefab.capture(root)

            val asset = AnimationAsset(
                duration = 2f,
                properties = listOf(
                    PropertyAnimationTrack(
                        target = hand.address,
                        componentId = chainId,
                        property = "weight",
                        curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 1f, CurveInterpolation.LINEAR)))),
                    ),
                    PropertyAnimationTrack(
                        target = SceneAddress.self(handPath),
                        componentId = soundId,
                        property = "playback.volume",
                        curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 1f, CurveInterpolation.LINEAR)))),
                    ),
                ),
            )

            val player = AnimationScenePlayer()
            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 0f, weight = 0.5f)))

            assertEquals("0.6", (hand.component(chainId) as IkChain).weight.source)
            assertEquals(0.6f, (hand.component(soundId) as Sound).playback.volume, 1e-5f)
            assertEquals(savedChain, hand.persistedComponent(chainId))
            assertEquals(savedSound, hand.persistedComponent(soundId))
            assertEquals(0, saveEvents)

            assertEquals(savedBefore, SceneTreeData.write(root, syncOnly = false))
            assertSamePrefab(prefabBefore, ScenePrefab.capture(root))

            val componentTag = SceneComponentData.write(hand, syncOnly = true)
            SceneComponentData.apply(hand, componentTag, syncOnly = true)
            assertEquals("0.6", (hand.component(chainId) as IkChain).weight.source)
            assertEquals(0, saveEvents)

            val explicitSound = savedSound.copy(playback = SoundPlayback(volume = 0.4f))
            hand.setComponent(soundId, explicitSound)
            assertEquals(explicitSound, hand.component(soundId))
            assertEquals(explicitSound, hand.persistedComponent(soundId))
            assertEquals(1, saveEvents)

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 0f, weight = 0.5f)))
            assertEquals(0.7f, (hand.component(soundId) as Sound).playback.volume, 1e-5f)

            hand.setComponent(chainId, savedChain, persist = true)
            assertEquals(savedChain, hand.component(chainId))
            assertEquals(1, saveEvents)

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 0f, weight = 0.5f)))
            val liveChain = hand.component(chainId) as IkChain
            hand.setComponent(chainId, liveChain, persist = true)
            assertEquals(liveChain, hand.persistedComponent(chainId))
            assertEquals(2, saveEvents)

            player.apply(root, target = null, moments = emptyList())
            assertEquals(liveChain, hand.component(chainId))
            assertEquals(0.85f, (hand.component(soundId) as Sound).playback.volume, 1e-5f)
            assertEquals(explicitSound, hand.persistedComponent(soundId))
            assertEquals(2, saveEvents)
        }
    }

    @Test
    fun `node visibility returns to the authored state when the last clip ends`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val lamp = root.create("lamp")
            var saveEvents = 0
            scene.onChanged.register { if (it.persistent) saveEvents++ }
            val savedBefore = SceneTreeData.write(root, syncOnly = false)
            val prefabBefore = ScenePrefab.capture(root)

            val asset = AnimationAsset(
                duration = 2f,
                nodes = listOf(
                    NodeAnimationTrack(
                        node = "lamp",
                        property = NodeTrackProperty.ENABLED,
                        curves = listOf(
                            TrackCurve(
                                channel = 0,
                                visible = true,
                                keys = listOf(
                                    CurveKey(0f, 0f, CurveInterpolation.CONSTANT),
                                    CurveKey(1f, 1f, CurveInterpolation.CONSTANT),
                                ),
                            ),
                        ),
                        target = SceneAddress.self("lamp"),
                    ),
                ),
            )

            val player = AnimationScenePlayer()
            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 0.25f, weight = 1f)))
            assertFalse(lamp.enabled)
            assertTrue(lamp.persistedEnabled)
            assertEquals(0, saveEvents)
            assertEquals(savedBefore, SceneTreeData.write(root, syncOnly = false))
            assertSamePrefab(prefabBefore, ScenePrefab.capture(root))

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 1.25f, weight = 1f)))
            assertTrue(lamp.enabled)
            assertTrue(lamp.persistedEnabled)
            assertEquals(0, saveEvents)

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 0.25f, weight = 1f)))
            assertFalse(lamp.enabled)
            player.clear()
            assertTrue(lamp.enabled)
            assertTrue(lamp.persistedEnabled)
            assertFalse(player.isActive)
            assertEquals(0, saveEvents)
            assertEquals(savedBefore, SceneTreeData.write(root, syncOnly = false))
            assertSamePrefab(prefabBefore, ScenePrefab.capture(root))
        }
    }

    @Test
    fun `duplicate bone names resolve unambiguously via SceneAddress in both pose sampling and player`() {
        val leftJoint = NodeDefinition(1, "joint", mutableListOf(), TrsTransformF())
        val leftArm =
            NodeDefinition(0, "left", mutableListOf(leftJoint), TrsTransformF()).also { leftJoint.parent = it }
        val rightJoint = NodeDefinition(3, "joint", mutableListOf(), TrsTransformF())
        val rightArm =
            NodeDefinition(2, "right", mutableListOf(rightJoint), TrsTransformF()).also { rightJoint.parent = it }
        val model = AssetModel(0, listOf(ModelScene(listOf(leftArm, rightArm))), emptySet())

        Scene(ClientSceneContext()).use { scene ->
            mountModelFlow(MutableStateFlow(model), root = scene.create("actor")).use { mount ->
                mount.ensureReady()
                val target = mount.poseTarget()
                val leftNode = target.node(SceneAddress.self("left", "joint"))!!
                val rightNode = target.node(SceneAddress.self("right", "joint"))!!
                assertEquals("joint", leftNode.poseName)
                assertEquals("joint", rightNode.poseName)
                assertNotSame(leftNode, rightNode)
                assertEquals(leftNode.poseIndex, target.nodeIndex(SceneAddress.self("left", "joint")))
                assertEquals(rightNode.poseIndex, target.nodeIndex(SceneAddress.self("right", "joint")))

                val rightAddress = SceneAddress.self("right", "joint")
                val rightSoundId = UUID.randomUUID()
                val leftSoundId = UUID.randomUUID()
                leftNode.attach(Sound(playback = SoundPlayback(volume = 0.1f)), leftSoundId)
                rightNode.attach(Sound(playback = SoundPlayback(volume = 0.1f)), rightSoundId)

                val colliderId = UUID.randomUUID()
                val rightPath = listOf(ScenePathSegment("right"), ScenePathSegment("joint"))
                val asset = AnimationAsset(
                    duration = 2f,
                    sceneOps = listOf(
                        AnimationSceneOp(
                            PrefabOp.SetComponent(
                                path = rightPath,
                                id = colliderId,
                                component = checkNotNull(
                                    SceneComponentData.encode(
                                        Collider(id = "badge"), enabled = true
                                    )
                                ),
                            ),
                        ),
                    ),
                    properties = listOf(
                        PropertyAnimationTrack(
                            target = rightAddress,
                            componentId = rightSoundId,
                            property = "playback.volume",
                            curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 0.9f, CurveInterpolation.LINEAR)))),
                        ),
                    ),
                    nodes = listOf(
                        NodeAnimationTrack(
                            node = "joint",
                            property = NodeTrackProperty.POSITION,
                            curves = listOf(
                                TrackCurve(
                                    0, visible = true, keys = listOf(CurveKey(0f, 4f, CurveInterpolation.LINEAR))
                                )
                            ),
                            target = rightAddress,
                        ),
                        NodeAnimationTrack(
                            node = "joint",
                            property = NodeTrackProperty.ENABLED,
                            curves = listOf(
                                TrackCurve(
                                    0, visible = true, keys = listOf(CurveKey(0f, 0f, CurveInterpolation.LINEAR))
                                )
                            ),
                            target = rightAddress,
                        ),
                    ),
                )

                val sampled = AuthoredAnimationClip("test", asset).samplePose(
                    target,
                    0f,
                    target.poseNodesByIndex.keys,
                    BedrockContext.EMPTY,
                )
                assertNull(sampled[leftNode.poseIndex])
                assertEquals(Vec3f(4f, 0f, 0f), sampled[rightNode.poseIndex]?.translation)

                val player = AnimationScenePlayer()
                player.apply(mount.sceneRoot, target, listOf(AnimationMoment(asset, 0f, 1f)))
                assertTrue(leftNode.components.values.none { it is Collider })
                assertEquals(1, rightNode.components.values.filterIsInstance<Collider>().size)
                assertEquals(0.1f, (leftNode.component(leftSoundId) as Sound).playback.volume, 1e-5f)
                assertEquals(0.9f, (rightNode.component(rightSoundId) as Sound).playback.volume, 1e-5f)
                assertTrue(leftNode.enabled)
                assertFalse(rightNode.enabled)

                val enabledOnly = asset.copy(sceneOps = emptyList(), properties = emptyList())
                player.apply(mount.sceneRoot, target, listOf(AnimationMoment(enabledOnly, 0f, 1f)))
                assertFalse(rightNode.enabled)
                assertEquals(0.9f, (rightNode.component(rightSoundId) as Sound).playback.volume, 1e-5f)
                assertTrue(rightNode.components.values.none { it is Collider })
                player.clear()
                assertTrue(rightNode.enabled)
            }
        }
    }

    @Test
    fun `ScenePoseDriver drives animation sceneOps via standard scene API`() {
        val model = singleBoneModel("hand")
        Scene(ClientSceneContext()).use { scene ->
            mountModelFlow(MutableStateFlow(model), root = scene.create("actor")).use { mount ->
                mount.ensureReady()
                val hand = mount.findNode("hand")!!
                val key = "test:animations/driver_player"
                val opTag = checkNotNull(SceneComponentData.encode(Collider(id = "fist"), enabled = true))
                AnimationAssets.put(
                    key,
                    AnimationAsset(
                        duration = 1f,
                        sceneOps = listOf(
                            AnimationSceneOp(
                                PrefabOp.SetComponent(
                                    listOf(ScenePathSegment("hand")), UUID.randomUUID(), opTag
                                )
                            ),
                        ),
                    ),
                )

                val driver = NodePoseDriver()
                val layer = ClipLayer(
                    ClipAnimationLayerSpec(
                        animation = key, playMode = AnimationPlayMode.Once, fadeIn = 0f, fadeOut = 0f
                    )
                )
                driver.animator.add(layer)
                driver.update(mount, AnimatorEvaluationContext().apply { time = 0f }, frame = 0L)

                assertEquals(1, hand.components.values.filterIsInstance<Collider>().size)
                assertTrue(hand.persistedComponents().isEmpty())

                driver.animator.remove(layer.id)
                driver.update(mount, AnimatorEvaluationContext().apply { time = 20f }, frame = 1L)
                assertTrue(hand.components.values.none { it is Collider })
            }
        }
    }

    @Test
    fun `AnimationFormat upgrades legacy montage JSON and round-trips SceneAddress and path fields`() {
        val legacyJson = """
            {
              "duration": 2.0,
              "previewModel": "test:models/hero.gltf",
              "tracks": [ { "property": "size.x", "curves": [] } ],
              "bones": [ { "bone": "hand", "property": "ROTATION", "curves": [] } ]
            }
            """.trimIndent()
        val legacy = AnimationFormat.read(legacyJson.toByteArray(Charsets.UTF_8))
        assertEquals("test:models/hero.gltf", legacy.previewTarget)
        assertNull(legacy.properties.single().target)
        assertNull(legacy.properties.single().componentId)
        assertEquals("hand", legacy.nodes.single().node)
        assertNull(legacy.nodes.single().target)

        val componentId = UUID.fromString("12345678-1234-5678-9abc-123456789abc")
        val target = SceneAddress.self("right", "hand")
        val path = listOf(ScenePathSegment("right"), ScenePathSegment("hand"))
        val opTag = checkNotNull(SceneComponentData.encode(Collider(id = "hit"), enabled = true))
        val addressed = AnimationAsset(
            duration = 2f,
            sceneOps = listOf(AnimationSceneOp(PrefabOp.SetComponent(path, componentId, opTag))),
            properties = listOf(
                PropertyAnimationTrack(
                    target = target,
                    componentId = componentId,
                    property = "size.x",
                )
            ),
            nodes = listOf(NodeAnimationTrack(node = "hand", property = NodeTrackProperty.ROTATION, target = target)),
        )
        val roundTripped = AnimationFormat.read(AnimationFormat.write(addressed))
        assertEquals(addressed, roundTripped)
    }

    @Test
    fun `a continuous disable window suspends the target only once`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("target")
            val transitions = mutableListOf<Boolean>()
            root.attach(object : ComponentLifecycle {
                override fun activate() { transitions += true }
                override fun suspend() { transitions += false }
            }, persistent = false)
            val player = AnimationScenePlayer()
            val clip = AnimationAsset(sceneOps = listOf(AnimationSceneOp(PrefabOp.SetEnabled(emptyList(), false))))
            repeat(3) { player.apply(root, null, listOf(AnimationMoment(clip, 0f, 1f))) }
            player.clear()
            assertEquals(listOf(true, false, true), transitions)
        }
    }

    @Test
    fun `non-persistent components accept arbitrary unregistered runtime objects with full lifecycle`() {
        val events = ArrayList<String>()

        class RuntimeHitbox(val radius: Float) : ComponentLifecycle {
            override fun attach(owner: ComponentOwner, id: UUID) {
                events += "attach:$radius"
            }

            override fun activate() {
                events += "activate:$radius"
            }

            override fun change(value: Any) {
                events += "change:${(value as RuntimeHitbox).radius}"
            }

            override fun suspend() {
                events += "suspend:$radius"
            }

            override fun remove() {
                events += "remove:$radius"
            }
        }

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            var saveEvents = 0
            scene.onChanged.register { if (it.persistent) saveEvents++ }
            val baselineSave = SceneTreeData.write(root, syncOnly = false)
            val baselinePrefab = ScenePrefab.capture(root)

            assertFailsWith<IllegalArgumentException> {
                root.attach(RuntimeHitbox(1f), persistent = true)
            }

            val id = root.attach(RuntimeHitbox(1.5f), persistent = false)
            root.setComponent(id, RuntimeHitbox(2.5f))
            assertEquals(
                listOf("attach:1.5", "activate:1.5", "suspend:1.5", "remove:1.5", "attach:2.5", "activate:2.5"),
                events,
            )
            assertEquals(0, saveEvents)
            assertTrue(root.persistedComponents().isEmpty())
            assertEquals(baselineSave, SceneTreeData.write(root, syncOnly = false))
            assertSamePrefab(baselinePrefab, ScenePrefab.capture(root))

            SceneComponentData.apply(root, SceneComponentData.write(root, syncOnly = true), syncOnly = true)
            assertNotNull(root.component(id))

            assertTrue(root.detach(id))
            assertEquals(
                listOf(
                    "attach:1.5",
                    "activate:1.5",
                    "suspend:1.5",
                    "remove:1.5",
                    "attach:2.5",
                    "activate:2.5",
                    "suspend:2.5",
                    "remove:2.5",
                ),
                events,
            )
            assertEquals(0, saveEvents)
        }
    }

    @Test
    fun `animation sceneOps apply transiently during active windows and restore persisted state on exit`() {
        val bladeId = "test_montage:blade".rl
        val bladeColliderId = UUID.randomUUID()
        val bladeTag = SceneComponentData.encode(Collider(id = "edge"), enabled = true)!!
        storedPrefabs[bladeId] = ScenePrefab.of(
            ops = listOf(
                PrefabOp.AddNode(
                    name = "blade_tip",
                    pose = SceneTreeData.writePose(TrsTransformF().translate(0f, 2f, 0f)),
                    id = UUID.randomUUID()
                ),
                PrefabOp.SetComponent(
                    path = listOf(ScenePathSegment("blade_tip")), id = bladeColliderId, component = bladeTag
                ),
            ),
        )

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            val prop = hand.create("prop")
            prop.localTransform.translate(1f, 0f, 0f)

            val propColliderId = UUID.randomUUID()
            val originalCollider = Collider(id = "prop_box")
            prop.attach(originalCollider, propColliderId)

            val soundId = UUID.randomUUID()
            val originalSound = Sound(playback = SoundPlayback(volume = 0.3f))
            hand.attach(originalSound, soundId)

            val socketId = UUID.randomUUID()
            val mountId = UUID.randomUUID()
            val modifiedColliderTag =
                SceneComponentData.encode(originalCollider.copy(offset = Vec3f(2f, 0f, 0f)), enabled = true)!!
            val shiftedPropPose = SceneTreeData.writePose(TrsTransformF().translate(5f, 1f, 0f))

            val asset = AnimationAsset(
                duration = 3f,
                sceneOps = listOf(
                    AnimationSceneOp(
                        op = PrefabOp.AddNode(
                            parent = listOf(ScenePathSegment("hand")), name = "socket", id = socketId
                        ),
                        windows = listOf(AnimationWindow(1f, 2f)),
                    ),
                    AnimationSceneOp(
                        op = PrefabOp.AddNode(
                            parent = listOf(ScenePathSegment("hand"), ScenePathSegment("socket")),
                            name = "blade",
                            source = bladeId.toString(),
                            id = mountId,
                        ),
                        windows = listOf(AnimationWindow(1f, 2f)),
                    ),
                    AnimationSceneOp(
                        op = PrefabOp.SetPose(
                            path = listOf(ScenePathSegment("hand"), ScenePathSegment("prop")), pose = shiftedPropPose
                        ),
                        windows = listOf(AnimationWindow(1f, 2f)),
                    ),
                    AnimationSceneOp(
                        op = PrefabOp.SetComponent(
                            path = listOf(ScenePathSegment("hand"), ScenePathSegment("prop")),
                            id = propColliderId,
                            component = modifiedColliderTag,
                        ),
                        windows = listOf(AnimationWindow(1f, 2f)),
                    ),
                    AnimationSceneOp(
                        op = PrefabOp.RemoveComponent(path = listOf(ScenePathSegment("hand")), id = soundId),
                        windows = listOf(AnimationWindow(1f, 2f)),
                    ),
                    AnimationSceneOp(
                        op = PrefabOp.SetEnabled(
                            path = listOf(ScenePathSegment("hand"), ScenePathSegment("prop")), enabled = false
                        ),
                        windows = listOf(AnimationWindow(1.25f, 1.75f)),
                    ),
                ),
            )

            val reloaded = AnimationFormat.read(AnimationFormat.write(asset))
            assertEquals(asset, reloaded)

            val savedBefore = SceneTreeData.write(root, syncOnly = false)
            val prefabBefore = ScenePrefab.capture(root)
            var saveEvents = 0
            scene.onChanged.register { if (it.persistent) saveEvents++ }

            val player = AnimationScenePlayer()

            player.apply(root, target = null, moments = listOf(AnimationMoment(reloaded, time = 0.5f, weight = 1f)))
            assertNull(hand.resolveRelative(listOf(ScenePathSegment("socket"))))
            assertTrue(hand.componentEnabled(soundId))

            player.apply(root, target = null, moments = listOf(AnimationMoment(reloaded, time = 1.1f, weight = 1f)))
            val bladeTip = root.resolveAddress(SceneAddress.self("hand", "socket", "blade", "blade_tip"))
            assertNotNull(bladeTip)
            assertFalse(bladeTip.isPersistent)
            assertEquals(Collider(id = "edge"), bladeTip.component(bladeColliderId))
            assertEquals(Vec3f(5f, 1f, 0f), prop.localTransform.translation)
            assertEquals(Vec3f(2f, 0f, 0f), (prop.component(propColliderId) as Collider).offset)
            assertFalse(hand.componentEnabled(soundId))
            assertTrue(hand.persistedComponentEnabled(soundId))
            assertTrue(prop.enabled)

            player.apply(root, target = null, moments = listOf(AnimationMoment(reloaded, time = 1.5f, weight = 1f)))
            assertFalse(prop.enabled)
            assertTrue(prop.persistedEnabled)
            val savedProp = SceneTreeData.readPayload(
                SceneTreeData.write(
                    root, syncOnly = false
                )
            ).ops.filterIsInstance<PrefabOp.AddNode>().single { it.id == prop.createdId }
            assertTrue(savedProp.enabled)
            assertEquals(savedBefore, SceneTreeData.write(root, syncOnly = false))
            assertSamePrefab(prefabBefore, ScenePrefab.capture(root))

            player.apply(root, target = null, moments = listOf(AnimationMoment(reloaded, time = 1.9f, weight = 1f)))
            assertTrue(prop.enabled)

            player.apply(root, target = null, moments = listOf(AnimationMoment(reloaded, time = 2.5f, weight = 1f)))
            player.clear()
            assertTrue(bladeTip.isRemoved)
            assertNull(root.resolveAddress(SceneAddress.self("hand", "socket")))
            assertEquals(originalCollider, prop.component(propColliderId))
            assertTrue(hand.componentEnabled(soundId))
            assertTrue(prop.enabled)
            assertEquals(0, saveEvents)
            assertEquals(savedBefore, SceneTreeData.write(root, syncOnly = false))
            assertSamePrefab(prefabBefore, ScenePrefab.capture(root))
        }
    }

    private fun assertSamePrefab(expected: ScenePrefab, actual: ScenePrefab) {
        assertEquals(expected.base, actual.base)
        assertEquals(expected.ops, actual.ops)
    }

    private fun singleBoneModel(boneName: String): AssetModel {
        val material = PbrMaterial()
        val mesh = AssetMesh(
            listOf(Primitive(positions = arrayOf(Vec3f.ZERO, Vec3f.ONES), material = material)), floatArrayOf()
        )
        val node = NodeDefinition(0, boneName, mutableListOf(), TrsTransformF(), mesh)
        return AssetModel(0, listOf(ModelScene(listOf(node))), setOf(material))
    }
}
