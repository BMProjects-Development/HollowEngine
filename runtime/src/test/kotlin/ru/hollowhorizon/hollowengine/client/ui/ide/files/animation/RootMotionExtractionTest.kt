package ru.hollowhorizon.hollowengine.client.ui.ide.files.animation

import androidx.compose.runtime.mutableStateOf
import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.animations.*
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.Linear
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.ui.*
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.timeline.ui.HollowTimelineEditor
import ru.hollowhorizon.hollowengine.client.ui.style.compileHss
import ru.hollowhorizon.hollowengine.client.utils.Axis
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.animation.NodeTrackProperty.*
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.ModelPrefabImporter
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.scene.pose.SceneAnimationSample
import ru.hollowhorizon.hollowengine.common.utils.math.*
import java.util.UUID
import kotlin.test.*

class RootMotionExtractionTest {
    private val hips = SceneAddress.self("Armature", "Hips")
    private val sceneTarget = SceneAddress.scene()
    private fun axis(channel: Int, end: Float, start: Float = 0f) = TrackCurve(channel, keys = listOf(
        CurveKey(0f, start, CurveInterpolation.LINEAR), CurveKey(1f, end)))
    private fun track(property: NodeTrackProperty, vararg curves: TrackCurve, address: SceneAddress = hips) =
        NodeAnimationTrack(property = property, curves = curves.toList(), target = address)

    private fun pose(root: SceneObject, asset: AnimationAsset, time: Float): Mat4f {
        SceneAnimationSample(root, AuthoredAnimationClip("test:motion", asset), time).evaluate()
        return Mat4f(root.resolveAddress(hips)!!.worldTransform)
    }

    private fun rig(block: (SceneObject, SceneObject, SceneObject) -> Unit) {
        Scene(SceneContext.SERVER, SceneMotionPreview()).use { scene ->
            val owner = scene.create("actor")
            val parent = owner.create("Armature")
            block(owner, parent, parent.create("Hips"))
        }
    }

    @Test
    fun scaledTranslationKeepsHandlesAndBobAndStartsAtZero() = rig { root, parent, source ->
        parent.localTransform.scale(0.01f)
        val x = TrackCurve(keys = listOf(
            CurveKey(0f, 20f, outTime = 0.3f, outValue = 15f),
            CurveKey(1f, 220f, inTime = -0.4f, inValue = -50f)))
        val y = axis(1, 4f)
        val fixedArmature = track(POSITION, axis(0, 0f), address = SceneAddress.self("Armature"))
        val clip = AnimationAsset(nodes = listOf(fixedArmature, track(POSITION, x, y)))
        val result = RootMotionExtraction(clip, root).extract(source, RootMotionOptions())
        assertSame(fixedArmature, result.nodes.first())
        val motion = result.nodes.single { it.target == sceneTarget }.curves.single()
        assertEquals(0f, motion.keys.first().value)
        assertEquals(2f, motion.keys.last().value)
        assertEquals(-0.5f, motion.keys.last().inValue)
        assertEquals(0.3f, motion.keys.first().outTime)
        val remaining = result.nodes.single { it.target == hips }
        assertEquals(y, remaining.curves.single { it.channel == 1 })
        assertEquals(20f, remaining.valueAt(1f).x)
        for (i in 0..15) assertMatrixNear(pose(root, clip, i / 15f), pose(root, result, i / 15f))
    }

    @Test
    fun parentTurnAndAbsoluteOriginPreserveTheWorldPoseBetweenKeys() = rig { root, parent, source ->
        parent.localTransform.translate(2f, 0f, 1f).rotate(35f.deg, Vec3f.Y_AXIS)
        source.localTransform.translate(0.5f, 1.5f, 0f).rotate(10f.deg, Vec3f.X_AXIS)
        val clip = AnimationAsset(nodes = listOf(
            track(ROTATION, axis(1, 90f), address = SceneAddress.self("Armature")),
            track(POSITION, axis(0, 3f, 0.5f)).copy(absoluteOrigin = true),
            track(ROTATION, axis(0, 25f)),
        ))
        val expected = (0..60).map { pose(root, clip, it / 60f) }
        val converted = RootMotionExtraction(clip, root).extract(source, RootMotionOptions())
        val saved = AnimationFormat.read(AnimationFormat.write(converted))
        assertEquals(2, saved.nodes.count { it.target == sceneTarget })
        val travel = SceneTrajectory().between(saved, 0f, 1f)
        assertEquals((expected.last().m03 - expected.first().m03).toDouble(), travel.offset.x, 0.001)
        assertEquals((expected.last().m23 - expected.first().m23).toDouble(), travel.offset.z, 0.001)
        for (i in expected.indices) assertMatrixNear(expected[i], pose(root, saved, i / 60f))
    }

