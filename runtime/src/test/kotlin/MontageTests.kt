import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationData
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.Interpolator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.AnimatorEvaluationContext
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ClipLayer
import ru.hollowhorizon.hollowengine.client.models.internal.animator.ModelAnimator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.models.renderModelNode
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.PrefabOp
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.sounds.LowPassFilter
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxPlaneSpec
import java.util.*
import kotlin.test.*

class MontageTests {
    private val descriptors = listOf(
        ComponentDescriptor("test:montage_unit_decal".rl, Decal::class, Decal.serializer()),
        ComponentDescriptor("test:montage_unit_ik".rl, IkChain::class, IkChain.serializer()),
        ComponentDescriptor("test:montage_unit_sound".rl, Sound::class, Sound.serializer()),
        ComponentDescriptor("test:montage_unit_vfx".rl, VfxPlaneSpec::class, VfxPlaneSpec.serializer()),
    )
    private val registered = ArrayList<ResourceLocation>()

    @BeforeTest
    fun setUp() {
        for (descriptor in descriptors) {
            if (ComponentDescriptorRegistry.descriptorOrNull(descriptor.id) == null && ComponentDescriptorRegistry.descriptorOrNull(
                    descriptor.value
                ) == null
            ) {
                ComponentDescriptorRegistry.register(descriptor)
                registered += descriptor.id
            }
        }
    }

    @AfterTest
    fun tearDown() {
        registered.forEach(ComponentDescriptorRegistry::unregisterDescriptor)
        registered.clear()
    }

