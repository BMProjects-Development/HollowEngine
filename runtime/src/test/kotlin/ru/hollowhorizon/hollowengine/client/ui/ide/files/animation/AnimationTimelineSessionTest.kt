package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.*

class AnimationTimelineSessionTest {
    private val curves = listOf(TrackCurve(keys = listOf(CurveKey(value = 2f))))
    private val position = NodeTrackProperty.POSITION

    private fun document(asset: AnimationAsset = AnimationAsset(duration = 2f)) =
        HollowIdeAnimationDocument(AnimationFormat.write(asset))

    @Test
    fun expressionEditsKeepKeysAndSupportUndoAndReload() {
        val doc = document(AnimationAsset(duration = 2f, nodes = listOf(NodeAnimationTrack("arm", position, curves))))
        val session = AnimationTimelineSession(doc) { null }
        val arm = SceneAddress.self("arm")
        session.sync()
        session.setExpression(boneId(arm, position), 0, "time + 3")
        assertEquals(3f, session.boneValue(arm, position).x)
        assertEquals(2f, doc.animation.nodes.single().curves.single().keys.single().value)
        assertTrue(doc.history.undo())
        assertEquals(2f, session.boneValue(arm, position).x)
        session.setExpression(boneId(arm, position), 1, "7")
        val reopened = AnimationTimelineSession(document(doc.animation)) { null }
        reopened.sync()
        assertEquals(7f, reopened.boneValue(arm, position).y)
        reopened.setExpression(boneId(arm, position), 1, "")
        assertEquals(0f, reopened.boneValue(arm, position).y)
    }

    @Test
    fun editorLoopPreservesElapsedTimeUntilAnExplicitSeek() {
        val track = NodeAnimationTrack("arm", position, listOf(TrackCurve(expression = "elapsed - time")))
        val session = AnimationTimelineSession(document(AnimationAsset(duration = 2f, nodes = listOf(track)))) { null }
        session.sync()
        session.timeline.isPlaying = true
        session.timeline.onUpdate(4.5f)
        assertEquals(4f, session.boneValue(SceneAddress.self("arm"), position).x)
        session.timeline.applyCurrentTime(0.5f)
        assertEquals(0f, session.boneValue(SceneAddress.self("arm"), position).x)
    }

    @Test
    fun keyingPreservesUnboundTracksAndOriginalTargetMetadata() {
        val missing = PropertyAnimationTrack(componentId = UUID.randomUUID(), property = "factor", curves = curves)
        val weights = NodeAnimationTrack("face", NodeTrackProperty.WEIGHTS, curves)
        val unknownChannel = TrackCurve(5, keys = listOf(CurveKey(value = 12f)))
        val translation = NodeAnimationTrack("arm", position, curves + unknownChannel, absoluteOrigin = true)
        val doc = document(AnimationAsset(duration = 2f, properties = listOf(missing), nodes = listOf(weights, translation)))
        val session = AnimationTimelineSession(doc) { null }
        session.sync()
        session.timeline.isRecording = true
        session.editBone(SceneAddress.self("arm"), position, Vec3f(3f, 0f, 0f))

        val stored = AnimationFormat.read(doc.encode())
        assertEquals(listOf(missing), stored.properties)
        assertEquals(weights, stored.nodes.first())
        val edited = stored.nodes.last()
        assertTrue(edited.absoluteOrigin)
        assertNull(edited.target)
        assertEquals(3f, edited.curves.single { it.channel == 0 }.keys.single().value)
        assertTrue(unknownChannel in edited.curves)
    }

    @Test
    fun similarLookingTargetsStaySeparateAcrossUndoAndReload() {
        val id = UUID.randomUUID()
        val targets = listOf(
            SceneAddress.self(id.toString(), "arm"),
            SceneAddress.external(id, "arm"),
            SceneAddress.self("rig/left", "arm"),
            SceneAddress.self("rig", "left", "arm"),
        )
        val doc = document()
        val session = AnimationTimelineSession(doc) { null }
        session.sync()
        session.timeline.isRecording = true
        targets.forEachIndexed { index, target ->
            session.keyBone(target, position, Vec3f(index + 1f, 0f, 0f))
        }
        assertEquals(targets, doc.animation.nodes.map { it.target })
        assertTrue(doc.history.undo())
        assertEquals(targets.dropLast(1), doc.animation.nodes.map { it.target })
        assertTrue(doc.history.redo())
        val reopened = AnimationTimelineSession(document(doc.animation)) { null }
        reopened.sync()
        targets.forEachIndexed { index, target ->
            assertEquals(index + 1f, reopened.boneValue(target, position).x)
        }
    }