    @Test
    fun quarterTurnLoopsAndRollStaysOnTheModel() = rig { root, _, source ->
        val roll = axis(0, 360f)
        val corner = AnimationAsset(nodes = listOf(track(POSITION, axis(0, 1f)), track(ROTATION, axis(1, 90f))))
        val turned = RootMotionExtraction(corner, root).extract(source, RootMotionOptions())
        val twice = SceneTrajectory().between(turned, 0f, 2f, AnimationPlayMode.Loop)
        assertEquals(1.0, twice.offset.x, 1e-5)
        assertEquals(-1.0, twice.offset.z, 1e-5)

        val rolling = corner.copy(nodes = listOf(corner.nodes.first(), track(ROTATION, roll)))
        val result = RootMotionExtraction(rolling, root).extract(source, RootMotionOptions())
        assertEquals(rolling.nodes.last(), result.nodes.single { it.property == ROTATION })
        val inPlace = result.copy(nodes = result.nodes.filterNot { it.drivesScene })
        assertEquals(0f, pose(root, inPlace, 0.5f).m03)
        assertEquals(-1f, pose(root, inPlace, 0.5f).m11, 1e-5f)

        val host = object : SceneContext by SceneContext.SERVER {
            var accepted = SceneWorldSpace(Vector3d(27_000_000.0, 65.0, 0.0))
            var wall = 27_000_000.125
            override fun worldSpace() = accepted
            override val movement = SceneMovement { desired, _ ->
                desired.also { it.position.x = minOf(wall, it.position.x); accepted = it }
            }
        }
        Scene(host).use { scene ->
            val actor = scene.create("body")
            actor.create("Armature").create("Hips")
            SceneAnimationBinding.bind(actor, result, emptyMap()).use { binding ->
                binding.advance(0.5f)
                repeat(3) { binding.evaluate(0.5f) }
                assertEquals(host.wall, host.accepted.position.x)
                host.wall = Double.POSITIVE_INFINITY
                binding.advance(0.5f)
                assertEquals(27_000_000.625, host.accepted.position.x)
            }
        }
    }

