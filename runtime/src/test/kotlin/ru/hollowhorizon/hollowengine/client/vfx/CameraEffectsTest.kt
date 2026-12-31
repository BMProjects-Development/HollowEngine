package ru.hollowhorizon.hollowengine.client.vfx

import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.client.camera.*
import ru.hollowhorizon.hollowengine.client.render.WorldSceneBinding
import ru.hollowhorizon.hollowengine.client.render.WorldView
import ru.hollowhorizon.hollowengine.client.render.WorldViewContext
import ru.hollowhorizon.hollowengine.client.render.WorldViewVisibility
import ru.hollowhorizon.hollowengine.client.render.WorldViews
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.SceneAnimationPlayback
import ru.hollowhorizon.hollowengine.client.vfx.render.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.colliders.Collider
import ru.hollowhorizon.hollowengine.common.colliders.ColliderContact
import ru.hollowhorizon.hollowengine.common.colliders.ColliderModes
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.SurfaceAudience
import ru.hollowhorizon.hollowengine.common.ui.scene.ViewInfluence
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.UUID
import kotlin.test.*

class CameraEffectsTest {
    @SchemaType
    @AllowMultiple
    private class Lens(var scale: Float = 1f, var shift: Float = 0f) : Component(), CameraModifier {
        override fun modify(context: CameraContext) = context.current.copy(fov = context.current.fov * scale + shift)
    }

    private fun context(eye: Vec3 = Vec3.ZERO) = CameraContext(
        UUID.randomUUID(), CameraTransform(eye, Vec3f.ZERO, 90f), null, null, 2f, 0.5f, 1f,
    )

    @Test
    fun `local components run in attachment order before shared modifiers and only for their own camera`() {
        val registrations = registerVfxDescriptorsForTest(SceneCamera::class.java)
        val key = "test:camera_lens".rl
        ComponentRegistry.register(key, Lens::class)
        try {
            Scene(ClientSceneContext()).use { scene ->
                val a = scene.create("A")
                val view = context().copy(camera = a.addComponent<SceneCamera>())
                val other = view.copy(camera = scene.create("B").addComponent<SceneCamera>())
                val first = a.attach(Lens(shift = 10f))
                a.attach(Lens(scale = 0.5f))
                val shared = listOf(CameraModifier { it.current.copy(fov = it.current.fov - 5f) })
                assertEquals(45f, view.resolveModifiers(shared).fov)
                assertEquals(85f, other.resolveModifiers(shared).fov)
                a.setComponentEnabled(first, false)
                assertEquals(40f, view.resolveModifiers(shared).fov)
            }
        } finally {
            ComponentRegistry.unregister(key)
            registrations.asReversed().forEach { it.close() }
        }
    }

    @Test
    fun `a hidden stage contributes no camera post effects and stays live in the other view`() {
        val registrations = registerVfxDescriptorsForTest()
        try {
            Scene(ClientSceneContext()).use { scene ->
                scene.create("flash").attach(VfxPostEffectSpec())
                val effects = assertNotNull(scene.vfxEffects)
                effects.update(0.1f)
                val shared = WorldViewContext()
                WorldSceneBinding.of(scene).attach(shared)
                WorldView(shared).use { view ->
                    fun count(visible: Boolean) = WorldViews.withView(view, WorldViewVisibility(sceneObjects = visible)) {
                        val draws = mutableListOf<VfxPostDraw>()
                        CameraEffects(context(), draws).world(view)
                        draws.size
                    }
                    assertEquals(1, count(true))
                    assertEquals(0, count(false))
                    assertEquals(1, count(true))
                    assertSame(effects, scene.vfxEffects)
                }
            }
        } finally {
            registrations.asReversed().forEach { it.close() }
        }
    }

