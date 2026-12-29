package ru.hollowhorizon.hollowengine.common.models

import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.vfx.registerVfxDescriptorsForTest
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.client.vfx.vfxEmitter
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.edited
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.ColorGradient
import ru.hollowhorizon.hollowengine.common.utils.ColorGradientStop
import ru.hollowhorizon.hollowengine.common.vfx.*
import ru.hollowhorizon.hollowengine.common.vfx.modules.VfxForceSpec
import java.util.*
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ComponentFieldsVfxTest {
    private var handles: List<ExtensionHandle> = emptyList()

    @BeforeEach
    fun setUp() {
        handles = registerVfxDescriptorsForTest()
    }

    @AfterEach
    fun tearDown() {
        handles.forEach(ExtensionHandle::close)
        handles = emptyList()
    }

    @Test
    fun `discovers and batch-drives VfxEmitterSpec scalar, vector, and module fields`() {
        val spec = VfxEmitterSpec(
            emission = VfxEmission(rate = VfxValue.Const(10f)),
            spawn = VfxSpawn(
                offset = VfxVec3Value(
                    x = VfxValue.Const(1f),
                    y = VfxValue.Range(2f, 4f),
                    z = VfxValue.OverTime(AnimCurve.ramp(5f, 10f)),
                ),
            ),
            motion = VfxMotion(gravity = VfxValue.Const(0f)),
            modules = listOf(VfxForceSpec(strength = VfxValue.Const(2f))),
        )

        val fields = ComponentFields.animatable(spec).associateBy { it.name }
        assertEquals(ComponentFields.Kind.NUMBER, fields["emission.rate"]?.kind)
        assertEquals(ComponentFields.Kind.VECTOR, fields["spawn.offset"]?.kind)
        assertEquals(ComponentFields.Kind.NUMBER, fields["modules.0.strength"]?.kind)

        val offsetValues = assertNotNull(ComponentFields.read(spec, "spawn.offset"))
        assertEquals(1f, offsetValues[0], 1e-4f)
        assertEquals(3f, offsetValues[1], 1e-4f)
        assertEquals(5f, offsetValues[2], 1e-4f)

        val componentId = UUID.randomUUID()
        val tracks = listOf(
            PropertyAnimationTrack(
                componentId = componentId,
                property = "emission.rate",
                curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 50f, CurveInterpolation.LINEAR)))),
            ),
            PropertyAnimationTrack(
                componentId = componentId,
                property = "spawn.offset",
                curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 9f, CurveInterpolation.LINEAR)))),
            ),
            PropertyAnimationTrack(
                componentId = componentId,
                property = "modules.0.strength",
                curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 7.5f, CurveInterpolation.LINEAR)))),
            ),
        )

        val driven = assertIs<VfxEmitterSpec>(ComponentFields.driveAll(spec, tracks, 0f, 1f))
        assertEquals(VfxValue.Const(50f), driven.emission.rate)
        assertEquals(VfxValue.Const(9f), driven.spawn.offset.x)
        // Unkeyed Y and Z channels must preserve their authored Range / OverTime values
        assertEquals(VfxValue.Range(2f, 4f), driven.spawn.offset.y)
        assertEquals(VfxValue.OverTime(AnimCurve.ramp(5f, 10f)), driven.spawn.offset.z)
        assertEquals(VfxValue.Const(7.5f), assertIs<VfxForceSpec>(driven.modules.single()).strength)
    }

    @Test
    fun ribbonAlphaAnimationPreservesTheOtherLengthChannels() {
        val color = VfxColorValue.Channels(r = VfxValue.Const(1f), g = VfxValue.Range(0.2f, 0.8f),
            b = VfxValue.Const(0.5f), a = VfxValue.Const(1f))
        val beam = VfxBeamSpec(lengthColor = color)
        val track = PropertyAnimationTrack(componentId = UUID.randomUUID(), property = "lengthColor",
            curves = listOf(TrackCurve(3, keys = listOf(CurveKey(0f, 0.25f, CurveInterpolation.LINEAR)))))
        val driven = assertIs<VfxBeamSpec>(ComponentFields.driveAll(beam, listOf(track), 0f, 1f))
        assertEquals(color.copy(a = VfxValue.Const(0.25f)), driven.lengthColor)
    }

    @Test
    fun `discovers and drives VfxColorValue, uniforms, decal, and sound specs`() {
        val plane = VfxTrailSpec(
            material = MaterialSpec(
                graph = "test:fx",
                arguments = mapOf("Amount" to 0.5f),
                colors = mapOf("Tint" to Color(0.1f, 0.2f, 0.3f, 1f)),
            ),
            particle = VfxAppearance(
                color = VfxColorValue.Gradient(
                    ColorGradient(listOf(ColorGradientStop(0f, Color(1f, 0.5f, 0.25f, 1f))))
                ),
            ),
        )

        val fields = ComponentFields.animatable(plane).associateBy { it.name }
        assertFalse("tint" in fields || "options.glow" in fields)
        assertEquals(ComponentFields.Kind.COLOR, fields["particle.color"]?.kind)
        assertEquals(ComponentFields.Kind.NUMBER, fields["material.arguments.Amount"]?.kind)
        assertEquals(ComponentFields.Kind.COLOR, fields["material.colors.Tint"]?.kind)

        val id = UUID.randomUUID()
        val drivenPlane = assertIs<VfxTrailSpec>(
            ComponentFields.driveAll(
                plane,
                listOf(
                    PropertyAnimationTrack(
                        componentId = id,
                        property = "particle.color",
                        curves = listOf(
                            TrackCurve(0, keys = listOf(CurveKey(0f, 0.2f, CurveInterpolation.LINEAR))),
                            TrackCurve(1, keys = listOf(CurveKey(0f, 0.4f, CurveInterpolation.LINEAR))),
                            TrackCurve(2, keys = listOf(CurveKey(0f, 0.6f, CurveInterpolation.LINEAR))),
                            TrackCurve(3, keys = listOf(CurveKey(0f, 0.8f, CurveInterpolation.LINEAR))),
                        ),
                    ),
                    PropertyAnimationTrack(
                        componentId = id,
                        property = "material.arguments.Amount",
                        curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 2.5f, CurveInterpolation.LINEAR)))),
                    ),
                    PropertyAnimationTrack(
                        componentId = id,
                        property = "material.colors.Tint",
                        curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 0.9f, CurveInterpolation.LINEAR)))),
                    ),
                ),
                0f,
                1f,
            )
        )

        assertEquals(VfxColorValue.Solid(Color(0.2f, 0.4f, 0.6f, 0.8f)), drivenPlane.particle.color)
        assertEquals(2.5f, drivenPlane.material.arguments["Amount"])
        assertEquals(Color(0.9f, 0.2f, 0.3f, 1f), drivenPlane.material.colors["Tint"])

        val decal = Decal(material = MaterialRef.Inline(MaterialSpec(colors = mapOf("Tint" to Color.WHITE))), angleLimit = 45f)
        val decalFields = ComponentFields.animatable(decal).associateBy { it.name }
        assertEquals(ComponentFields.Kind.COLOR, decalFields["material.material.colors.Tint"]?.kind)
        assertEquals(ComponentFields.Kind.NUMBER, decalFields["angleLimit"]?.kind)
        val drivenDecal = assertIs<Decal>(
            ComponentFields.drive(
                decal,
                "material.material.colors.Tint",
                0f,
                PropertyAnimationTrack(
                    componentId = id,
                    property = "material.material.colors.Tint",
                    curves = listOf(TrackCurve(3, keys = listOf(CurveKey(0f, 0.35f, CurveInterpolation.LINEAR)))),
                ),
                1f,
            )
        )
        assertEquals(0.35f, assertIs<MaterialRef.Inline>(drivenDecal.material).material.colors.getValue("Tint").a)

        val sound = VfxSoundSpec(volume = VfxValue.Const(1f), pitch = VfxValue.Const(1f))
        val drivenSound = assertIs<VfxSoundSpec>(
            ComponentFields.driveAll(
                sound,
                listOf(
                    PropertyAnimationTrack(
                        componentId = id,
                        property = "volume",
                        curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 0.4f, CurveInterpolation.LINEAR)))),
                    ),
                    PropertyAnimationTrack(
                        componentId = id,
                        property = "pitch",
                        curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 1.5f, CurveInterpolation.LINEAR)))),
                    ),
                ),
                0f,
                1f,
            )
        )
        assertEquals(VfxValue.Const(0.4f), drivenSound.volume)
        assertEquals(VfxValue.Const(1.5f), drivenSound.pitch)
    }

    @Test
    fun `parametric update on VfxEmitter refreshes samplers without resetting active particles`() {
        Scene(ClientSceneContext()).use { scene ->
            val root = scene.create("effect")
            val emitterNode = root.create("emitter")
            val initialSpec = VfxEmitterSpec(
                emission = VfxEmission(rate = VfxValue.Const(0f), burst = 4, maxParticles = 32),
                spawn = VfxSpawn(lifetime = VfxValue.Const(5f), speed = VfxValue.Const(0f)),
                motion = VfxMotion(gravity = VfxValue.Const(0f)),
            )
            val binding = emitterNode.attach(initialSpec)
            val planeNode = emitterNode.create("plane")
            planeNode.attach(VfxTrailSpec())

            val runtime = assertNotNull(scene.vfxEffects)
            runtime.update(0.1f)
            val emitter = assertNotNull(emitterNode.vfxEmitter())
            assertEquals(4, emitter.particles.count)
            val beforeAge = emitter.age

            emitterNode.setComponent(
                binding,
                initialSpec.edited {
                    emission = emission.copy(rate = VfxValue.Const(20f))
                    motion = VfxMotion(gravity = VfxValue.Const(9.8f))
                },
            )
            assertEquals(4, emitter.particles.count)
            assertEquals(beforeAge, emitter.age, 1e-5f)

            runtime.update(0.1f)
            assertTrue(emitter.particles.count >= 4)
            assertTrue(emitter.particles.velocityY[0] < -0.5f)

            emitterNode.setComponent(
                binding,
                initialSpec.edited { emission = emission.copy(maxParticles = 64) },
            )
            runtime.update(0.05f)
            assertEquals(64, emitter.particles.capacity)
        }
    }
}