    @Test
    fun reloadingKeysForExistingTargetsRefreshesTheEditor() {
        val doc = document(AnimationAsset(nodes = listOf(NodeAnimationTrack("arm", position, curves))))
        val session = AnimationTimelineSession(doc) { null }
        session.sync()
        val address = SceneAddress.self("arm")
        assertEquals(2f, session.boneValue(address, position).x)
        val timeline = session.timeline
        val track = timeline.allProperties().single { it.id == boneId(address, position) }
        track.isLocked = true
        timeline.focusedCurves += track.curves.first()
        timeline.select(track.curves.first().keyframes, additive = false)
        doc.edit { asset ->
            val updated = listOf(TrackCurve(keys = listOf(CurveKey(value = 7f))))
            asset.copy(nodes = listOf(asset.nodes.single().copy(curves = updated)))
        }
        session.sync()
        assertEquals(7f, session.boneValue(address, position).x)
        val focused = timeline.focusedCurves.single()
        assertTrue(assertNotNull(timeline.propertyOf(focused)).isLocked)
        assertSame(focused.keyframes.single(), timeline.selectedKeyframes.single())
        assertEquals(7f, timeline.selectedKeyframes.single().value)
        assertTrue(doc.history.undo())
        session.sync()
        assertEquals(2f, session.boneValue(address, position).x)
    }

    private fun withChildOf(block: (AnimationTimelineSession, HollowIdeAnimationDocument) -> Unit) {
        val id = ChildOf.TYPE_ID.rl
        val register = ComponentRegistry.ofOrNull(ChildOf::class) == null
        if (register) ComponentRegistry.register(id, ChildOf::class, synced = true)
        try {
            val doc = document()
            val session = AnimationTimelineSession(doc) { null }
            session.sync()
            block(session, doc)
        } finally {
            if (register) ComponentRegistry.unregister(id)
        }
    }

    @Test
    fun selectionFollowsTheComponentWhenWindowsShareAnIndex() = withChildOf { session, _ ->
        val first = assertNotNull(session.addComponent(emptyList(), ChildOf()))
        val second = assertNotNull(session.addComponent(emptyList(), ChildOf()))
        session.sync()
        val lane = session.attachments.lanes.last()
        session.timeline.selectSegment(lane, lane.segments.single())
        session.attachments.editWindow(second, 0) { it.copy(start = 0.5f) }
        session.sync()
        val selected = session.timeline.selectedSegments.single()
        assertEquals(lane.id, selected.lane.id)
        assertEquals(0.5f, selected.segment.start)
        session.attachments.removeComponent(first)
        session.sync()
        assertEquals(lane.id, session.timeline.selectedSegments.single().lane.id)
        session.attachments.removeComponent(second)
        session.sync()
        assertTrue(session.timeline.selectedSegments.isEmpty())
    }

    @Test
    fun resizingTheWorkAreaUpdatesOpenWindowsAndKeepsExplicitEnds() = withChildOf { session, doc ->
        val key = assertNotNull(session.addComponent(emptyList(), ChildOf()))
        session.sync()
        session.timeline.resizeWorkArea(4f)
        assertEquals(4f, doc.animation.duration)
        val lane = session.attachments.lanes.single()
        assertEquals(4f, lane.segments.single().end)
        session.attachments.editWindow(key, 0) { it.copy(end = 1f) }
        session.sync()
        session.timeline.resizeWorkArea(3f)
        assertEquals(1f, lane.segments.single().end)
    }

    @Test
    fun keyingAPoseSkipsLockedTracksAndUndoesAsOneEdit() {
        val doc = document()
        val session = AnimationTimelineSession(doc) { null }
        val bone = SceneAddress.self("arm")
        session.sync()
        session.listing.touchBone(bone)
        val locked = session.timeline.allProperties().single { it.id == boneId(bone, position) }
        locked.isLocked = true
        session.keyPicked(bone.path, null)
        assertEquals(setOf(NodeTrackProperty.ROTATION, NodeTrackProperty.SCALE), doc.animation.nodes.map { it.property }.toSet())
        assertEquals(6, session.timeline.selectedKeyframes.size)
        assertTrue(doc.history.undo())
        assertTrue(doc.animation.nodes.isEmpty())
        assertTrue(doc.history.redo())
        assertEquals(2, doc.animation.nodes.size)
    }