    @Test
    fun `legacy wrapped decal fields remain animated in ComponentFields`() {
        val track = PropertyAnimationTrack(
            componentId = UUID.randomUUID(),
            property = "decal.width",
            curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 3f, CurveInterpolation.LINEAR)))),
        )
        val driven = ComponentFields.drive(Decal(width = 2f), track.property, 0f, track, 1f)
        assertEquals(Decal(width = 3f), driven)
    }

    private val arm = renderModelNode(
        NodeDefinition(index = 1, name = "arm", children = mutableListOf(), transform = TrsTransformF())
    )
    private val leg = renderModelNode(
        NodeDefinition(index = 0, name = "leg", children = mutableListOf(), transform = TrsTransformF())
    )
    private val target = PoseTarget(
        mapOf(0 to leg, 1 to arm),
        mapOf("walk" to clip("walk", 1f, 1f), "wave" to clip("wave", 1f, 5f)),
    )

    @Test
    fun `layered ClipLayers blend over lower layers and masked layers leave unmasked bones alone`() {
        val animator = ModelAnimator().apply {
            configureLayers(
                listOf(
                    ClipAnimationLayerSpec(
                        id = "a",
                        animation = "walk",
                        playMode = AnimationPlayMode.Loop,
                        fadeIn = 0f,
                        fadeOut = 0f,
                    ),
                    ClipAnimationLayerSpec(
                        id = "b",
                        animation = "wave",
                        playMode = AnimationPlayMode.Loop,
                        fadeIn = 0f,
                        fadeOut = 0f,
                        mask = BoneMask.of("arm"),
                    ),
                )
            )
        }
        animator.applyTo(target, AnimatorEvaluationContext().apply { time = 0f })
        animator.applyTo(target, AnimatorEvaluationContext().apply { time = 5f })
        assertEquals(0.25f, leg.localTransform.translation.x, 1e-4f)
        assertEquals(1.25f, arm.localTransform.translation.x, 1e-4f)
    }

    @Test
    fun `authored clip samples node position tracks over rest pose`() {
        val asset = AnimationAsset(
            duration = 1f,
            nodes = listOf(
                NodeAnimationTrack(
                    "leg",
                    NodeTrackProperty.POSITION,
                    listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 2f, CurveInterpolation.LINEAR)))),
                ),
            ),
        )

        val pose = AuthoredAnimationClip("authored", asset).samplePose(target, 0.25f, setOf(0, 1))

        assertEquals(2f, pose[0]!!.translation!!.x, 1e-4f)
        assertNull(pose[1])
    }

    @Test
    fun `a once clip layer holds its last moment while it fades out after playing through, then ends`() {
        val id = "test:animations/once"
        AnimationAssets.put(
            id,
            AnimationAsset(
                duration = 1f,
                nodes = listOf(
                    NodeAnimationTrack(
                        "leg",
                        NodeTrackProperty.POSITION,
                        listOf(
                            TrackCurve(
                                0,
                                keys = listOf(
                                    CurveKey(0f, 0f, CurveInterpolation.LINEAR),
                                    CurveKey(1f, 1f, CurveInterpolation.LINEAR),
                                ),
                            )
                        ),
                    ),
                ),
            ),
        )
        val layer = ClipLayer(
            ClipAnimationLayerSpec(
                animation = id,
                playMode = AnimationPlayMode.Once,
                fadeIn = 0f,
                fadeOut = 0.5f,
            )
        )
        val context = AnimatorEvaluationContext()

        context.deltaTime = 1.25f
        layer.weight(context)
        val fading = layer.sample(target, context)!!
        assertEquals(0.5f, fading.weightScale, 1e-4f)
        assertEquals(1f, fading.pose[0]!!.translation!!.x, 1e-4f)

        context.deltaTime = 0.5f
        layer.weight(context)
        assertNull(layer.sample(target, context))
        assertTrue(layer.finished)
    }

    @Test
    fun `an animation attaches sceneOps for their stretch of time and animates component fields over what is authored`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            val chainId = hand.attach(IkChain(weight = AnimationExpression("0.2")))
            val vfxId = UUID.randomUUID()
            val vfxTag = checkNotNull(SceneComponentData.encode(VfxPlaneSpec(), enabled = true))
            val handPath = listOf(ScenePathSegment("hand"))

            val asset = AnimationAsset(
                duration = 2f,
                sceneOps = listOf(
                    AnimationSceneOp(
                        op = PrefabOp.SetComponent(handPath, vfxId, vfxTag),
                        windows = listOf(AnimationWindow(0.5f, 1.5f)),
                    ),
                ),
                properties = listOf(
                    PropertyAnimationTrack(
                        target = SceneAddress.self(handPath),
                        componentId = chainId,
                        property = "weight",
                        curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 1f, CurveInterpolation.LINEAR)))),
                    ),
                ),
            )

            val player = AnimationScenePlayer()
            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, 0.25f, 0.5f)))
            assertNull(hand.component(vfxId))
            assertEquals("0.6", (hand.component(chainId) as IkChain).weight.source)

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, 1f, 0.5f)))
            assertNotNull(hand.component(vfxId) as? VfxPlaneSpec)

            val loaded = AnimationFormat.read(AnimationFormat.write(asset))
            assertEquals(asset, loaded)
        }
    }

    @Test
    fun `an animation animates fields nested inside sound playback and ComponentFields discovers animatable fields`() {
        val soundId = UUID.randomUUID()
        val handPath = listOf(ScenePathSegment("hand"))
        val soundSpec = Sound(
            source = "minecraft:block.beacon.ambient",
            playback = ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback(
                filters = listOf(LowPassFilter(cutoff = 1000f)),
            ),
        )
        val soundTag = checkNotNull(SceneComponentData.encode(soundSpec, enabled = true))
        val asset = AnimationAsset(
            duration = 4f,
            sceneOps = listOf(
                AnimationSceneOp(
                    op = PrefabOp.SetComponent(handPath, soundId, soundTag),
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

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            val player = AnimationScenePlayer()

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, 1.5f, 1f)))
            val playing = hand.component(soundId) as Sound
            assertEquals(0.25f, playing.playback.volume)
            assertEquals(400f, (playing.playback.filters.single() as LowPassFilter).cutoff)

            player.apply(root, target = null, moments = listOf(AnimationMoment(asset, 3f, 1f)))
            assertNull(hand.component(soundId))

            val fields = ComponentFields.animatable(playing).map { it.name }
            assertTrue("playback.volume" in fields && "playback.filters.0.cutoff" in fields, "$fields")
            assertTrue(
                fields.none { it.startsWith("playback.repeat") || it == "playback.fadeIn" || it == "clock" },
                "$fields",
            )
            assertEquals(
                listOf("playback.pitch"),
                ComponentFields.changed(playing, playing.copy(playback = playing.playback.copy(pitch = 2f))),
            )
        }
    }

    /** A clip that moves a bone along x by [rate] times the time it is sampled at. */
    private fun clip(name: String, duration: Float, rate: Float) = AnimationClip(
        name = name,
        nodes = listOf(0, 1).associateWith {
            AnimationData(
                translation = Rate(duration, rate), rotation = null, scale = null, weights = null
            )
        },
        duration = duration,
    )

    private class Rate(override val duration: Float, private val rate: Float) : Interpolator<Vec3f> {
        override fun compute(time: Float, context: BedrockContext): Vec3f = Vec3f(time * rate, 0f, 0f)
    }
}
