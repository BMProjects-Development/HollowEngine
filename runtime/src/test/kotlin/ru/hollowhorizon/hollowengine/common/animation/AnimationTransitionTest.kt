package ru.hollowhorizon.hollowengine.common.animation

import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.SceneAnimationSample
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Easing
import kotlin.test.*

class AnimationTransitionTest : UiSceneFixture() {
    @Test
    fun `a missing channel fades to rest and a newly animated property reads its own starting point`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val stage = scene.create("stage")
            val camera = stage.addComponent<SceneCamera>()
            val projection = stage.addComponent<ScreenProjection>()
            fun track(component: Component, name: String, value: Float) = PropertyAnimationTrack(
                SceneAddress.self(), component.componentId, name, listOf(TrackCurve(keys = listOf(CurveKey(0f, value)))),
            )
            val state = AnimationTransition()
            fun sample(vararg tracks: PropertyAnimationTrack) {
                val clip = AuthoredAnimationClip("", AnimationAsset(properties = tracks.toList()))
                SceneAnimationSample(stage, clip, 0f, transition = state).evaluate()
            }
            val initial = camera.fov
            val near = camera.near
            sample(track(camera, "fov", 90f), track(projection, "interactive", 1f))
            assertTrue(projection.interactive)
            val clock = AnimationBlend(.4f)
            state.begin(clock)
            fun next() = sample(track(camera, "near", .45f), track(projection, "interactive", 0f))
            next()
            assertFalse(projection.interactive)
            assertEquals(90f, camera.fov)
            assertEquals(near, camera.near)
            clock.advance(.2f)
            repeat(2) {
                next()
                assertEquals((initial + 90f) / 2f, camera.fov)
                assertEquals((near + .45f) / 2f, camera.near, .00001f)
            }
            clock.advance(.2f)
            next()
            assertEquals(initial, camera.fov)
            assertEquals(.45f, camera.near)
            sample()
            assertEquals(near, camera.near)
        }
    }

    @Test
    fun `named and parameterized easings survive transport and always land exactly on target`() {
        for (curve in listOf(Easing.linear, Easing.easeInSine, Easing.smooth, Easing.easeOutBack,
            Easing.step(5), Easing.catmullRom(-.2f, 1.7f))) {
            val remote = Easing.resolve(Easing.id(curve))
            val clock = AnimationBlend(.75f, remote)
            assertEquals(0f, clock.weight)
            clock.advance(.25f)
            assertEquals(curve.eased(1f / 3).coerceIn(0f, 1f), clock.weight)
            clock.advance(.51f)
            assertTrue(clock.finished)
            assertEquals(1f, clock.weight)
        }
        assertFailsWith<IllegalArgumentException> { Easing.resolve("unknown") }
        assertFailsWith<IllegalArgumentException> { AnimationBlend(-.2f) }
    }
}
