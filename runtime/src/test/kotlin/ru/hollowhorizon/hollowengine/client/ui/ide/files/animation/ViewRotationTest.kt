package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.utils.math.*
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ViewRotationTest {
    @Test
    fun `a channel override blends quaternion W from identity and keeps unrelated angle channels intact`() {
        val child = NodeAnimationTrack(node = "Camera", property = NodeTrackProperty.ROTATION,
            rotationChannels = RotationChannels.VIEW_QUATERNION,
            curves = listOf(TrackCurve(3, keys = listOf(CurveKey(value = 0.6f)))))
        val clip = AnimationAsset(duration = 1f, nodes = listOf(child))
        val placement = AnimationClipPlacement(clip = "test:turn.anim", channelOverride = true, weight = 0.5f)
            .bound(null, AuthoredAnimationClip("test:turn.anim", clip))
        val parent = AnimationAsset(duration = 1f, clips = listOf(placement))
        assertEquals(0.8f, parent.channelView(0.5f, false).nodes.single().curves.single().keys.single().value, 1e-5f)
        val angles = child.copy(rotationChannels = RotationChannels.XYZ,
            curves = listOf(TrackCurve(0, keys = listOf(CurveKey(value = 50f)))))
        assertEquals(angles, parent.copy(nodes = listOf(angles)).channelView(0.5f, false).nodes.single())
    }

    @Test
    fun `recording a turn on a view track survives a timeline rebuild and save`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("cutscene")
            root.create("Camera")
            val address = SceneAddress.self("Camera")
            for (format in listOf(RotationChannels.VIEW_EULER, RotationChannels.VIEW_QUATERNION)) {
                val quaternion = format == RotationChannels.VIEW_QUATERNION
                val initial = NodeAnimationTrack(
                    target = address, property = NodeTrackProperty.ROTATION, rotationChannels = format,
                    curves = listOf(TrackCurve(if (quaternion) 3 else 0, keys = listOf(CurveKey(0f, if (quaternion) -1f else 0f)))),
                )
                val doc = HollowIdeAnimationDocument(AnimationFormat.write(AnimationAsset(duration = 2f, nodes = listOf(initial))))
                val session = AnimationTimelineSession(doc, sceneRoot = { root })
                session.sync(root)
                session.timeline.isRecording = true
                session.timeline.currentTime = 1f
                val angles = Vec3f(26f, -39f, 19f)
                session.editBone(address, NodeTrackProperty.ROTATION, angles)
                session.sync(root)
                val saved = AnimationFormat.read(doc.encode()).nodes.single()
                assertEquals(format, saved.rotationChannels)
                if (quaternion) assertTrue(saved.curves.single { it.channel == 3 }.keys.last().value < 0f)
                val expected = eulerRotationXyz(angles)
                assertEquals(1f, abs(expected.dot(saved.rotationAt(1f))), 0.00001f)
                assertEquals(1f, abs(expected.dot(session.bonePose(address).rotation)), 0.00001f)
            }
        }
    }
}