    @Test
    fun lockedRecordingPreservesHeldComponentValues() = withChildOf { session, doc ->
        val key = assertNotNull(session.addComponent(emptyList(), ChildOf()))
        session.sync()
        session.toggle(key, "positionOffset")
        val entry = assertNotNull(session.componentEntry(key))
        val held = Vec3f(3f, 0f, 0f)
        session.editComponentSpec(key, entry, ChildOf(positionOffset = held))
        val track = session.timeline.allProperties().single { it.id == fieldId(key, "positionOffset") }
        track.isLocked = true
        session.timeline.isRecording = true
        val stored = doc.animation
        session.editComponentSpec(key, entry, ChildOf(positionOffset = Vec3f(5f, 0f, 0f)))
        assertSame(stored, doc.animation)
        assertEquals(held, (session.shownSpec(key, entry.spec) as ComponentConfig)["positionOffset"])
    }

    @Test
    fun previewFieldOverridesKeysWithoutChangingAttachmentOrDocument() = withChildOf { session, doc ->
        val key = assertNotNull(session.addComponent(emptyList(), ChildOf()))
        session.sync()
        session.toggle(key, "positionOffset")
        val stored = doc.animation
        val entry = assertNotNull(session.componentEntry(key))
        session.beginEditGesture()
        session.editComponentSpec(key, entry, ChildOf(positionOffset = Vec3f(3f, 0f, 0f)))

        val preview = session.withHeldAnimation(doc.animation)
        assertSame(stored, doc.animation)
        assertSame(stored.attachments, preview.attachments)
        val curves = preview.properties.single().curves
        assertEquals(3f, curves.single { it.channel == 0 }.keys.single().value)
        val original = stored.properties.single().curves
        assertEquals(original.filter { it.channel != 0 }, curves.filter { it.channel != 0 })
        assertNotNull(session.drivenValue(key, "positionOffset", entry.spec)).write(mapOf(1 to 5f))
        session.endEditGesture()
        val shown = session.shownSpec(key, entry.spec) as ComponentConfig
        assertEquals(Vec3f(3f, 5f, 0f), shown["positionOffset"])
        assertTrue(doc.history.undo())
        assertSame(stored, session.withHeldAnimation(doc.animation))
        assertTrue(doc.history.redo())
        assertEquals(3f, ((session.shownSpec(key, entry.spec) as ComponentConfig)["positionOffset"] as Vec3f).x)
        session.timeline.applyCurrentTime(1f)
        assertSame(stored, session.withHeldAnimation(doc.animation))
    }

    @Test
    fun sceneKeysSurviveRecordingHoldAndReopeningWithoutChangingTheRoot() {
        Scene(SceneContext.SERVER_DATA, SceneMotionPreview()).use { scene ->
            val root = scene.create("rig")
            val local = NodeAnimationTrack(property = position, curves = curves)
            val doc = document(AnimationAsset(nodes = listOf(local)))
            val session = AnimationTimelineSession(doc) { root }
            val owner = SceneAddress.scene()
            session.sync()
            session.listing.select(emptyList(), emptyList(), sceneMotion = true)
            session.editBone(owner, position, Vec3f(3f, 0f, 0f))
            assertEquals(listOf(local), doc.animation.nodes)
            assertTrue(session.withHeldAnimation(doc.animation).nodes.none { it.property == NodeTrackProperty.SCALE })
            session.keyPicked(emptyList(), null, sceneMotion = true)
            session.timeline.isRecording = true
            session.editBone(owner, NodeTrackProperty.ROTATION, Vec3f(0f, 30f, 0f))
            val saved = AnimationFormat.read(doc.encode())
            assertEquals(local, saved.nodes.single { it.target == null })
            val tracks = saved.nodes.filter { it.target == owner }
            assertEquals(setOf(position, NodeTrackProperty.ROTATION), tracks.map { it.property }.toSet())
            assertEquals(3f, tracks.single { it.property == position }.valueAt(0f).x, 1e-5f)
            assertEquals(30f, tracks.single { it.property == NodeTrackProperty.ROTATION }.valueAt(0f).y, 1e-4f)
            val reopened = AnimationTimelineSession(document(saved)) { root }
            reopened.sync()
            val paste = reopened.listing.resolvePasteTracks(setOf(boneId(owner, position), boneId(owner, NodeTrackProperty.SCALE)))
            assertEquals(setOf(boneId(owner, position)), paste.keys)
        }
    }
}
