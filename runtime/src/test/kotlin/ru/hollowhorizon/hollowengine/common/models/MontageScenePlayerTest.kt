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
import ru.hollowhorizon.hollowengine.client.scene.update
import ru.hollowhorizon.hollowengine.common.animation.*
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
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene

class MontageScenePlayerTest {
    private val types = listOf(
        "test:montage_sound".rl to Sound::class,
        "test:montage_collider".rl to Collider::class,
        "test:montage_vfx".rl to VfxPlaneSpec::class,
        "test:montage_ik".rl to IkChain::class,
        ModelArmature.TYPE_ID to ModelArmature::class,
    )
    private val registeredTypes = ArrayList<ResourceLocation>()

    @BeforeTest
    fun setUp() {
        for ((id, type) in types) {
            if (ComponentRegistry.ofOrNull(id) == null && ComponentRegistry.ofOrNull(type) == null) {
                ComponentRegistry.register(id, type, synced = true)
                registeredTypes += id
            }
        }
    }

    @AfterTest
    fun tearDown() {
        ModelPrefabImporter.invalidate()
        registeredTypes.forEach(ComponentRegistry::unregister)
        registeredTypes.clear()
    }

    @Test
    fun `attachment windows manage sound, vfx and collider with driven tracks and no network events`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            var saveEvents = 0
            scene.onChanged.register { if (it.replicate) saveEvents++ }

            val handPath = listOf("hand")
            val soundId = UUID.randomUUID()
            val vfxId = UUID.randomUUID()
            val colliderId = UUID.randomUUID()

