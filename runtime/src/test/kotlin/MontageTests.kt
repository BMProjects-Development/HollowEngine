import ru.hollowhorizon.hollowengine.client.models.renderModelNode
import net.minecraft.resources.ResourceLocation
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationData
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.Interpolator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.*
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.PrefabOp
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneComponentData
import ru.hollowhorizon.hollowengine.common.scene.ScenePathSegment
import ru.hollowhorizon.hollowengine.common.sounds.LowPassFilter
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import ru.hollowhorizon.hollowengine.common.vfx.VfxInterpolation
import ru.hollowhorizon.hollowengine.common.vfx.VfxKey
import ru.hollowhorizon.hollowengine.common.vfx.VfxTrackCurve
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MontageTests {
    private val descriptors = listOf(
        ComponentDescriptor("test:montage_unit_decal".rl, Decal::class, Decal.serializer()),
        ComponentDescriptor("test:montage_unit_ik".rl, IkChain::class, IkChain.serializer()),
        ComponentDescriptor("test:montage_unit_sound".rl, Sound::class, Sound.serializer()),
        ComponentDescriptor("test:montage_unit_vfx".rl, VfxComponent::class, VfxComponent.serializer()),
    )
    private val registered = ArrayList<ResourceLocation>()

    @BeforeTest
    fun setUp() {
        for (descriptor in descriptors) {
            if (ComponentDescriptorRegistry.descriptorOrNull(descriptor.id) == null &&
                ComponentDescriptorRegistry.descriptorOrNull(descriptor.value) == null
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
        val track = MontageTrack(
            componentId = UUID.randomUUID(),
            property = "decal.width",
            curves = listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 3f, VfxInterpolation.LINEAR)))),
        )
        val driven = ComponentFields.drive(Decal(id = "sticker", width = 2f), track.property, 0f, track, 1f)
        assertEquals(Decal(id = "sticker", width = 3f), driven)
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
    fun `clips stack like layers, each fading over what lies beneath it, and a masked one leaves the other bones alone`() {
        val montage = Montage(
            duration = 2f,
            clips = listOf(
                MontageClip("a", "walk", start = 0f, length = 1.5f, fadeIn = 0.2f, fadeOut = 0.5f, loop = true),
                MontageClip("b", "wave", start = 1f, length = 1f, fadeIn = 0.5f, mask = BoneMask.of("arm")),
            ),
        )

        val pose = MontageSampler.sample(montage, 1.25f, target, setOf(0, 1))

        assertEquals(0.25f, pose[0]!!.translation!!.x, 1e-4f)
        assertEquals(0.5f, pose[0]!!.cover, 1e-4f)
        assertEquals(0.25f / 3f + 1.25f * 2f / 3f, pose[1]!!.translation!!.x, 1e-4f)
        assertEquals(0.75f, pose[1]!!.cover, 1e-4f)
        assertNull(MontageSampler.sample(montage, 1.75f, target, setOf(0, 1))[0])
    }

    @Test
    fun `keyed bones move on from where the clips leave them, and a clip's weight curve scales its share`() {
        val montage = Montage(
            duration = 1f,
            clips = listOf(
                MontageClip(
                    "a", "walk", length = 1f, weight = listOf(VfxKey(0f, 0.5f, VfxInterpolation.LINEAR))
                )
            ),
            bones = listOf(
                MontageBoneTrack(
                    "leg",
                    MontageBoneProperty.POSITION,
                    listOf(VfxTrackCurve(0, keys = listOf(VfxKey(0f, 2f, VfxInterpolation.LINEAR))))
                ),
            ),
        )

        val pose = MontageSampler.sample(montage, 0.25f, target, setOf(0, 1))

        assertEquals(0.25f + 2f, pose[0]!!.translation!!.x, 1e-4f)
        assertEquals(0.5f, pose[0]!!.cover, 1e-4f)
    }

    @Test
    fun `the first clip fading in blends from the pose the montage is played over`() {
        val montage = Montage(duration = 1f, clips = listOf(MontageClip("a", "walk", length = 1f, fadeIn = 0.2f)))
        leg.localTransform.translation.set(Vec3f(10f, 0f, 0f))

        applyAnimationPose(
            MontageSampler.sample(montage, 0.1f, target, setOf(0)), mapOf(0 to leg), LayerBlendMode.Override, 1f
        )

        assertEquals((10f + 0.1f) / 2f, leg.localTransform.translation.x, 1e-4f)
    }

    @Test
    fun `a montage layer holds its last moment while it fades out after playing through, then ends`() {
        val id = "test:montages/once"
        MontageAssets.put(id, Montage(duration = 1f, clips = listOf(MontageClip("walk", "walk", length = 1f))))
        val layer = MontageLayer(MontageLayerSpec(montage = id, fadeIn = 0f, fadeOut = 0.5f))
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
    fun `a montage attaches sceneOps for their stretch of time and animates component fields over what is authored`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            val chainId = hand.attach(IkChain(id = "reach", weight = AnimationExpression("0.2")))
            val vfxId = UUID.randomUUID()
            val vfxTag = checkNotNull(SceneComponentData.encode(VfxComponent(id = "spark"), enabled = true))
            val handPath = listOf(ScenePathSegment("hand"))

            val montage = Montage(
                duration = 2f,
                sceneOps = listOf(
                    MontageSceneOp(
                        op = PrefabOp.SetComponent(handPath, vfxId, vfxTag),
                        windows = listOf(MontageWindow(0.5f, 1.5f)),
                    ),
                ),
                tracks = listOf(
                    MontageTrack(
                        path = handPath,
                        componentId = chainId,
                        property = "weight",
                        curves = listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 1f, VfxInterpolation.LINEAR)))),
                    ),
                ),
            )

            val player = MontageScenePlayer()
            player.apply(root, target = null, moments = listOf(MontageMoment(montage, 0.25f, 0.5f)))
            assertNull(hand.component(vfxId))
            assertEquals("0.6", (hand.component(chainId) as IkChain).weight.source)

            player.apply(root, target = null, moments = listOf(MontageMoment(montage, 1f, 0.5f)))
            assertNotNull(hand.component(vfxId) as? VfxComponent)

            val loaded = MontageFormat.read(MontageFormat.write(montage))
            assertEquals(montage, loaded)
        }
    }

    @Test
    fun `a montage animates fields nested inside sound playback and ComponentFields discovers animatable fields`() {
        val soundId = UUID.randomUUID()
        val handPath = listOf(ScenePathSegment("hand"))
        val soundSpec = Sound(
            id = "hum",
            source = "minecraft:block.beacon.ambient",
            playback = ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback(
                filters = listOf(LowPassFilter(cutoff = 1000f)),
            ),
        )
        val soundTag = checkNotNull(SceneComponentData.encode(soundSpec, enabled = true))
        val montage = Montage(
            duration = 4f,
            sceneOps = listOf(
                MontageSceneOp(
                    op = PrefabOp.SetComponent(handPath, soundId, soundTag),
                    windows = listOf(MontageWindow(1f, 2f)),
                ),
            ),
            tracks = listOf(
                MontageTrack(
                    path = handPath,
                    componentId = soundId,
                    property = "playback.volume",
                    curves = listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 0.25f, VfxInterpolation.LINEAR)))),
                ),
                MontageTrack(
                    path = handPath,
                    componentId = soundId,
                    property = "playback.filters.0.cutoff",
                    curves = listOf(VfxTrackCurve(keys = listOf(VfxKey(0f, 400f, VfxInterpolation.LINEAR)))),
                ),
            ),
        )

        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("root")
            val hand = root.create("hand")
            val player = MontageScenePlayer()

            player.apply(root, target = null, moments = listOf(MontageMoment(montage, 1.5f, 1f)))
            val playing = hand.component(soundId) as Sound
            assertEquals(0.25f, playing.playback.volume)
            assertEquals(400f, (playing.playback.filters.single() as LowPassFilter).cutoff)

            player.apply(root, target = null, moments = listOf(MontageMoment(montage, 3f, 1f)))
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
