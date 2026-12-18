package ru.hollowhorizon.hollowengine.common.animation

import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.CsvSource
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.editor.GizmoEditMode
import ru.hollowhorizon.hollowengine.client.editor.GizmoTransformValues
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.models.bedrock.BedrockContext
import ru.hollowhorizon.hollowengine.client.models.internal.Model
import ru.hollowhorizon.hollowengine.client.models.internal.ModelSceneInstance
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.internal.Scene as ModelScene
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AnimationData
import ru.hollowhorizon.hollowengine.client.models.internal.animations.AuthoredAnimationClip
import ru.hollowhorizon.hollowengine.client.models.internal.animations.interpolations.Interpolator
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.client.models.internal.animator.applyAnimationPose
import ru.hollowhorizon.hollowengine.client.models.renderModelNode
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdeAnimationDocument
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationBoneGizmoTarget
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationClipCatalog
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.AnimationTimelineSession
import ru.hollowhorizon.hollowengine.common.files.CompanionMeta
import ru.hollowhorizon.hollowengine.common.models.AnimationPlayMode
import ru.hollowhorizon.hollowengine.common.models.BoneMask
import ru.hollowhorizon.hollowengine.common.models.LayerBlendMode
import ru.hollowhorizon.hollowengine.common.models.setModelSource
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.pose.ScenePoseModel
import ru.hollowhorizon.hollowengine.common.scene.pose.SceneAnimationSample
import ru.hollowhorizon.hollowengine.common.scene.pose.poseEngine
import ru.hollowhorizon.hollowengine.common.utils.math.QuatF
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerRotationXyz
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class AnimationNlaClipsTest {
    private val leg = renderModelNode(
        NodeDefinition(index = 0, name = "leg", children = mutableListOf(), transform = TrsTransformF()),
    )
    private val arm = renderModelNode(
        NodeDefinition(index = 1, name = "arm", children = mutableListOf(), transform = TrsTransformF()),
    )
    private val head = renderModelNode(
        NodeDefinition(index = 2, name = "head", children = mutableListOf(), transform = TrsTransformF()),
    )

    private fun linearPosClip(
        name: String,
        duration: Float,
        legRate: Float,
        armRate: Float,
        headRate: Float = 0f,
    ): AnimationClip {
        fun channel(rate: Float): AnimationData = AnimationData(
            translation = object : Interpolator<Vec3f> {
                override val duration: Float = duration
                override fun compute(time: Float, context: BedrockContext) = Vec3f(time * rate, 0f, 0f)
            },
            rotation = null,
            scale = null,
            weights = null,
        )

        val map = LinkedHashMap<Int, AnimationData>()
        if (legRate != 0f) map[0] = channel(legRate)
        if (armRate != 0f) map[1] = channel(armRate)
        if (headRate != 0f) map[2] = channel(headRate)
        return AnimationClip(name, map, duration)
    }

    @Test
    fun cancelledGestureRestoresRecordedKeysAndHeldPreview() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("root")
            val bone = root.create("arm")
            val doc = HollowIdeAnimationDocument(AnimationFormat.write(AnimationAsset(duration = 2f)))
            val session = AnimationTimelineSession(doc) { root }
            session.sync(Unit)
            val target = session.addressFor(bone, root)
            val original = doc.animation
            session.timeline.isRecording = true
            session.beginEditGesture()
            session.editBone(target, NodeTrackProperty.POSITION, Vec3f(2f, 0f, 0f))
            assertTrue(doc.animation.nodes.isNotEmpty())
            session.restartEditGesture()
            session.endEditGesture()
            assertEquals(original, doc.animation)
            assertFalse(doc.isModified)
            assertFalse(doc.history.canUndo)

            session.timeline.isRecording = false
            session.editBone(target, NodeTrackProperty.POSITION, Vec3f(1f, 0f, 0f))
            val position = doc.history.position
            session.beginEditGesture()
            session.editBone(target, NodeTrackProperty.POSITION, Vec3f(3f, 0f, 0f))
            session.restartEditGesture()
            session.endEditGesture()
            assertEquals(1f, session.bonePose(target).position.x)
            assertEquals(position, doc.history.position)
            assertEquals(original, doc.animation)
        }
    }

    @ParameterizedTest
    @CsvSource(
        "Loop,         0.25, 2, 0.50,",
        "Loop,         0.25, 2, 1.00, 0.25",
        "Loop,         0.25, 2, 1.50, 0.25",
        "ClampForever, 0,    1, 4.50, 1.00",
        "Once,         0,    1, 1.60, 0.60",
        "Once,         0,    1, 2.50,",
        "PingPong,     0,    1, 1.75, 0.75",
        "PingPong,     0,    1, 2.25, 0.75",
    )
    fun `play mode maps trimmed and scaled time into a one second clip`(
        mode: AnimationPlayMode, trim: Float, speed: Float, time: Float, expected: Float?,
    ) {
        val clip = AnimationClipPlacement(clip = "walk", start = 1f, length = 5f, trimIn = trim, speed = speed, playMode = mode)
        val actual = clip.localTimeAt(time, 1f)
        if (expected == null) assertNull(actual) else assertEquals(expected, assertNotNull(actual), 1e-4f)
    }

    @Test
    fun `overlapping clips on the same row auto-crossfade with normalized S-curve weights`() {
        val first = AnimationClipPlacement(id = "a", clip = "walk", row = 0, start = 0f, length = 2f)
        val second = AnimationClipPlacement(id = "b", clip = "run", row = 0, start = 1f, length = 2f)

        val mid = AnimationNla.evaluateRow(listOf(first, second), time = 1.5f)
        assertEquals(2, mid.size)
        assertEquals(0.5f, mid[0].weight, 1e-4f)
        assertEquals(0.5f, mid[1].weight, 1e-4f)

        val quarter = AnimationNla.evaluateRow(listOf(first, second), time = 1.25f)
        assertEquals(1f, quarter[0].weight + quarter[1].weight, 1e-4f)
        assertTrue(quarter[0].weight > quarter[1].weight)

        val left = AnimationClipPlacement(id = "l", clip = "walk", row = 0, start = 0f, length = 1f)
        val right = AnimationClipPlacement(id = "r", clip = "run", row = 0, start = 1f, length = 1f)
        val boundary = AnimationNla.evaluateRow(listOf(left, right), time = 1f)
        assertEquals(1, boundary.size)
        assertEquals("r", boundary.single().placement.id)
    }

    @Test
    fun `multi-row override mask, additive layer, and manual node keys compose deterministically`() {
        val target = PoseTarget(
            poseNodesByIndex = mapOf(0 to leg, 1 to arm, 2 to head),
            animations = mapOf(
                "walk" to linearPosClip("walk", duration = 1f, legRate = 2f, armRate = 1f, headRate = 1f),
                "wave" to linearPosClip("wave", duration = 1f, legRate = 99f, armRate = 10f),
                "talk" to linearPosClip("talk", duration = 1f, legRate = 0f, armRate = 0f, headRate = 4f),
            ),
        )

        val composed = AnimationAsset(
            duration = 3f,
            clips = listOf(
                AnimationClipPlacement(
                    clip = "walk",
                    row = 0,
                    start = 0f,
                    length = 3f,
                    playMode = AnimationPlayMode.Loop
                ),
                AnimationClipPlacement(
                    clip = "wave",
                    row = 1,
                    start = 0f,
                    length = 3f,
                    blendMode = LayerBlendMode.Override,
                    mask = BoneMask.of("arm"),
                ),
                AnimationClipPlacement(
                    clip = "talk",
                    row = 2,
                    start = 0f,
                    length = 3f,
                    blendMode = LayerBlendMode.Additive,
                    weight = 0.5f,
                ),
            ),
            nodes = listOf(
                NodeAnimationTrack(
                    node = "arm",
                    property = NodeTrackProperty.POSITION,
                    curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 0.5f, CurveInterpolation.CONSTANT)))),
                ),
            ),
        )

        val pose = AuthoredAnimationClip("composed", composed).samplePose(target, 1.5f, setOf(0, 1, 2))
        assertEquals(1.0f, pose[0]!!.translation!!.x, 1e-4f)
        assertEquals(5.5f, pose[1]!!.translation!!.x, 1e-4f)
        assertEquals(1.5f, pose[2]!!.translation!!.x, 1e-4f)
    }

    @Test
    fun `cyclic nested anim references terminate safely without infinite recursion`() {
        val idA = "hollowengine:test_cycle_a"
        val idB = "hollowengine:test_cycle_b"
        val assetA = AnimationAsset(
            duration = 1f,
            clips = listOf(AnimationClipPlacement(clip = idB, start = 0f, length = 1f)),
            nodes = listOf(
                NodeAnimationTrack(
                    node = "leg",
                    property = NodeTrackProperty.POSITION,
                    curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 1.5f, CurveInterpolation.CONSTANT)))),
                ),
            ),
        )
        val assetB = AnimationAsset(
            duration = 1f,
            clips = listOf(AnimationClipPlacement(clip = idA, start = 0f, length = 1f)),
            nodes = listOf(
                NodeAnimationTrack(
                    node = "arm",
                    property = NodeTrackProperty.POSITION,
                    curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 2.5f, CurveInterpolation.CONSTANT)))),
                ),
            ),
        )
        AnimationAssets.put(idA, assetA)
        AnimationAssets.put(idB, assetB)

        val target = PoseTarget(mapOf(0 to leg, 1 to arm))
        val pose = AuthoredAnimationClip("cycle", assetA).samplePose(target, 0.5f, setOf(0, 1))
        assertEquals(1.5f, pose[0]!!.translation!!.x, 1e-4f)
        assertEquals(2.5f, pose[1]!!.translation!!.x, 1e-4f)

        val moments = ArrayList<AnimationMoment>()
        AnimationNla.collectMoments(assetA, 0.5f, 1f, target, client = true, out = moments)
        assertEquals(2, moments.size)
    }

    @Test
    fun `AnimationFormat serializes and deserializes NLA clip placements`() {
        val original = AnimationAsset(
            previewTarget = "hollowengine:models/npc.gltf",
            duration = 4f,
            clips = listOf(
                AnimationClipPlacement(
                    id = "clip-1",
                    clip = "walk",
                    row = 0,
                    start = 0.25f,
                    length = 2.5f,
                    trimIn = 0.1f,
                    speed = 1.25f,
                    playMode = AnimationPlayMode.Loop,
                    blendMode = LayerBlendMode.Additive,
                    mask = BoneMask.of("arm", "!head"),
                    weight = 0.8f,
                    fadeIn = 0.2f,
                    fadeOut = 0.3f,
                    weightCurve = listOf(CurveKey(0f, 0.5f), CurveKey(2.5f, 1f)),
                ),
            ),
        )

        val bytes = AnimationFormat.write(original)
        assertTrue(ScenePrefab.isBinaryNbt(bytes), "Expected .anim serialization to use binary NBT")
        val restored = AnimationFormat.read(bytes)
        assertEquals(1, restored.clips.size)
        val clip = restored.clips.single()
        assertNotNull(clip)
        assertEquals("clip-1", clip.id)
        assertEquals("walk", clip.clip)
        assertEquals(1.25f, clip.speed, 1e-4f)
        assertEquals(0.1f, clip.trimIn, 1e-4f)
        assertEquals(AnimationPlayMode.Loop, clip.playMode)
        assertEquals(LayerBlendMode.Additive, clip.blendMode)
        assertEquals(setOf("arm"), clip.mask.includes)
        assertEquals(setOf("head"), clip.mask.excludes)
        assertEquals(2, clip.weightCurve.size)
    }

    @Test
    fun `collectAnimatableNodeNames handles plain prefab roots without model source safely`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("prefab")
            val npc = root.importSynthetic("pivot").importChild("NPC_Guard")
            npc.create("right_arm").setModelSource(NodeDefinition(0, "RightArm", mutableListOf(), TrsTransformF()))

            val names = AnimationClipCatalog.collectAnimatableNodeNames(root)
            assertEquals(listOf("NPC_Guard", "RightArm"), names)

            val targets = AnimationClipCatalog.collectTargetOptions(root)
            assertEquals(listOf(emptyList(), listOf("NPC_Guard")), targets.map { it.path })
        }
    }

    @Test
    fun `object-scoped NLA clips live inside their object TrackGroup alongside keyframes`() {
        val npcPath = listOf("NPC_Guard")
        val asset = AnimationAsset(
            duration = 3f,
            clips = listOf(
                AnimationClipPlacement(id = "root-clip", clip = "idle", start = 0f, length = 2f),
                AnimationClipPlacement(id = "npc-clip", clip = "walk", target = SceneAddress.self(npcPath), start = 0.5f, length = 2f),
            ),
            nodes = listOf(
                NodeAnimationTrack(
                    node = "NPC_Guard",
                    property = NodeTrackProperty.POSITION,
                    curves = listOf(TrackCurve(0, keys = listOf(CurveKey(0f, 1f)))),
                ),
            ),
        )
        val doc = HollowIdeAnimationDocument(AnimationFormat.write(asset))
        val session = AnimationTimelineSession(doc) { null }
        session.sync(Unit)

        assertEquals(listOf("root-clip"), session.clips.rootLane.segments.map { it.id })
        val npcGroup = session.timeline.groups.firstOrNull { group ->
            group.lanes.any { lane -> lane.segments.any { it.id == "npc-clip" } }
        }
        assertNotNull(npcGroup, "Expected NPC_Guard clip lane inside its TrackGroup")
        assertEquals("NPC_Guard", npcGroup.nameState)
        val keyed = npcGroup.properties.single { property -> property.curves.any { it.keyframes.isNotEmpty() } }
        assertEquals(1f, keyed.curves.first().keyframes.single().value)

        session.listing.activeScope = "clips"
        assertTrue(npcGroup.lanes.first().isListed)
        assertTrue(npcGroup.properties.none { it.isListed })

        session.listing.activeScope = "bones"
        assertFalse(npcGroup.lanes.first().isListed)
        assertTrue(npcGroup.properties.any { it.isListed })

        session.listing.activeScope = "playback"
        assertTrue(session.clips.rootLane.isFiltered)
        assertFalse(session.playback.eventLane.isFiltered)
        assertFalse(npcGroup.lanes.first().isListed)
        session.listing.activeScope = "clips"
        assertTrue(session.playback.eventLane.isFiltered)
        session.timeline.onHideLane!!.invoke(npcGroup.lanes.first())
        session.listing.activeScope = "bones"
        session.listing.activeScope = "clips"
        assertFalse(npcGroup.lanes.first().isListed)
        session.listing.showAll()
        assertTrue(npcGroup.lanes.first().isListed)
    }

    @Test
    fun `gizmo auto-keying over active NLA clip records exact additive delta for translation and rotation`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("root")
            val bone = root.create("arm")
            bone.setModelSource(
                NodeDefinition(
                    index = 0,
                    name = "arm",
                    children = mutableListOf(),
                    transform = TrsTransformF()
                )
            )

            val clipPoseRot = eulerRotationXyz(Vec3f(0f, 30f, 0f))
            val clipData = AnimationData(
                translation = object : Interpolator<Vec3f> {
                    override val duration = 1f
                    override fun compute(time: Float, context: BedrockContext) = Vec3f(2f, 0f, 0f)
                },
                rotation = object : Interpolator<QuatF> {
                    override val duration = 1f
                    override fun compute(time: Float, context: BedrockContext) = clipPoseRot
                },
                scale = null,
                weights = null,
            )
            val target = PoseTarget(
                poseNodesByIndex = mapOf(0 to bone),
                animations = mapOf("walk" to AnimationClip("walk", mapOf(0 to clipData), duration = 1f)),
                root = root,
            )

            val initial = AnimationAsset(
                duration = 2f,
                clips = listOf(AnimationClipPlacement(id = "c1", clip = "walk", start = 0f, length = 2f)),
            )
            val doc = HollowIdeAnimationDocument(AnimationFormat.write(initial))
            val session = AnimationTimelineSession(doc) { root }
            session.sync(Unit)
            session.timeline.applyCurrentTime(0.5f)
            session.timeline.isRecording = true

            target.resetPose()
            applyAnimationPose(
                AuthoredAnimationClip("edit", doc.animation).samplePose(target, 0.5f, setOf(0)),
                target,
                LayerBlendMode.Override,
                1f,
            )
            assertEquals(2f, bone.localTransform.translation.x, 1e-4f)

            val desiredPos = Vec3f(3.5f, 1.0f, 0f)
            val desiredRot = eulerRotationXyz(Vec3f(0f, 75f, 0f))

            val translateGizmo = AnimationBoneGizmoTarget(session, bone)
            translateGizmo.place(
                GizmoTransformValues(
                    desiredPos,
                    translateGizmo.values.rotation,
                    translateGizmo.values.scale,
                ),
                GizmoEditMode.TRANSLATE,
            )

            target.resetPose()
            applyAnimationPose(
                AuthoredAnimationClip("edit", doc.animation).samplePose(target, 0.5f, setOf(0)),
                target,
                LayerBlendMode.Override,
                1f,
            )
            val rotateGizmo = AnimationBoneGizmoTarget(session, bone)
            rotateGizmo.place(
                GizmoTransformValues(
                    rotateGizmo.values.translation,
                    desiredRot,
                    rotateGizmo.values.scale,
                ),
                GizmoEditMode.ROTATE,
            )

            target.resetPose()
            applyAnimationPose(
                AuthoredAnimationClip("edit", doc.animation).samplePose(target, 0.5f, setOf(0)),
                target,
                LayerBlendMode.Override,
                1f,
            )
            assertEquals(desiredPos.x, bone.localTransform.translation.x, 1e-3f)
            assertEquals(desiredPos.y, bone.localTransform.translation.y, 1e-3f)
            assertEquals(desiredPos.z, bone.localTransform.translation.z, 1e-3f)
            assertTrue(abs(QuatF(bone.localTransform.rotation).dot(desiredRot)) > 0.9995f)
        }
    }

    @Test
    fun `companion hash references roundtrip cleanly and preserve legacy hemeta compatibility`() {
        val legacy = "sandbox:prefabs/npc.prefab.hemeta/cutscene.anim"
        val canonical = CompanionMeta.toHashReference(legacy)
        assertEquals("sandbox:prefabs/npc.prefab#cutscene.anim", canonical)

        val expanded = CompanionMeta.expandHashReference(canonical, ".anim")
        assertEquals(legacy, expanded)

        assertNull(CompanionMeta.expandHashReference("hollowengine:models/hero.gltf#walk", ".anim"))
        assertNull(AnimationAssets.locationOf("hollowengine:models/hero.gltf#walk"))

        assertEquals(
            AnimationAssets.locationOf(legacy),
            AnimationAssets.locationOf(canonical),
        )
        assertEquals("cutscene", AnimationClipCatalog.clipLabel(canonical))
    }

    @Test
    fun `segment clipboard, duplicate, delete, and shared undo history work across multi-selected clips`() {
        val sharedHistory = UndoHistory()
        val initial = AnimationAsset(
            duration = 6f,
            clips = listOf(
                AnimationClipPlacement(id = "c1", clip = "walk", start = 0f, length = 1f),
                AnimationClipPlacement(id = "c2", clip = "run", start = 1.5f, length = 1f),
            ),
        )
        val doc = HollowIdeAnimationDocument(
            AnimationFormat.write(initial),
            history = sharedHistory,
        )
        val session = AnimationTimelineSession(doc) { null }
        session.sync(Unit)
        assertSame(session.timeline.history, sharedHistory)

        assertTrue(session.timeline.selectAllSegments())
        assertEquals(2, session.timeline.selectedSegments.size)
        assertTrue(session.timeline.segmentActions!!.copy(session.timeline.selectedSegments.toList()))
        assertTrue(session.timeline.segmentActions!!.paste(3f))
        assertEquals(4, doc.animation.clips.size)
        val pastedStarts = doc.animation.clips.drop(2).map { it.start }.sorted()
        assertEquals(3f, pastedStarts[0], 1e-4f)
        assertEquals(4.5f, pastedStarts[1], 1e-4f)

        assertTrue(sharedHistory.undo())
        assertEquals(2, doc.animation.clips.size)

        session.sync(Unit)
        assertTrue(session.timeline.selectAllSegments())
        assertTrue(session.timeline.segmentActions!!.duplicate(session.timeline.selectedSegments.toList()))
        assertEquals(4, doc.animation.clips.size)
        assertTrue(session.timeline.segmentActions!!.delete(session.timeline.selectedSegments.toList()))
        assertEquals(2, doc.animation.clips.size)

        session.playback.eventLane.isListed = true
        session.playback.sectionLane.isListed = true
        session.listing.hideUnselected()
        assertFalse(session.clips.rootLane.isListed)
        assertFalse(session.playback.eventLane.isListed)
        assertFalse(session.playback.sectionLane.isListed)
    }

    @Test
    fun `ScenePoseEngine notifies attached descendant models when an ancestor poses`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("character")
            val hand = root.create("right_hand")
            val weapon = hand.create("sword")
            val blade = weapon.create("blade")

            var weaponPoseNotifications = 0
            scene.poseEngine.registerModel(object : ScenePoseModel {
                override val root: SceneObject = root
                override val isMounted: Boolean = true
                override fun prepareInstance(): ModelSceneInstance? = null
            })
            scene.poseEngine.registerModel(object : ScenePoseModel {
                override val root: SceneObject = weapon
                override val isMounted: Boolean = true
                override fun prepareInstance(): ModelSceneInstance? = null
                override fun onPosed() {
                    weaponPoseNotifications++
                }
            })

            hand.localTransform.setCompositionOf(Vec3f(1f, 2f, 0f), QuatF.IDENTITY, Vec3f.ONES)
            scene.poseEngine.notifyDescendantModels(root)
            assertEquals(1, weaponPoseNotifications)
            assertEquals(1f, blade.worldTransform.getTranslation().x, 1e-4f)

            hand.localTransform.setCompositionOf(Vec3f(3f, 2f, 0f), QuatF.IDENTITY, Vec3f.ONES)
            scene.poseEngine.notifyDescendantModels(root)
            assertEquals(2, weaponPoseNotifications)
            assertEquals(3f, blade.worldTransform.getTranslation().x, 1e-4f)
        }
    }

    @Test
    fun `multi-model prefab isolates bone indices, discovers per-model clip lanes, and scopes embedded clips`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("prefab")
            val rootDef =
                NodeDefinition(index = 0, name = "hero_spine", children = mutableListOf(), transform = TrsTransformF())
            val rootModel = Model(
                scene = 0,
                scenes = listOf(ModelScene(listOf(rootDef))),
                materials = emptySet(),
                animations = listOf(linearPosClip("hero_walk", duration = 2f, legRate = 1f, armRate = 0f)),
            )
            val rootInstance = ModelSceneInstance.mount(root, rootModel)

            val npcNode = root.create("NPC_Guard")
            val npcDef =
                NodeDefinition(index = 0, name = "guard_spine", children = mutableListOf(), transform = TrsTransformF())
            val npcModel = Model(
                scene = 0,
                scenes = listOf(ModelScene(listOf(npcDef))),
                materials = emptySet(),
                animations = listOf(linearPosClip("guard_salute", duration = 1.5f, legRate = 4f, armRate = 0f)),
            )
            val npcInstance = ModelSceneInstance.mount(npcNode, npcModel)

            var npcPoseMarks = 0
            scene.poseEngine.registerModel(object : ScenePoseModel {
                override val root: SceneObject = root
                override val isMounted: Boolean = true
                override fun prepareInstance(): ModelSceneInstance = rootInstance
            })
            scene.poseEngine.registerModel(object : ScenePoseModel {
                override val root: SceneObject = npcNode
                override val isMounted: Boolean = true
                override fun prepareInstance(): ModelSceneInstance = npcInstance
                override fun onPosed() {
                    npcPoseMarks++
                }
            })

            val rootTarget = rootInstance.poseTarget()
            assertEquals("hero_spine", rootTarget.poseNodesByIndex[0]?.name)

            assertEquals(setOf("hero_walk"), AnimationClipCatalog.embeddedModelClips(root, "").keys)
            assertEquals(setOf("guard_salute"), AnimationClipCatalog.embeddedModelClips(npcNode, "unused:root.gltf").keys)
            assertEquals(1.5f, AnimationClipCatalog.sourceDurationOf("guard_salute", npcNode, "unused:root.gltf"))
            assertNull(AnimationClipCatalog.sourceDurationOf("hero_walk", npcNode, "unused:root.gltf"))

            val emptyDoc = HollowIdeAnimationDocument(AnimationFormat.write(AnimationAsset(duration = 3f)))
            val session = AnimationTimelineSession(emptyDoc) { root }
            session.sync(Unit)
            val npcGroup = session.timeline.groups.firstOrNull { it.nameState == "NPC_Guard" }
            assertNotNull(npcGroup, "Expected automatic TrackGroup for nested mounted model NPC_Guard")
            assertTrue(npcGroup.lanes.isNotEmpty(), "Expected automatic Clips lane inside NPC_Guard TrackGroup")

            val cutscene = AnimationAsset(
                duration = 3f,
                clips = listOf(
                    AnimationClipPlacement(
                        id = "guard-clip",
                        clip = "guard_salute",
                        target = SceneAddress.self("NPC_Guard"),
                        start = 0.5f,
                        length = 1.5f,
                    ),
                ),
            )
            val clip = AuthoredAnimationClip("cutscene", cutscene)
            val rootPose = clip.samplePose(rootTarget, time = 1.0f, allowedNodes = rootTarget.poseNodesByIndex.keys)
            assertNull(rootPose[0], "Nested model clip must not overwrite root bone 0")
            val guardBone = npcInstance.poseNodesByIndex[0]!!
            assertEquals(0f, guardBone.localTransform.translation.x, 1e-4f, "Sampling alone must stay pure without mutating nested models")
            assertEquals(0, npcPoseMarks, "Sampling alone must not invoke onPosed()")

            rootTarget.resetPose()
            rootTarget.apply(rootPose, LayerBlendMode.Override, 1f)
            assertEquals(2f, guardBone.localTransform.translation.x, 1e-4f)
            assertEquals(1, npcPoseMarks)

            val offWindowPose = clip.samplePose(rootTarget, time = 0.1f, allowedNodes = rootTarget.poseNodesByIndex.keys)
            assertEquals(2f, guardBone.localTransform.translation.x, 1e-4f, "Sampling off-window frame must not mutate live nested pose")
            rootTarget.resetPose()
            rootTarget.apply(offWindowPose, LayerBlendMode.Override, 1f)
            assertEquals(0f, guardBone.localTransform.translation.x, 1e-4f)
        }
    }

    @Test
    fun `empty root prefab with two nested models animates identically named Head bones independently and keeps actor transform tracks`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("player_model")
            val char1 = root.create("Character_1")
            val char2 = root.create("Character_2")

            val head1Def =
                NodeDefinition(index = 0, name = "Head", children = mutableListOf(), transform = TrsTransformF())
            val head2Def =
                NodeDefinition(index = 0, name = "Head", children = mutableListOf(), transform = TrsTransformF())
            val inst1 = ModelSceneInstance.mount(char1, Model(0, listOf(ModelScene(listOf(head1Def))), emptySet()))
            val inst2 = ModelSceneInstance.mount(char2, Model(0, listOf(ModelScene(listOf(head2Def))), emptySet()))

            scene.poseEngine.registerModel(object : ScenePoseModel {
                override val root: SceneObject = char1
                override val isMounted: Boolean = true
                override fun prepareInstance(): ModelSceneInstance = inst1
            })
            scene.poseEngine.registerModel(object : ScenePoseModel {
                override val root: SceneObject = char2
                override val isMounted: Boolean = true
                override fun prepareInstance(): ModelSceneInstance = inst2
            })

            val doc = HollowIdeAnimationDocument(AnimationFormat.write(AnimationAsset(duration = 3f)))
            val session = AnimationTimelineSession(doc) { root }
            session.sync(Unit)

            val char2Group = session.timeline.groups.firstOrNull { it.nameState == "Character_2" }
            assertNotNull(char2Group)
            assertTrue(
                char2Group.properties.any { it.id.endsWith("|POSITION") },
                "Expected Character_2 transform tracks immediately",
            )

            val head2Node = inst2.poseNodesByIndex[0]!!
            val head1Node = inst1.poseNodesByIndex[0]!!
            val head2Address = session.addressFor(head2Node, root)
            assertEquals(
                SceneAddress.self(listOf("Character_2", "Head")),
                head2Address,
            )

            session.timeline.applyCurrentTime(0.5f)
            session.timeline.isRecording = true
            session.editBone(head2Address, NodeTrackProperty.ROTATION, Vec3f(0f, 0f, 45f))

            val savedTrack =
                doc.animation.nodes.firstOrNull { it.node == "Head" && it.property == NodeTrackProperty.ROTATION }
            assertNotNull(savedTrack)
            assertEquals(head2Address, savedTrack.target)

            val rootTarget = PoseTarget.forHierarchy(root)
            val sampled = AuthoredAnimationClip("test", doc.animation).samplePose(
                rootTarget,
                0.5f,
                rootTarget.poseNodesByIndex.keys,
            )
            rootTarget.apply(sampled, LayerBlendMode.Override, 1f)

            val expectedRot = eulerRotationXyz(Vec3f(0f, 0f, 45f))
            assertTrue(
                abs(QuatF(head2Node.localTransform.rotation).dot(expectedRot)) > 0.999f,
                "Expected Character_2 Head rotated 45 deg",
            )
            assertTrue(
                abs(QuatF(head1Node.localTransform.rotation).dot(QuatF.IDENTITY)) > 0.999f,
                "Expected Character_1 Head untouched",
            )

            val char2Address = session.addressFor(char2, root)
            session.editBone(char2Address, NodeTrackProperty.POSITION, Vec3f(2f, 0f, 0f))
            rootTarget.resetPose()
            val movedPose = AuthoredAnimationClip("test", doc.animation).samplePose(
                rootTarget,
                0.5f,
                rootTarget.poseNodesByIndex.keys,
            )
            rootTarget.apply(movedPose, LayerBlendMode.Override, 1f)
            assertEquals(2f, char2.localTransform.translation.x, 1e-3f)
            rootTarget.resetPose()
            val frame = SceneAnimationSample(root, AuthoredAnimationClip("test", doc.animation), 0.5f)
            repeat(2) {
                frame.evaluate()
                assertEquals(2f, char2.localTransform.translation.x, 1e-3f)
                assertTrue(abs(QuatF(head2Node.localTransform.rotation).dot(expectedRot)) > 0.999f)
                assertTrue(abs(QuatF(head1Node.localTransform.rotation).dot(QuatF.IDENTITY)) > 0.999f)
            }
        }
    }

    @Test
    fun `nested NLA sampling respects partial Override and Additive weights and referencePose stays side-effect free`() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("stage")
            val npcA = root.create("NPC_A")
            val npcB = root.create("NPC_B")

            fun makeNestedModel(baseX: Float, additiveDeltaX: Float): Model {
                val headDef = NodeDefinition(index = 0, name = "Head", children = mutableListOf(), transform = TrsTransformF())
                val baseClip = AnimationClip(
                    name = "base",
                    nodes = mapOf(
                        0 to AnimationData(
                            translation = object : Interpolator<Vec3f> {
                                override val duration: Float = 2f
                                override fun compute(time: Float, context: BedrockContext) = Vec3f(baseX, 0f, 0f)
                            },
                            rotation = null,
                            scale = null,
                            weights = null,
                        ),
                    ),
                    duration = 2f,
                )
                val addClip = AnimationClip(
                    name = "nod",
                    nodes = mapOf(
                        0 to AnimationData(
                            translation = object : Interpolator<Vec3f> {
                                override val duration: Float = 2f
                                override fun compute(time: Float, context: BedrockContext) =
                                    Vec3f(baseX + additiveDeltaX * (time / 2f), 0f, 0f)
                            },
                            rotation = null,
                            scale = null,
                            weights = null,
                        ),
                    ),
                    duration = 2f,
                )
                return Model(0, listOf(ModelScene(listOf(headDef))), emptySet(), listOf(baseClip, addClip))
            }

            val instA = ModelSceneInstance.mount(npcA, makeNestedModel(baseX = 2f, additiveDeltaX = 4f))
            val instB = ModelSceneInstance.mount(npcB, makeNestedModel(baseX = 10f, additiveDeltaX = 6f))
            var poseMarksA = 0
            var poseMarksB = 0

            scene.poseEngine.registerModel(object : ScenePoseModel {
                override val root: SceneObject = npcA
                override val isMounted: Boolean = true
                override fun prepareInstance(): ModelSceneInstance = instA
                override fun onPosed() { poseMarksA++ }
            })
            scene.poseEngine.registerModel(object : ScenePoseModel {
                override val root: SceneObject = npcB
                override val isMounted: Boolean = true
                override fun prepareInstance(): ModelSceneInstance = instB
                override fun onPosed() { poseMarksB++ }
            })

            val rootTarget = PoseTarget.forHierarchy(root)
            val baseAsset = AnimationAsset(
                duration = 2f,
                clips = listOf(
                    AnimationClipPlacement(id = "a-base", clip = "base", target = SceneAddress.self("NPC_A"), start = 0f, length = 2f),
                    AnimationClipPlacement(id = "b-base", clip = "base", target = SceneAddress.self("NPC_B"), start = 0f, length = 2f),
                ),
            )
            val addAsset = AnimationAsset(
                duration = 2f,
                clips = listOf(
                    AnimationClipPlacement(id = "a-nod", clip = "nod", target = SceneAddress.self("NPC_A"), start = 0f, length = 2f),
                    AnimationClipPlacement(id = "b-nod", clip = "nod", target = SceneAddress.self("NPC_B"), start = 0f, length = 2f),
                ),
            )
            val baseClip = AuthoredAnimationClip("base_cutscene", baseAsset)
            val addClip = AuthoredAnimationClip("add_cutscene", addAsset)
            val headA = instA.poseNodesByIndex[0]!!
            val headB = instB.poseNodesByIndex[0]!!

            val basePose = baseClip.samplePose(rootTarget, time = 1f, allowedNodes = rootTarget.poseNodesByIndex.keys)
            assertEquals(0f, headA.localTransform.translation.x, 1e-4f)
            assertEquals(0f, headB.localTransform.translation.x, 1e-4f)
            assertEquals(0, poseMarksA)
            assertEquals(0, poseMarksB)

            rootTarget.resetPose()
            rootTarget.apply(basePose, LayerBlendMode.Override, 0.5f)
            assertEquals(1f, headA.localTransform.translation.x, 1e-4f)
            assertEquals(5f, headB.localTransform.translation.x, 1e-4f)
            assertEquals(1, poseMarksA)
            assertEquals(1, poseMarksB)

            val addCurrentPose = addClip.samplePose(rootTarget, time = 2f, allowedNodes = rootTarget.poseNodesByIndex.keys)
            val addReferencePose = addClip.samplePose(rootTarget, time = 0f, allowedNodes = rootTarget.poseNodesByIndex.keys)
            assertEquals(1f, headA.localTransform.translation.x, 1e-4f)
            assertEquals(5f, headB.localTransform.translation.x, 1e-4f)
            assertEquals(1, poseMarksA)
            assertEquals(1, poseMarksB)

            rootTarget.apply(addCurrentPose, LayerBlendMode.Additive, 0.5f, reference = addReferencePose)
            assertEquals(3f, headA.localTransform.translation.x, 1e-4f)
            assertEquals(8f, headB.localTransform.translation.x, 1e-4f)
            assertEquals(2, poseMarksA)
            assertEquals(2, poseMarksB)
        }
    }
}