            val soundSpec = Sound(
                source = "minecraft:block.beacon.ambient",
                playback = SoundPlayback(filters = listOf(LowPassFilter(cutoff = 1000f))),
            )
            val asset = AnimationAsset(
                duration = 4f,
                attachments = listOf(
                    AnimationAttachment(
                        SceneAddress.self(handPath), soundId, checkNotNull(SceneComponentData.encode(soundSpec, true)),
                        windows = listOf(AnimationWindow(1f, 2f)),
                    ),
                    AnimationAttachment(
                        SceneAddress.self(handPath), vfxId, checkNotNull(SceneComponentData.encode(VfxPlaneSpec(), true)),
                        windows = listOf(AnimationWindow(1f, 2f)),
                    ),
                    AnimationAttachment(
                        SceneAddress.self(handPath), colliderId, checkNotNull(SceneComponentData.encode(Collider(id = "hit"), true)),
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
            repeat(2) {
                player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 1.6f, weight = 0.5f)))
                assertSame(activeSound, hand.component(soundId))
                assertEquals(700f, (activeSound.playback.filters.single() as LowPassFilter).cutoff, 1e-5f)
            }
            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 3f, weight = 1f)))
            assertTrue(hand.components.isEmpty())

            player.apply(root, target = null, moments = emptyList())
            assertTrue(hand.components.isEmpty())
            assertTrue(hand.children.isEmpty())
            assertEquals(0, saveEvents)
        }
    }

    @Test
    fun `component tracks blend from rest and restore only the affected fields on stop`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            val handPath = listOf("hand")
            val chainId = UUID.randomUUID()
            val soundId = UUID.randomUUID()
            val savedChain = IkChain(bones = 2, weight = AnimationExpression("0.2"))
            val savedSound = Sound(playback = SoundPlayback(volume = 0.2f))
            hand.attach(savedChain, chainId)
            hand.attach(savedSound, soundId)

            var saveEvents = 0
            scene.onChanged.register { if (it.replicate) saveEvents++ }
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
            assertEquals(0, saveEvents)

            val componentTag = SceneComponentData.write(hand, syncOnly = true)
            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("hand")
                SceneComponentData.apply(mirror, componentTag, syncOnly = true)
                assertEquals("0.2", (mirror.component(chainId) as IkChain).weight.source)
            }
            assertEquals("0.6", (hand.component(chainId) as IkChain).weight.source)
            assertEquals(0, saveEvents)

            val explicitSound = savedSound.edited { playback = SoundPlayback(volume = 0.4f, fadeIn = 1f) }
            hand.setComponent(soundId, explicitSound)
            assertEquals(0.4f, (hand.component(soundId) as Sound).playback.volume, 1e-5f)
            assertEquals(1, saveEvents)

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 0f, weight = 0.5f)))
            assertEquals(0.6f, (hand.component(soundId) as Sound).playback.volume, 1e-5f)

            hand.setComponent(chainId, IkChain(bones = 2, weight = AnimationExpression("0.2")))
            assertEquals("0.2", (hand.component(chainId) as IkChain).weight.source)
            assertEquals(2, saveEvents)

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 0f, weight = 0.5f)))
            val liveChain = hand.component(chainId) as IkChain
            hand.setComponent(chainId, liveChain)
            assertSame(liveChain, hand.component(chainId))
            assertEquals(2, saveEvents)

            player.apply(root, target = null, moments = emptyList())
            assertEquals(liveChain, hand.component(chainId))
            assertEquals(0.2f, (hand.component(soundId) as Sound).playback.volume, 1e-5f)
            assertEquals(1f, (hand.component(soundId) as Sound).playback.fadeIn)
            assertEquals("0.2", liveChain.weight.source)
            assertEquals(2, saveEvents)
        }
    }

    @Test
    fun `node visibility returns to the initial state when the last clip ends`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val lamp = root.create("lamp")
            var saveEvents = 0
            scene.onChanged.register { if (it.replicate) saveEvents++ }
            val savedBefore = ScenePrefab.branch(root)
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
            assertEquals(0, saveEvents)

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 1.25f, weight = 1f)))
            assertTrue(lamp.enabled)
            assertEquals(0, saveEvents)

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, time = 0.25f, weight = 1f)))
            assertFalse(lamp.enabled)
            player.clear()
            assertTrue(lamp.enabled)
            assertFalse(player.isActive)
            assertEquals(0, saveEvents)
            assertEquals(savedBefore, ScenePrefab.branch(root))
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
                val rightPath = listOf("right", "joint")
                val asset = AnimationAsset(
                    duration = 2f,
                    attachments = listOf(
                        AnimationAttachment(
                            target = SceneAddress.self(rightPath),
                            id = colliderId,
                            component = checkNotNull(SceneComponentData.encode(Collider(id = "badge"), enabled = true)),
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

                val enabledOnly = asset.copy(attachments = emptyList(), properties = emptyList())
                player.apply(mount.sceneRoot, target, listOf(AnimationMoment(enabledOnly, 0f, 1f)))
                assertFalse(rightNode.enabled)
                assertEquals(0.1f, (rightNode.component(rightSoundId) as Sound).playback.volume, 1e-5f)
                assertTrue(rightNode.components.values.none { it is Collider })
                player.clear()
                assertTrue(rightNode.enabled)
            }
        }
    }

    @Test
    fun `ScenePoseDriver drives animation attachments via standard scene API`() {
        val model = singleBoneModel("hand")
        Scene(ClientSceneContext()).use { scene ->
            mountModelFlow(MutableStateFlow(model), root = scene.create("actor")).use { mount ->
                mount.ensureReady()
                val hand = mount.findNode("hand")!!
                val key = "test:animations/driver_player"
                val attachmentTag = checkNotNull(SceneComponentData.encode(Collider(id = "fist"), enabled = true))
                AnimationAssets.put(
                    key,
                    AnimationAsset(
                        duration = 1f,
                        attachments = listOf(
                            AnimationAttachment(SceneAddress.self("hand"), UUID.randomUUID(), attachmentTag),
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


                driver.animator.remove(layer.id)
                driver.update(mount, AnimatorEvaluationContext().apply { time = 20f }, frame = 1L)
                assertTrue(hand.components.values.none { it is Collider })
            }
        }
    }

    @Test
    fun `AnimationFormat round-trips SceneAddress and path fields`() {
        assertFails { AnimationFormat.read("{}".encodeToByteArray()) }
        val componentId = UUID.fromString("12345678-1234-5678-9abc-123456789abc")
        val target = SceneAddress.self("right", "hand")
        val path = listOf("right", "hand")
        val attachmentTag = checkNotNull(SceneComponentData.encode(Collider(id = "hit"), enabled = true))
        val addressed = AnimationAsset(
            duration = 2f,
            attachments = listOf(AnimationAttachment(SceneAddress.self(path), componentId, attachmentTag)),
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
            root.attachLocal(object : Component() {
                override fun onEnable() { transitions += true }
                override fun onDisable() { transitions += false }
            })
            val player = AnimationScenePlayer()
            val clip = AnimationAsset(nodes = listOf(NodeAnimationTrack(
                target = SceneAddress.self(), property = NodeTrackProperty.ENABLED,
                curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 0f)))),
            )))
            repeat(3) { player.apply(root, null, listOf(AnimationMoment(clip, 0f, 1f))) }
            player.clear()
            assertEquals(listOf(true, false, true), transitions)
        }
    }

    @Test
    fun `local attachments run the lifecycle of unregistered components`() {
        val events = ArrayList<String>()

        class RuntimeHitbox(var radius: Float = 1f) : Component() {
            override fun onAwake() {
                events += "attach:$radius"
            }

            override fun onEnable() {
                events += "activate:$radius"
            }

            override fun onChanged(paths: Set<SchemaPath>) {
                events += "change:$radius"
            }

            override fun onDisable() {
                events += "suspend:$radius"
            }

            override fun onDestroy() {
                events += "remove:$radius"
            }
        }

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            var saveEvents = 0
            scene.onChanged.register { if (it.replicate) saveEvents++ }
            val baselineSave = ScenePrefab.branch(root)
            val baselinePrefab = ScenePrefab.capture(root)

            assertFailsWith<IllegalArgumentException> {
                root.attach(RuntimeHitbox(1f))
            }

            val id = root.attachLocal(RuntimeHitbox(1.5f))
            root.setComponent(id, RuntimeHitbox(2.5f))
            assertEquals(
                listOf("attach:1.5", "activate:1.5", "suspend:1.5", "remove:1.5", "attach:2.5", "activate:2.5"),
                events,
            )
            assertEquals(0, saveEvents)

            assertEquals(baselineSave, ScenePrefab.branch(root))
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