    @Test
    fun `local line of sight observes active solid colliders`() {
        val registrations = registerVfxDescriptorsForTest(Collider::class.java)
        try {
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("room")
                val wall = root.create("wall")
                wall.localTransform.translate(0f, 0f, 3f)
                wall.attach(Collider(modes = ColliderModes(contact = ColliderContact.SOLID)))
                val source = root.create("flash")
                source.localTransform.translate(0f, 0f, 6f)
                source.attach(VfxPostEffectSpec(view = VfxViewSettings(influence = ViewInfluence(requireLineOfSight = true))))
                val effects = assertNotNull(scene.vfxEffects)
                effects.update(0.1f)
                val draws = mutableListOf<VfxPostDraw>()
                CameraEffects(context(), draws).local(effects, root)
                assertTrue(draws.isEmpty())
                wall.enabled = false
                CameraEffects(context(), draws).local(effects, root)
                assertEquals(1, draws.size)
            }
        } finally {
            registrations.asReversed().forEach { it.close() }
        }
    }

    @Test
    fun `each modifier sees the previous result and the same precise origin`() {
        val view = context(Vec3(29_999_999.25, 45.0, -18.25))
        val result = view.resolveModifiers(listOf(
            CameraModifier { it.current.copy(eye = it.current.eye.add(0.125, 0.0, 0.0)) },
            CameraModifier { it.current.copy(fov = Float.NaN) },
            CameraModifier {
                assertEquals(0.125, it.current.eye.x - it.original.eye.x)
                assertEquals(view.viewId, it.viewId)
                it.current.copy(fov = it.current.fov - 5f)
            },
        ))
        assertEquals(85f, result.fov)
        assertEquals(29_999_999.375, result.eye.x)
    }

    @Test
    fun `camera conversion preserves a rolled local view`() {
        val view = Matrix4f().rotationYXZ(0.3f, -0.5f, 0.7f).translate(-1f, 2f, -3f)
        assertTrue(CameraTransform.local(view, 60f).localView().equals(view, 1e-5f))
    }

    @Test
    fun `a sphere crossing the edge is visible and a shake can originate behind the eye`() {
        val view = context(Vec3(28_000_000.0, 0.0, 0.0))
        val flash = VfxViewSettings(influence = ViewInfluence(requireInView = true))
        val outside = view.original.eye.add(10.5, 0.0, 10.0)
        assertEquals(0f, view.weight(flash, outside, null))
        assertEquals(1f, view.weight(flash.copy(radius = 1f), outside, null))
        val behind = view.original.eye.add(0.0, 0.0, -7.5)
        assertEquals(0f, view.weight(flash, behind, null))
        val shake = VfxViewSettings(influence = ViewInfluence(maxDistance = 10f, fadeStart = 5f))
        assertEquals(0.5f, view.weight(shake, behind, null))
        assertEquals(0f, view.weight(shake.copy(audience = SurfaceAudience.Owner), behind, null))
        val lineOfSight = VfxViewSettings(influence = ViewInfluence(requireLineOfSight = true))
        assertEquals(0f, view.weight(lineOfSight, behind, null) { true })
        assertEquals(1f, view.weight(lineOfSight, behind, null) { false })
        assertEquals(1f, view.weight(lineOfSight.copy(radius = 1f), behind, null) { it.y == 0.0 })
    }

    @Test
    fun `two cameras read one phase and a backward seek reproduces variable frequency`() {
        val registrations = registerVfxDescriptorsForTest()
        try {
            Scene(ClientSceneContext()).use { scene ->
                val root = scene.create("stage")
                val source = root.create("source")
                val settings = VfxViewSettings(influence = ViewInfluence(maxDistance = 10f, fadeStart = 0f))
                val rate = VfxValue.OverTime(AnimCurve(listOf(
                    CurveKey(0f, 1f, CurveInterpolation.LINEAR), CurveKey(2f, 7f),
                )), input = VfxCurveInput.EFFECT_TIME)
                val id = source.attach(VfxCameraShakeSpec(frequency = rate, view = settings))
                val post = root.create("post")
                post.attach(VfxPostEffectSpec(view = settings))
                val effects = assertNotNull(scene.vfxEffects)
                val clip = AnimationAsset(duration = 20f)
                fun sample(distance: Double): Vec3f {
                    val draws = mutableListOf<VfxPostDraw>()
                    val view = context(Vec3(0.0, 0.0, distance))
                    val result = CameraEffects(view, draws).local(effects)
                    if (distance >= 10.0) assertTrue(draws.isEmpty())
                    else assertEquals(1f - distance.toFloat() / 10f, draws.single().weight)
                    return result.rotation
                }
                SceneAnimationPlayback().use { playback ->
                    playback.seek(root, clip, 1.25f)
                    val first = sample(0.0)
                    assertTrue(first.sqrLength() > 0f)
                    assertEquals(first * 0.5f, sample(5.0))
                    assertEquals(Vec3f.ZERO, sample(12.0))
                    assertEquals(first, sample(0.0))
                    playback.seek(root, clip, 2f)
                    playback.seek(root, clip, 0.5f)
                    playback.seek(root, clip, 1.25f)
                    assertEquals(first, sample(0.0))
                    playback.seek(root, clip, 6f)
                    playback.seek(root, clip, 15f)
                    val continuous = sample(0.0)
                    playback.seek(root, clip, 0f)
                    playback.seek(root, clip, 15f)
                    assertEquals(continuous, sample(0.0))
                    playback.seek(root, clip, 1.25f)
                    source.setComponentEnabled(id, false)
                    assertEquals(Vec3f.ZERO, sample(0.0))
                    source.setComponentEnabled(id, true)
                    assertEquals(first, sample(0.0))
                    source.detach(id)
                    post.remove()
                    assertTrue(effects.viewEffects.isEmpty())
                }
            }
        } finally {
            registrations.asReversed().forEach { it.close() }
        }
    }
}