    @Test
    fun importAndExtractionAreOneUndoableEditAndDoNotConfuseTheRootWithTheScene() = rig { root, _, _ ->
        val initial = AnimationAsset(nodes = listOf(track(POSITION, axis(1, 1f), address = SceneAddress.self())))
        val clip = AnimationClip("walk", mapOf(0 to AnimationData(Linear(floatArrayOf(0f, 1f),
            arrayOf(Vec3f.ZERO, Vec3f.X_AXIS)), null, null, null)))
        val incoming = AnimationClipConverter.toAnimationAsset(clip, nodeNames = mapOf(0 to "Hips"))
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(initial))
        val session = AnimationTimelineSession(doc) { root }
        session.sync()
        val merged = AnimationTrackImporter.plan(doc.animation, incoming, setOf(POSITION))
        val action = session.extraction.motion
        action.open(merged)
        action.close()
        assertEquals(initial, doc.animation)
        action.open(merged)
        val request = assertNotNull(action.request)
        val imported = request.choices.keys.single()
        assertEquals("Hips", imported.name)
        action.apply(imported, RootMotionOptions())
        val result = doc.animation
        assertTrue(result.nodes.any { it.target == sceneTarget })
        assertTrue(doc.history.undo())
        assertEquals(initial, doc.animation)
        assertTrue(doc.history.redo())
        assertEquals(result, doc.animation)
        val sceneOnly = AnimationAsset(nodes = listOf(track(POSITION, axis(2, 1f), address = sceneTarget)))
        assertEquals(2, AnimationTrackImporter.importTracks(initial, sceneOnly, setOf(POSITION)).nodes.size)
    }

    @Test
    fun curvedReturnToStartDoesNotSurviveInBothTheBoneAndTheScene() = rig { root, _, source ->
        val arch = TrackCurve(keys = listOf(
            CurveKey(outTime = 0.3f, outValue = 1f),
            CurveKey(1f, 0f, inTime = -0.3f, inValue = 1f),
        ))
        val turn = axis(1, 120f, 30f)
        val clip = AnimationAsset(nodes = listOf(track(POSITION, arch), track(ROTATION, turn)))
        val result = RootMotionExtraction(clip, root).extract(source, RootMotionOptions())
        assertEquals(arch, result.nodes.single { it.property == POSITION }.curves.single())
        assertEquals(90f, result.nodes.single { it.target == sceneTarget && it.property == ROTATION }.valueAt(1f).y)
        assertMatrixNear(pose(root, clip, 0.5f), pose(root, result, 0.5f))
    }

    @Test
    fun steppedTravelInARotatedFrameHoldsUntilTheKey() = rig { root, parent, source ->
        parent.localTransform.rotate(90f.deg, Vec3f.Y_AXIS)
        val step = TrackCurve(keys = listOf(CurveKey(interpolation = CurveInterpolation.CONSTANT), CurveKey(0.7f, 2f)))
        val clip = AnimationAsset(nodes = listOf(track(POSITION, step)))
        val result = RootMotionExtraction(clip, root).extract(source, RootMotionOptions())
        val motion = result.nodes.single { it.target == sceneTarget }
        assertEquals(0f, motion.valueAt(0.69999f).z)
        assertEquals(-2f, motion.valueAt(0.7f).z, 1e-5f)
        assertMatrixNear(pose(root, clip, 0.7f), pose(root, result, 0.7f))
    }

    @Test
    fun existingSceneAxesAndNonTransformTracksSurviveTheEdit() = rig { root, _, source ->
        val vertical = axis(1, 2f)
        val scale = track(SCALE, axis(0, 1.5f, 1f))
        val weight = track(WEIGHTS, axis(0, 1f))
        val other = track(POSITION, axis(0, 1f), address = SceneAddress.scene(UUID.randomUUID()))
        val clip = AnimationAsset(nodes = listOf(track(POSITION, axis(0, 3f)),
            track(POSITION, vertical, address = sceneTarget), scale, weight, other))
        val result = RootMotionExtraction(clip, root).extract(source, RootMotionOptions())
        val scene = result.nodes.single { it.target == sceneTarget }
        assertEquals(listOf(0, 1), scene.curves.map { it.channel })
        assertEquals(vertical, scene.curves.last())
        assertTrue(result.nodes.containsAll(listOf(scale, weight, other)))
    }

    @Test
    fun importedRigUsesItsBindScaleAndBoneNames() {
        val hip = NodeDefinition(1, "Hips", mutableListOf(), TrsTransformF().translate(0f, 90f, 0f))
        val frame = NodeDefinition(0, "Armature", mutableListOf(hip), TrsTransformF().scale(0.01f))
        hip.parent = frame
        val model = buildModel(frame)
        val data = AnimationData(Linear(floatArrayOf(0f, 1f), arrayOf(Vec3f.ZERO, Vec3f(200f, 10f, 0f))), null, null, null)
        val clip = AnimationClip("stride", mapOf(1 to data))
        val imported = AnimationTrackImporter.importFromClip(AnimationAsset.EMPTY, clip, model)
        TestComponentTypes().use { types ->
            types.registerConstraints()
            ModelPrefabImporter.setProvider { model }.use {
                Scene(SceneContext.SERVER, SceneMotionPreview()).use { scene ->
                    val root = scene.create("actor")
                    root.setSceneSource(SceneSource("test:motion_import.glb"))
                    val motion = RootMotionExtraction(imported, root)
                    val result = motion.extract(motion.sources.single(), RootMotionOptions())
                    val sampled = SceneTrajectory().sample(result, 0.75f)
                    assertEquals(1.5, sampled.offset.x, 1e-5)
                    assertEquals(0.975f, pose(root, result, 0.75f).m13, 1e-5f)
                    assertMatrixNear(pose(root, imported, 0.75f), pose(root, result, 0.75f))
                }
            }
        }
    }

    @Test
    fun timelineMenuOpensExtractionWithoutASelectionAndAllowsChangingAxes() = rig { root, _, _ ->
        val clip = AnimationAsset(nodes = listOf(track(POSITION, axis(0, 3f), axis(1, 2f))))
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(clip))
        val session = AnimationTimelineSession(doc) { root }.apply { sync() }
        HollowUiSurface().use { surface ->
            surface.setContent {
                HollowTimelineEditor(session.timeline, refresh = {})
                ClipExtractionDialog(session, "assets/test/animations/walk.anim")
            }
            var now = 0L
            fun frame() = surface.frame(1250f, 800f, -1f, -1f, now.also { now += 16_000_000L })
            fun click(id: String) {
                frame()
                val f = frame()
                val rect = f.layout[assertNotNull(f.nodeByIdentifier(id), id)].rect
                val x = rect.x + rect.width * 0.5f
                val y = rect.y + rect.height * 0.5f
                assertTrue(surface.runtime.mouseClicked(x, y, 0), "$id at $rect")
                surface.runtime.mouseReleased(x, y, 0)
            }
            click("timeline-overflow")
            click("timeline-overflow-menu-item-2")
            click("motion-position-X")
            click("motion-position-Y")
            click("motion-confirm")
            frame()
            assertNull(frame().nodeByIdentifier("overlay-scrim"))
            val extracted = doc.animation.nodes.single { it.target == sceneTarget }
            assertEquals(1, extracted.curves.single().channel)
            assertTrue(doc.history.undo())
            assertEquals(clip, doc.animation)
        }
    }

    @Test
    fun importDialogClosesAfterCommitAndDoesNotOfferDuplicateTracks() = rig { root, _, _ ->
        val source = AnimationAsset(nodes = listOf(track(POSITION, axis(0, 3f))))
        val clips = listOf(AuthoredAnimationClip("stride", source))
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(AnimationAsset.EMPTY))
        val session = AnimationTimelineSession(doc) { root }.apply { sync() }
        val open = mutableStateOf(true)
        val styles = listOf("theme", "buttons", "inspector", "widgets").joinToString("\n") { name ->
            requireNotNull(javaClass.getResourceAsStream("/assets/hollowengine/ui/styles/$name.hss"))
                .bufferedReader().use { it.readText() }
        }
        HollowUiSurface(stylesheet = compileHss(styles)).use { surface ->
            surface.setContent {
                MotionExtractionDialog(session.extraction.motion)
                if (open.value) AnimationTrackImportDialog(session, clips, null) { open.value = false }
            }
            var now = 0L
            fun frame(): HollowUiFrame {
                fun render() = surface.frame(960f, 740f, -1f, -1f, now.also { now += 16_000_000L })
                render()
                return render()
            }
            fun click(id: String): HollowUiFrame {
                val f = frame()
                val rect = f.layout[assertNotNull(f.nodeByIdentifier(id), id)].rect
                val x = rect.x + rect.width * 0.5f
                val y = rect.y + rect.height * 0.5f
                assertTrue(surface.runtime.mouseClicked(x, y, 0), "$id at $rect")
                surface.runtime.mouseReleased(x, y, 0)
                return frame()
            }
            fun checkButtons(f: HollowUiFrame, prefix: String) {
                val cancel = f.layout[assertNotNull(f.nodeByIdentifier("$prefix-cancel"))].rect
                val confirm = f.layout[assertNotNull(f.nodeByIdentifier("$prefix-confirm"))].rect
                assertTrue(cancel.width > 0 && cancel.height > 0)
                assertEquals(cancel.width, confirm.width, 1f)
                assertEquals(cancel.height, confirm.height)
                assertTrue(cancel.x + cancel.width <= confirm.x)
            }
            checkButtons(frame(), "import-tracks")
            val committed = click("import-tracks-confirm")
            assertFalse(open.value)
            assertNull(committed.nodeByIdentifier("overlay-scrim"))
            assertEquals(source.nodes, doc.animation.nodes)
            open.value = true
            assertTrue("disabled" in assertNotNull(frame().nodeByIdentifier("import-tracks-confirm")).tags)
            click("import-tracks-cancel")
            assertTrue(doc.history.undo())
            open.value = true
            click("insp-check-row")
            val pending = click("import-tracks-confirm")
            assertFalse(open.value)
            checkButtons(pending, "motion")
            assertEquals(AnimationAsset.EMPTY, doc.animation)
            val extracted = click("motion-confirm")
            assertNull(extracted.nodeByIdentifier("overlay-scrim"))
            assertTrue(doc.animation.nodes.any { it.target == sceneTarget })
            assertTrue(doc.history.undo())
            assertEquals(AnimationAsset.EMPTY, doc.animation)
        }
    }

    @Test
    fun severalTurnsBetweenKeysDoNotAliasToAStationaryPose() = rig { root, parent, source ->
        parent.localTransform.rotate(25f.deg, Vec3f.Y_AXIS)
        val clip = AnimationAsset(nodes = listOf(track(ROTATION, axis(1, 1440f))))
        val result = RootMotionExtraction(clip, root).extract(source, RootMotionOptions())
        val spin = result.nodes.single { it.target == sceneTarget }
        assertEquals(1440f, spin.valueAt(1f).y, 0.01f)
        assertMatrixNear(pose(root, clip, 0.237f), pose(root, result, 0.237f))
    }

    @Test
    fun inPlaceWalkDoesNotInventForwardMotionAndAllowsRetryOnTheVerticalAxis() = rig { root, _, source ->
        val bob = TrackCurve(1, keys = listOf(CurveKey(0f, 0f), CurveKey(0.5f, -0.03125f), CurveKey(1f, 0f)))
        val original = AnimationAsset(nodes = listOf(track(POSITION, axis(0, 0f), bob, axis(2, 0f))))
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(original))
        val action = AnimationTimelineSession(doc) { root }.extraction.motion
        action.open()
        assertEquals(MotionProblem.NO_MOTION, assertFailsWith<MotionExtractionException> {
            action.apply(source, RootMotionOptions())
        }.problem)
        assertEquals(original, doc.animation)
        assertNotNull(action.request)
        action.apply(source, RootMotionOptions(position = setOf(Axis.Y)))
        assertNull(action.request)
        val motion = doc.animation.nodes.single { it.target == sceneTarget }
        assertEquals(1, motion.curves.single().channel)
        assertEquals(-0.03125, SceneTrajectory().sample(doc.animation, 0.5f).offset.y, 1e-6)
    }

    @Test
    fun reimportAfterCompensationReportsTheRestoredBoneAndProtectsSceneKeys() = rig { root, _, source ->
        val original = AnimationAsset(nodes = listOf(track(POSITION, axis(0, 3f)), track(ROTATION, axis(2, 15f))))
        val moved = RootMotionExtraction(original, root).extract(source, RootMotionOptions())
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(moved))
        val action = AnimationTimelineSession(doc) { root }.extraction.motion
        val properties = setOf(POSITION, ROTATION)
        val missing = AnimationTrackImporter.plan(doc.animation, original, properties)
        assertEquals(1, missing.added)
        assertEquals(1, missing.skipped)
        assertEquals(POSITION, missing.imported.single().property)
        val replace = AnimationTrackImporter.plan(doc.animation, original, properties,
            mode = AnimationTrackImporter.ConflictMode.REPLACE_EXISTING)
        assertEquals(1, replace.replaced)
        assertEquals(1, replace.added)
        for (plan in listOf(missing, replace)) {
            action.open(plan)
            assertTrue(assertNotNull(action.request).hasSceneMotion)
            assertEquals(MotionProblem.CONFLICT, assertFailsWith<MotionExtractionException> {
                action.apply(source, RootMotionOptions())
            }.problem)
            assertEquals(moved, doc.animation)
            assertFalse(doc.history.undo())
        }
    }

    @Test
    fun embeddedClipDoesNotInheritMotionFromAnUnrelatedFileWithTheSameName() = rig { root, _, _ ->
        val name = "embedded_stride"
        val target = PoseTarget.forHierarchy(root, mapOf(name to AnimationClip(name, emptyMap())))
        val wrapper = AnimationAsset(clips = listOf(AnimationClipPlacement(clip = name)))
        AnimationAssets.put("minecraft:$name.anim", AnimationAsset(nodes = listOf(track(POSITION, axis(0, 3f), address = sceneTarget))))
        try {
            assertEquals(0.0, SceneTrajectory(target).sample(wrapper, 1f).offset.x, 1e-5)
        } finally {
            AnimationAssets.invalidate("minecraft:$name.anim")
        }
    }

    @Test
    fun modelCompanionsOverrideEveryClipReferenceWithinTheirOwnRig() = rig { root, _, _ ->
        val builtin = AnimationClip("stride", emptyMap())
        val model = buildModel().copy(animations = listOf(builtin))
        val owner = "test:models/runner.gltf"
        val id = "$owner#stride.anim"
        val roll = "$owner#roll.anim"
        val authored = AnimationAsset(nodes = listOf(track(POSITION, axis(0, 1f), address = sceneTarget)))
        TestComponentTypes().use { types ->
            types.registerConstraints()
            ModelPrefabImporter.setProvider { model }.use {
                val runner = root.create("runner")
                runner.setSceneSource(SceneSource(owner))
                val target = PoseTarget.forHierarchy(runner, model.animationsByName)
                val stage = PoseTarget.forHierarchy(runner)
                assertSame(builtin, stage.resolveAnimation("stride", client = false))
                assertSame(builtin, stage.resolveAnimation("$owner#stride", client = false))
                val other = PoseTarget.forHierarchy(root, model.animationsByName)
                assertSame(builtin, target.resolveAnimation("stride"))
                try {
                    AnimationAssets.put(id, authored)
                    AnimationAssets.put(roll, authored.copy(duration = 2f))
                    assertEquals(authored, stage.resolveAnimation("stride", client = false)?.asset)
                    for (client in listOf(false, true)) {
                        for (name in listOf("stride", "$owner#stride", id, "$owner.hemeta/stride.anim")) {
                            assertEquals(authored, target.resolveAnimation(name, client)?.asset, name)
                        }
                        assertSame(builtin, other.resolveAnimation("stride", client))
                        assertNull(other.resolveAnimation("roll", client))
                        assertEquals(2f, target.resolveAnimation("roll", client)?.duration)
                        assertEquals(2f, other.resolveAnimation(roll, client)?.duration)
                        assertEquals(setOf("stride", "roll"), ModelAnimations.names(owner, model.animationsByName.keys, client))
                    }
                    val wrapper = AnimationAsset(clips = listOf(AnimationClipPlacement(clip = "stride", length = 1f)))
                    assertEquals(1.0, SceneTrajectory(target).sample(wrapper, 1f).offset.x, 1e-5)
                    AnimationAssets.put(id, authored.copy(duration = 3f))
                    assertEquals(3f, target.resolveAnimation("stride")?.duration)
                    assertEquals(3f, ModelAnimations.resolve("stride", owner, client = false)?.duration)
                    assertEquals(3f, AnimationClipCatalog.sourceDurationOf("stride", runner, ""))
                } finally {
                    AnimationAssets.invalidate(id)
                    AnimationAssets.invalidate(roll)
                }
                assertSame(builtin, target.resolveAnimation("stride"))
                assertSame(builtin, other.resolveAnimation("$owner#stride", client = false))
            }
        }
    }

    @Test
    fun staleDialogAndAnImportThatSkippedAllTracksCannotRewriteTheDocument() = rig { root, _, source ->
        val original = AnimationAsset(nodes = listOf(track(POSITION, axis(0, 2f))))
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(original))
        val action = AnimationTimelineSession(doc) { root }.extraction.motion
        val skipped = AnimationTrackImporter.plan(doc.animation, original, setOf(POSITION))
        action.open(skipped)
        assertTrue(assertNotNull(action.request).choices.isEmpty())
        action.open()
        doc.edit { it.copy(duration = 3f) }
        assertEquals(MotionProblem.CHANGED, assertFailsWith<MotionExtractionException> {
            action.apply(source, RootMotionOptions())
        }.problem)
        assertEquals(original.copy(duration = 3f), doc.animation)
    }

    @Test
    fun collisionsAndLockedTracksLeaveTheOriginalUntouched() = rig { root, _, source ->
        val walk = track(POSITION, axis(0, 1f))
        val locked = walk.copy(editing = TrackEditing(locked = true))
        val conflict = walk.copy(target = sceneTarget)
        fun check(problem: MotionProblem, vararg tracks: NodeAnimationTrack) {
            val clip = AnimationAsset(nodes = tracks.toList())
            assertEquals(problem, assertFailsWith<MotionExtractionException> {
                RootMotionExtraction(clip, root).extract(source, RootMotionOptions())
            }.problem)
        }
        check(MotionProblem.LOCKED, locked)
        check(MotionProblem.CONFLICT, walk, conflict)
        check(MotionProblem.NO_MOTION, track(POSITION, axis(1, 2f)))
        val copy = RootMotionExtraction(AnimationAsset(nodes = listOf(locked)), root)
            .extract(source, RootMotionOptions(compensate = false))
        assertEquals(locked, copy.nodes.first())
    }
}
