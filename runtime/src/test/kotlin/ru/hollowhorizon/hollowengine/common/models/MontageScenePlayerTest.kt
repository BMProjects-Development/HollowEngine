package ru.hollowhorizon.hollowengine.common.models

import kotlinx.coroutines.flow.MutableStateFlow
import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.MontageLayer
import ru.hollowhorizon.hollowengine.client.models.internal.animator.MontageSampler
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.ModelPoseDriver
import ru.hollowhorizon.hollowengine.client.scene.mountModelFlow
import ru.hollowhorizon.hollowengine.client.scene.testModelFlowResolver
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scripting.annotations.Attach
import ru.hollowhorizon.hollowengine.common.sounds.LowPassFilter
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import ru.hollowhorizon.hollowengine.common.vfx.VfxInterpolation
import ru.hollowhorizon.hollowengine.common.vfx.VfxKey
import ru.hollowhorizon.hollowengine.common.vfx.VfxTrackCurve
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
            "test:montage_vfx".rl, VfxComponent::class, VfxComponent.serializer(), syncPolicy = ComponentSyncPolicy.SYNC
        ),
        ComponentDescriptor(
            "test:montage_ik".rl, IkChain::class, IkChain.serializer(), syncPolicy = ComponentSyncPolicy.SYNC
        ),
    )
    private val registeredDescriptors = ArrayList<ResourceLocation>()

    @BeforeTest
    fun setUp() {
        ModelPrefabImporter.ensureArmatureDescriptor()
        for (descriptor in descriptors) {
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
        ModelPrefabImporter.testModelResolver = null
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
            val baselineRevision = scene.revision
            val baselineSave = SceneTreeData.write(root, syncOnly = false)
            val baselinePrefab = ScenePrefab.capture(root)

            val montage = Montage(
                duration = 2f,
                createdNodes = linkedMapOf(
                    "tip" to RigBoneOrigin(parent = "pivot", offset = Vec3f(0f, 1f, 0f)),
                    "pivot" to RigBoneOrigin(parent = "hand", offset = Vec3f(2f, 0f, 0f)),
                ),
                bones = listOf(
                    MontageBoneTrack(
                        bone = "pivot",
                        property = MontageBoneProperty.POSITION,
                        curves = listOf(
                            VfxTrackCurve(1, visible = true, keys = listOf(VfxKey(0f, 0.5f, VfxInterpolation.LINEAR))),
                        ),
                        absoluteOrigin = true,
                    ),
                ),
            )

            val player = MontageScenePlayer()
            player.apply(root, target = null, moments = listOf(MontageMoment(montage, time = 0f, weight = 1f)))
            assertTrue(player.isActive)

            // Non-persistent nodes live in standard children/scene.resolve and resolve via SceneAddress.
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

            // Scene revision, saves, and prefab capture are completely unaffected.
            assertEquals(baselineRevision, scene.revision)
            assertEquals(baselineSave, SceneTreeData.write(root, syncOnly = false))
            assertSamePrefab(baselinePrefab, ScenePrefab.capture(root))

            // Unrelated server tree sync does not prune non-persistent montage nodes.
            SceneTreeData.apply(root, baselineSave, syncOnly = true)
            assertFalse(resolvedPivot.isRemoved)
            assertFalse(resolvedTip.isRemoved)
            assertEquals(baselineRevision, scene.revision)

            // Stopping the montage removes all non-persistent nodes cleanly.
            player.apply(root, target = null, moments = emptyList())
            assertFalse(player.isActive)
            assertNull(root.resolveAddress(SceneAddress.self("hand", "pivot")))
            assertTrue(resolvedPivot.isRemoved)
            assertTrue(resolvedTip.isRemoved)
            assertEquals(baselineRevision, scene.revision)
        }
    }

    @Test
    fun `attachment windows manage sound, vfx, collider and nested legacy model with zero revision noise`() {
        val cupModel = singleBoneModel("cup_mesh")
        testModelFlowResolver = { id -> if (id == "test:models/cup.gltf") MutableStateFlow(cupModel) else null }

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            val revisionBefore = scene.revision

            val montage = MontageFormat.read(
                """
                {
                  "formatVersion": 1,
                  "duration": 4,
                  "attachments": [
                    {
                      "bone": "hand",
                      "windows": [ { "start": 1, "end": 2 } ],
                      "spec": {
                        "type": "hollowengine:rig/sound",
                        "id": "hum",
                        "source": "minecraft:block.beacon.ambient",
                        "playback": { "filters": [ { "type": "hollowengine:sound/low_pass", "cutoff": 1000 } ] }
                      }
                    },
                    {
                      "bone": "hand",
                      "windows": [ { "start": 1, "end": 2 } ],
                      "spec": { "type": "hollowengine:rig/vfx", "id": "spark" }
                    },
                    {
                      "bone": "hand",
                      "windows": [ { "start": 1, "end": 2 } ],
                      "spec": { "type": "hollowengine:rig/collider", "id": "hit" }
                    },
                    {
                      "bone": "hand",
                      "windows": [ { "start": 1, "end": 2 } ],
                      "spec": { "type": "hollowengine:rig/model", "id": "cup", "model": "test:models/cup.gltf" }
                    }
                  ],
                  "tracks": [
                    {
                      "bone": "hand",
                      "attachment": "hum",
                      "property": "playback.volume",
                      "curves": [ { "keys": [ { "time": 0, "value": 0.25, "interpolation": "LINEAR" } ] } ]
                    },
                    {
                      "bone": "hand",
                      "attachment": "hum",
                      "property": "playback.filters.0.cutoff",
                      "curves": [ { "keys": [ { "time": 0, "value": 400, "interpolation": "LINEAR" } ] } ]
                    }
                  ]
                }
                """,
            )

            val player = MontageScenePlayer()

            // Before window: Sound and Vfx stay attached in held/non-emitting state; Collider & Model absent.
            player.apply(root, target = null, moments = listOf(MontageMoment(montage, time = 0.5f, weight = 1f)))
            val heldSound = hand.components.values.filterIsInstance<Sound>().single()
            assertFalse(heldSound.playing)
            assertNull(heldSound.clock)
            assertEquals(0.25f, heldSound.playback.volume, 1e-5f)
            assertEquals(400f, (heldSound.playback.filters.single() as LowPassFilter).cutoff, 1e-5f)
            val heldVfx = hand.components.values.filterIsInstance<VfxComponent>().single()
            assertFalse(heldVfx.emitting)
            assertTrue(hand.components.values.none { it is Collider })
            assertTrue(hand.children.none { !it.isPersistent })

            // Inside window: all 4 are active, Sound has playing=true & clock=time-start, Vfx emitting=true, Model mounted.
            player.apply(root, target = null, moments = listOf(MontageMoment(montage, time = 1.5f, weight = 1f)))
            val activeSound = hand.components.values.filterIsInstance<Sound>().single()
            assertTrue(activeSound.playing)
            assertEquals(0.5f, activeSound.clock!!, 1e-5f)
            val activeVfx = hand.components.values.filterIsInstance<VfxComponent>().single()
            assertTrue(activeVfx.emitting)
            assertEquals(1, hand.components.values.filterIsInstance<Collider>().size)
            val modelHolder = hand.children.single { !it.isPersistent }
            assertEquals(SceneSource("test:models/cup.gltf"), modelHolder.sceneSource)
            assertEquals(ModelArmature("test:models/cup.gltf"), modelHolder.component(ModelArmature.COMPONENT_ID))
            assertTrue(hand.persistedComponents().isEmpty())

            // Between window and end: Collider & Model removed; Sound & Vfx held again.
            player.apply(root, target = null, moments = listOf(MontageMoment(montage, time = 3f, weight = 1f)))
            assertFalse(hand.components.values.filterIsInstance<Sound>().single().playing)
            assertNull(hand.components.values.filterIsInstance<Sound>().single().clock)
            assertFalse(hand.components.values.filterIsInstance<VfxComponent>().single().emitting)
            assertTrue(hand.components.values.none { it is Collider })
            assertTrue(modelHolder.isRemoved)

            // End of montage: everything detached cleanly with zero scene revision change.
            player.apply(root, target = null, moments = emptyList())
            assertTrue(hand.components.isEmpty())
            assertTrue(hand.children.isEmpty())
            assertEquals(revisionBefore, scene.revision)
        }
    }

    @Test
    fun `non-persisted setComponent updates blend from last saved copy, resist unchanged sync, and restore on stop`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            val chainId = UUID.randomUUID()
            val soundId = rigComponentId("hum")
            val savedChain = IkChain(id = "reach", bones = 2, weight = AnimationExpression("0.2"))
            val savedSound = Sound(id = "hum", playback = SoundPlayback(volume = 0.2f))
            hand.attach(savedChain, chainId)
            hand.attach(savedSound, soundId)

            val revisionBefore = scene.revision
            val savedBefore = SceneTreeData.write(root, syncOnly = false)
            val prefabBefore = ScenePrefab.capture(root)

            val montage = Montage(
                duration = 2f,
                tracks = listOf(
                    MontageTrack(
                        bone = "hand",
                        attachment = "reach",
                        property = "weight",
                        curves = listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 1f, VfxInterpolation.LINEAR)))),
                        target = hand.address,
                        componentId = chainId,
                    ),
                    MontageTrack(
                        bone = "hand",
                        attachment = "hum",
                        property = "playback.volume",
                        curves = listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 1f, VfxInterpolation.LINEAR)))),
                    ),
                ),
            )

            val player = MontageScenePlayer()
            player.apply(root, target = null, moments = listOf(MontageMoment(montage, time = 0f, weight = 0.5f)))

            assertEquals("0.6", (hand.component(chainId) as IkChain).weight.source)
            assertEquals(0.6f, (hand.component(soundId) as Sound).playback.volume, 1e-5f)
            assertEquals(savedChain, hand.persistedComponent(chainId))
            assertEquals(savedSound, hand.persistedComponent(soundId))
            assertEquals(revisionBefore, scene.revision)

            // Saves and prefabs continue writing exact persisted copies.
            assertEquals(savedBefore, SceneTreeData.write(root, syncOnly = false))
            assertSamePrefab(prefabBefore, ScenePrefab.capture(root))

            // Server sync with the same saved copy does not overwrite live non-persisted animation or bump revision.
            val componentTag = SceneComponentData.write(hand, syncOnly = true)
            SceneComponentData.apply(hand, componentTag, syncOnly = true)
            assertEquals("0.6", (hand.component(chainId) as IkChain).weight.source)
            assertEquals(revisionBefore, scene.revision)

            // An explicit persisted write takes effect immediately and becomes the new persisted baseline.
            val explicitSound = savedSound.copy(playback = SoundPlayback(volume = 0.4f))
            hand.setComponent(soundId, explicitSound)
            assertEquals(explicitSound, hand.component(soundId))
            assertEquals(explicitSound, hand.persistedComponent(soundId))
            assertEquals(revisionBefore + 1, scene.revision)

            // On next montage frame, blending continues from the newly persisted value.
            player.apply(root, target = null, moments = listOf(MontageMoment(montage, time = 0f, weight = 0.5f)))
            assertEquals(0.7f, (hand.component(soundId) as Sound).playback.volume, 1e-5f)

            // Writing the saved copy back with persist = true updates live state without bumping revision.
            hand.setComponent(chainId, savedChain, persist = true)
            assertEquals(savedChain, hand.component(chainId))
            assertEquals(revisionBefore + 1, scene.revision)

            // Re-apply montage override on chain, then commit the exact live value via persist = true (bumps revision).
            player.apply(root, target = null, moments = listOf(MontageMoment(montage, time = 0f, weight = 0.5f)))
            val liveChain = hand.component(chainId) as IkChain
            hand.setComponent(chainId, liveChain, persist = true)
            assertEquals(liveChain, hand.persistedComponent(chainId))
            assertEquals(revisionBefore + 2, scene.revision)

            // Stopping the montage restores the latest persisted values cleanly.
            player.apply(root, target = null, moments = emptyList())
            assertEquals(liveChain, hand.component(chainId))
            assertEquals(explicitSound, hand.component(soundId))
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
                leftNode.attach(Sound(id = "hum", playback = SoundPlayback(volume = 0.1f)), leftSoundId)
                rightNode.attach(Sound(id = "hum", playback = SoundPlayback(volume = 0.1f)), rightSoundId)

                val montage = Montage(
                    duration = 2f,
                    attachments = listOf(
                        MontageAttachment(
                            bone = "joint",
                            spec = Collider(id = "badge"),
                            target = rightAddress,
                        ),
                    ),
                    tracks = listOf(
                        MontageTrack(
                            bone = "joint",
                            attachment = "hum",
                            property = "playback.volume",
                            curves = listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 0.9f, VfxInterpolation.LINEAR)))),
                            target = rightAddress,
                            componentId = rightSoundId,
                        ),
                    ),
                    bones = listOf(
                        MontageBoneTrack(
                            bone = "joint",
                            property = MontageBoneProperty.POSITION,
                            curves = listOf(
                                VfxTrackCurve(
                                    0, visible = true, keys = listOf(VfxKey(0f, 4f, VfxInterpolation.LINEAR))
                                )
                            ),
                            target = rightAddress,
                        ),
                        MontageBoneTrack(
                            bone = "joint",
                            property = MontageBoneProperty.VISIBLE,
                            curves = listOf(
                                VfxTrackCurve(
                                    0, visible = true, keys = listOf(VfxKey(0f, 0f, VfxInterpolation.LINEAR))
                                )
                            ),
                            target = rightAddress,
                        ),
                    ),
                )

                val sampled =
                    MontageSampler.sample(montage, 0f, target, target.poseNodesByIndex.keys, BedrockContext.EMPTY)
                assertNull(sampled[leftNode.poseIndex])
                assertEquals(Vec3f(4f, 0f, 0f), sampled[rightNode.poseIndex]?.translation)

                val player = MontageScenePlayer()
                player.apply(mount.sceneRoot, target, listOf(MontageMoment(montage, 0f, 1f)))
                assertTrue(leftNode.components.values.none { it is Collider })
                assertEquals(1, rightNode.components.values.filterIsInstance<Collider>().size)
                assertEquals(0.1f, (leftNode.component(leftSoundId) as Sound).playback.volume, 1e-5f)
                assertEquals(0.9f, (rightNode.component(rightSoundId) as Sound).playback.volume, 1e-5f)
                assertTrue(leftNode.modelVisible)
                assertFalse(rightNode.modelVisible)

                player.clear()
                assertTrue(rightNode.modelVisible)
                assertEquals(0.1f, (rightNode.component(rightSoundId) as Sound).playback.volume, 1e-5f)
            }
        }
    }

    @Test
    fun `ModelPoseDriver drives montage attachments via standard scene API without mutating mount rig`() {
        val model = singleBoneModel("hand")
        Scene(ClientSceneContext()).use { scene ->
            mountModelFlow(MutableStateFlow(model), root = scene.create("actor")).use { mount ->
                mount.ensureReady()
                val hand = mount.findNode("hand")!!
                val key = "test:montages/driver_player"
                MontageAssets.put(
                    key,
                    Montage(
                        duration = 1f,
                        attachments = listOf(MontageAttachment(bone = "hand", spec = Collider(id = "fist"))),
                    ),
                )

                val driver = ModelPoseDriver()
                val layer = MontageLayer(MontageLayerSpec(montage = key, fadeIn = 0f, fadeOut = 0f))
                driver.animator.add(layer)
                driver.update(mount, AnimatorEvaluationContext().apply { time = 0f }, frame = 0L)

                assertSame(ModelRig.EMPTY, mount.rig)
                assertEquals(1, hand.components.values.filterIsInstance<Collider>().size)
                assertTrue(hand.persistedComponents().isEmpty())

                driver.animator.remove(layer.id)
                driver.update(mount, AnimatorEvaluationContext().apply { time = 20f }, frame = 1L)
                assertTrue(hand.components.values.none { it is Collider })
            }
        }
    }

    @Test
    fun `MontageFormat reads legacy files without target or componentId and round-trips new SceneAddress fields`() {
        val legacyJson = """
            {
              "duration": 2.0,
              "attachments": [ { "bone": "hand", "spec": { "type": "hollowengine:rig/collider", "id": "hit" } } ],
              "tracks": [ { "bone": "hand", "attachment": "hit", "property": "size.x", "curves": [] } ],
              "bones": [ { "bone": "hand", "property": "ROTATION", "curves": [] } ]
            }
            """.trimIndent()
        val legacy = MontageFormat.read(legacyJson)
        assertNull(legacy.attachments.single().target)
        assertNull(legacy.tracks.single().target)
        assertNull(legacy.tracks.single().componentId)
        assertNull(legacy.bones.single().target)

        val componentId = UUID.fromString("12345678-1234-5678-9abc-123456789abc")
        val target = SceneAddress.self("right", "hand")
        val addressed = Montage(
            duration = 2f,
            attachments = listOf(MontageAttachment(bone = "hand", spec = Collider(id = "hit"), target = target)),
            tracks = listOf(
                MontageTrack(
                    bone = "hand", attachment = "hit", property = "size.x", target = target, componentId = componentId
                )
            ),
            bones = listOf(MontageBoneTrack(bone = "hand", property = MontageBoneProperty.ROTATION, target = target)),
        )
        val roundTripped = MontageFormat.read(MontageFormat.write(addressed))
        assertEquals(addressed, roundTripped)
    }

    @Test
    fun `non-persistent components accept arbitrary unregistered runtime objects with full lifecycle`() {
        val events = ArrayList<String>()

        @Attach(SceneObject::class)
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
            val baselineRevision = scene.revision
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
            assertEquals(baselineRevision, scene.revision)
            assertTrue(root.persistedComponents().isEmpty())
            assertEquals(baselineSave, SceneTreeData.write(root, syncOnly = false))
            assertSamePrefab(baselinePrefab, ScenePrefab.capture(root))

            // Server sync of the empty component set does not strip the runtime component.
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
            assertEquals(baselineRevision, scene.revision)
        }
    }

    @Test
    fun `montage sceneOps execute general PrefabOps with non-persisted state, JSON round-trip and clean rollback`() {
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
                    path = listOf(ScenePathSegment("blade_tip")),
                    id = bladeColliderId,
                    component = bladeTag
                ),
            ),
        )

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            val prop = hand.create("prop")
            prop.localTransform.translate(1f, 0f, 0f)
            val originalPropPose = TrsTransformF().set(prop.localTransform)

            val propColliderId = UUID.randomUUID()
            val originalCollider = Collider(id = "prop_box")
            prop.attach(originalCollider, propColliderId)

            val soundId = UUID.randomUUID()
            val originalSound = Sound(id = "aura", playback = SoundPlayback(volume = 0.3f))
            hand.attach(originalSound, soundId)

            val revisionBefore = scene.revision
            val saveBefore = SceneTreeData.write(root, syncOnly = false)
            val prefabBefore = ScenePrefab.capture(root)

            val socketId = UUID.randomUUID()
            val mountId = UUID.randomUUID()
            val modifiedColliderTag =
                SceneComponentData.encode(originalCollider.copy(offset = Vec3f(2f, 0f, 0f)), enabled = true)!!
            val shiftedPropPose = SceneTreeData.writePose(TrsTransformF().translate(5f, 1f, 0f))

            val montage = Montage(
                duration = 3f,
                sceneOps = listOf(
                    MontageSceneOp(
                        op = PrefabOp.AddNode(
                            parent = listOf(ScenePathSegment("hand")),
                            name = "socket",
                            id = socketId
                        ),
                        windows = listOf(MontageWindow(1f, 2f)),
                    ),
                    MontageSceneOp(
                        op = PrefabOp.MountPrefab(
                            parent = listOf(ScenePathSegment("hand"), ScenePathSegment("socket")),
                            name = "blade",
                            prefab = bladeId.toString(),
                            id = mountId,
                        ),
                        windows = listOf(MontageWindow(1f, 2f)),
                    ),
                    MontageSceneOp(
                        op = PrefabOp.SetPose(
                            path = listOf(ScenePathSegment("hand"), ScenePathSegment("prop")),
                            pose = shiftedPropPose
                        ),
                        windows = listOf(MontageWindow(1f, 2f)),
                    ),
                    MontageSceneOp(
                        op = PrefabOp.SetComponent(
                            path = listOf(ScenePathSegment("hand"), ScenePathSegment("prop")),
                            id = propColliderId,
                            component = modifiedColliderTag,
                        ),
                        windows = listOf(MontageWindow(1f, 2f)),
                    ),
                    MontageSceneOp(
                        op = PrefabOp.RemoveComponent(path = listOf(ScenePathSegment("hand")), id = soundId),
                        windows = listOf(MontageWindow(1f, 2f)),
                    ),
                    MontageSceneOp(
                        op = PrefabOp.SetEnabled(
                            path = listOf(ScenePathSegment("hand"), ScenePathSegment("prop")),
                            enabled = false
                        ),
                        windows = listOf(MontageWindow(1.25f, 1.75f)),
                    ),
                ),
            )

            // Verify Montage.sceneOps survives MontageFormat JSON serialization.
            val reloaded = MontageFormat.read(MontageFormat.write(montage))
            assertEquals(montage, reloaded)

            val player = MontageScenePlayer()

            // Before window: nothing applied.
            player.apply(root, target = null, moments = listOf(MontageMoment(reloaded, time = 0.5f, weight = 1f)))
            assertNull(hand.resolveRelative(listOf(ScenePathSegment("socket"))))
            assertTrue(hand.componentEnabled(soundId))

            // Inside outer window [1.0, 2.0]: socket + blade.prefab mounted, prop moved & collider updated, sound disabled.
            player.apply(root, target = null, moments = listOf(MontageMoment(reloaded, time = 1.1f, weight = 1f)))
            val bladeTip = root.resolveAddress(SceneAddress.self("hand", "socket", "blade", "blade_tip"))
            assertNotNull(bladeTip)
            assertFalse(bladeTip.isPersistent)
            assertEquals(Collider(id = "edge"), bladeTip.component(bladeColliderId))
            assertEquals(Vec3f(5f, 1f, 0f), prop.localTransform.translation)
            assertEquals(Vec3f(2f, 0f, 0f), (prop.component(propColliderId) as Collider).offset)
            assertFalse(hand.componentEnabled(soundId))
            assertTrue(prop.enabled)

            // Saves, prefab capture, and revision ignore non-persisted ops completely.
            assertEquals(revisionBefore, scene.revision)
            assertEquals(saveBefore, SceneTreeData.write(root, syncOnly = false))
            assertSamePrefab(prefabBefore, ScenePrefab.capture(root))

            // Inside inner SetEnabled(false) window [1.25, 1.75]: prop becomes disabled, restores at 1.9f.
            player.apply(root, target = null, moments = listOf(MontageMoment(reloaded, time = 1.5f, weight = 1f)))
            assertFalse(prop.enabled)
            player.apply(root, target = null, moments = listOf(MontageMoment(reloaded, time = 1.9f, weight = 1f)))
            assertTrue(prop.enabled)

            // After outer window: spawned prefab subtree removed, pose/collider/sound restored to persisted state.
            player.apply(root, target = null, moments = listOf(MontageMoment(reloaded, time = 2.5f, weight = 1f)))
            assertTrue(bladeTip.isRemoved)
            assertNull(root.resolveAddress(SceneAddress.self("hand", "socket")))
            assertTrue(prop.localTransform.hasSamePoseAs(originalPropPose))
            assertEquals(originalCollider, prop.component(propColliderId))
            assertTrue(hand.componentEnabled(soundId))
            assertTrue(prop.enabled)
            assertEquals(revisionBefore, scene.revision)
            assertEquals(saveBefore, SceneTreeData.write(root, syncOnly = false))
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
