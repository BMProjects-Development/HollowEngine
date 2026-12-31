package ru.hollowhorizon.hollowengine.client.ui.ide.files.scene

import org.joml.Vector3d
import ru.hollowhorizon.hollowengine.client.history.UndoHistory
import ru.hollowhorizon.hollowengine.client.render.*
import ru.hollowhorizon.hollowengine.client.scene.*
import ru.hollowhorizon.hollowengine.client.ui.entity.EntityEditorSession
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditEntityScenePacket
import ru.hollowhorizon.hollowengine.common.attachments.editor.EntityEditorSnapshot
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EditableAnimation
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument
import ru.hollowhorizon.hollowengine.client.ui.widgets.UiDropdownItem
import ru.hollowhorizon.hollowengine.client.ui.ide.files.EmbeddedSceneDocument.Participant
import ru.hollowhorizon.hollowengine.client.ui.ide.files.animation.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.ui.scene.*
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID
import kotlin.test.*

class SceneParticipantsTest : SceneEditorFixture() {
    private val first = UUID.randomUUID()
    private val second = UUID.randomUUID()
    private val bone = SceneAddress.external(first, "Hand")
    private val body = SceneAddress.scene(first)
    private val model = SceneAddress.external(first)

    private fun participant(id: UUID, x: Double, source: ScenePrefab) =
        Participant(id, "Actor", "Model", source, SceneWorldSpace(Vector3d(x, 0.0, 0.0)), true)

    @Test
    fun `selecting the root after deselecting or inspecting a clip restores the scene inspector`() = editor {
        val tree = sceneEditorTreeTarget(this, "stage")
        tree.onSelect(null)
        assertNull(sceneEditorInspectorTarget(this, "stage"))
        val cleared = selectionRevision
        tree.onSelect(SceneRootId)
        assertEquals("stage", sceneEditorInspectorTarget(this, "stage")?.title)
        assertFalse(selectionCleared)
        assertNotEquals(cleared, selectionRevision)
        val previous = selectionRevision
        animations.clipPickId = "clip"
        tree.onSelect(SceneRootId)
        assertNull(animations.clipPickId)
        assertNotEquals(previous, selectionRevision)
    }

    @Test
    fun `selecting the participants group before a context menu does not invoke add`() = editor {
        var added = false
        val embedded = object : EmbeddedSceneDocument<Unit>(
            Content(ScenePrefab.empty(), AnimationAsset(), Unit), "stage", byteArrayOf(),
        ) {
            override val participantGroup = "Participants"
            override fun participantActions(id: UUID?) = listOf(UiDropdownItem("Add") { added = true })
            override fun readContent(bytes: ByteArray) = content
            override fun writeContent(content: Content<Unit>) = byteArrayOf()
        }
        embedded.use {
            animations.bindPrimary(it)
            val tree = sceneEditorTreeTarget(this, "stage")
            tree.onSelect(ParticipantsId)
            val menu = assertNotNull(tree.menu).invoke(ParticipantsId)
            assertFalse(added)
            menu.single().onClick()
            assertTrue(added)
        }
    }

    @Test
    fun `body model and child edits remain independent across two identical actors and seek`() {
        val prefab = ScenePrefab.of(ops = listOf(PrefabOp.AddNode(name = "Hand")))
        val actors = listOf(participant(first, 7.0, prefab), participant(second, 12.0, prefab))
        val document = EditableAnimation(AnimationAsset(duration = 4f), UndoHistory())
        Scene(ClientSceneContext()).use { stage ->
            val root = stage.create("stage")
            val timeline = AnimationTimelineSession(document) { root }
            timeline.sync()
            SceneAnimationPlayback().use { player ->
                SceneParticipants().use { cast ->
                    cast.sync(root, actors, timeline)
                    assertNull(cast.error)
                    val actor = cast.actors.getValue(first)
                    assertEquals("Actor", actor.label)
                    assertEquals("Actor (2)", cast.actors.getValue(second).label)
                    fun sample() {
                        cast.evaluate(player, root, timeline, emptyMap())
                        assertNull(cast.error)
                    }
                    sample()
                    assertEquals(7f, actor.root.worldTransform.getTranslation().x)
                    assertEquals(7f, timeline.boneValue(body, NodeTrackProperty.POSITION).x)
                    timeline.timeline.isRecording = true
                    for ((address, value) in listOf(body to 9f, model to 2f, bone to 3f)) {
                        timeline.listing.select(address.path, emptyList(), external = address)
                        timeline.editBone(address, NodeTrackProperty.POSITION, Vec3f(value, 0f, 0f))
                    }
                    assertEquals(setOf(body, model, bone), document.animation.nodes.map { it.target }.toSet())
                    sample()
                    assertEquals(11f, actor.root.worldTransform.getTranslation().x)
                    assertEquals(14f, actor.root.child("Hand")!!.worldTransform.getTranslation().x)
                    assertEquals(12f, cast.actors.getValue(second).root.worldTransform.getTranslation().x)
                    assertEquals(0f, actor.rest.localTransform.translation.x)
                    timeline.timeline.applyCurrentTime(2f)
                    cast.sync(root, actors.map { it.copy(label = "Updated") }, timeline)
                    sample()
                    assertEquals(2f, timeline.time)
                    assertEquals(11f, cast.actors.getValue(first).root.worldTransform.getTranslation().x)
                    assertTrue(actor.root.isRemoved)
                }
            }
        }
    }

    @Test
    fun `a placement track on a single axis keeps the remaining coordinates at the captured position`() {
        val placement = SceneWorldSpace(Vector3d(8.0, 3.0, -5.0))
        val actor = participant(first, 8.0, ScenePrefab.empty()).copy(placement = placement)
        val motion = NodeAnimationTrack(target = body, property = NodeTrackProperty.POSITION,
            curves = listOf(TrackCurve(channel = 0, keys = listOf(CurveKey(0f, 4f)))))
        val document = EditableAnimation(AnimationAsset(nodes = listOf(motion)), UndoHistory())
        Scene(ClientSceneContext()).use { stage ->
            val root = stage.create("stage")
            val timeline = AnimationTimelineSession(document) { root }
            timeline.sync()
            SceneAnimationPlayback().use { player ->
                SceneParticipants().use { cast ->
                    cast.sync(root, listOf(actor), timeline)
                    cast.evaluate(player, root, timeline, emptyMap())
                    assertNull(cast.error)
                    assertEquals(Vec3f(4f, 3f, -5f), cast.actors.getValue(first).root.worldTransform.getTranslation())
                    assertEquals(Vec3f(4f, 3f, -5f), timeline.boneValue(body, NodeTrackProperty.POSITION))
                    assertEquals(listOf(motion), document.animation.nodes)
                }
            }
        }
    }

    @Test
    fun `detaching a physical prop records its placement without keying the model or scale`() = TestComponentTypes().use { types ->
        types.registerConstraints()
        val actors = listOf(participant(first, 8.0, ScenePrefab.empty()), participant(second, 2.0, ScenePrefab.empty()))
        val document = EditableAnimation(AnimationAsset(duration = 4f), UndoHistory())
        Scene(ClientSceneContext()).use { stage ->
            val root = stage.create("stage")
            val session = AnimationTimelineSession(document) { root }
            session.sync()
            SceneAnimationPlayback().use { player ->
                SceneParticipants().use { cast ->
                    cast.sync(root, actors, session)
                    val key = assertNotNull(session.addComponent(emptyList(), ChildOf(model), isScene = true, owner = second))
                    val entry = assertNotNull(session.componentEntry(key))
                    session.timeline.applyCurrentTime(1f)
                    cast.evaluate(player, root, session, emptyMap())
                    assertNull(cast.error)
                    val prop = cast.actors.getValue(second).root
                    assertEquals(8f, prop.worldTransform.m03, 0.001f)
                    assertTrue(session.detachChildOfKeepingPose(prop, key, entry))
                    assertTrue(document.animation.nodes.all { it.target == SceneAddress.scene(second) && it.property != NodeTrackProperty.SCALE })
                    session.timeline.applyCurrentTime(2f)
                    cast.evaluate(player, root, session, emptyMap())
                    assertNull(cast.error)
                    assertFalse(prop.scene.componentEnabled(key.id))
                    assertEquals(8f, prop.worldTransform.m03, 0.001f)
                }
            }
        }
    }

    @Test
    fun `identical component IDs are keyed only on the chosen owner and attachments are temporary`() {
        val cameraId = UUID.randomUUID()
        val prefab = Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("Model")
            root.create("Hand").attach(SceneCamera().apply { fov = 55f }, cameraId)
            ScenePrefab.capturePrimary(root)
        }
        val actors = listOf(participant(first, 1.0, prefab), participant(second, 2.0, prefab))
        val document = EditableAnimation(AnimationAsset(duration = 4f), UndoHistory())
        Scene(ClientSceneContext()).use { stage ->
            val root = stage.create("stage")
            val timeline = AnimationTimelineSession(document) { root }
            timeline.sync()
            SceneAnimationPlayback().use { player ->
                SceneParticipants().use { cast ->
                    cast.sync(root, actors, timeline)
                    assertNull(cast.error)
                    val key = AnimationComponentKey(bone.path, cameraId, owner = first)
                    val entry = assertNotNull(timeline.componentEntry(key))
                    timeline.timeline.isRecording = true
                    timeline.editComponentSpec(key, entry, SceneCamera().apply { fov = 75f })
                    assertEquals(bone, document.animation.properties.single().target)
                    val temporary = assertNotNull(timeline.addComponent(bone.path, SceneEnvironment(), owner = first))
                    assertEquals(bone, document.animation.attachments.single().target)
                    timeline.sync()
                    cast.evaluate(player, root, timeline, emptyMap())
                    assertNull(cast.error)
                    val one = cast.actors.getValue(first)
                    val two = cast.actors.getValue(second)
                    fun fov(model: SceneObject) = (model.child("Hand")!!.component(cameraId) as SceneCamera).fov
                    assertEquals(75f, fov(one.root))
                    assertEquals(55f, assertIs<ComponentConfig>(one.rest.child("Hand")!!.component(cameraId))["fov"])
                    assertEquals(55f, fov(two.root))
                    assertNotNull(one.root.child("Hand")!!.component(temporary.id))
                    assertNull(one.rest.child("Hand")!!.component(temporary.id))
                    assertNull(two.root.child("Hand")!!.component(temporary.id))
                }
            }
        }
    }

    @Test
    fun `entity scene undo targets its own UUID and does not accept a reused numeric ID`() {
        val snapshot = EntityEditorSnapshot(entityId = 42, entityUuid = first)
        val edits = mutableListOf<EditEntityScenePacket>()
        val editor = EntityEditorSession(snapshot, { edits.add(it as EditEntityScenePacket) })
        try {
            assertTrue(editor.addChildNode(editor.sceneRoot, "Prop"))
            editor.accept(snapshot.copy(entityUuid = second))
            assertEquals(first, editor.snapshot.entityUuid)
            assertTrue(editor.history.undo())
            assertEquals(edits.first().edit.inverse(), edits.last().edit)
            assertTrue(editor.history.redo())
            assertEquals(3, edits.size)
            assertTrue(edits.all { it.entityUuid == first })
        } finally {
            editor.close()
        }
    }

    @Test
    fun `unloaded actor follows placement until it enters a visible chunk without rebuilding the model`() {
        val actor = participant(first, 1.0, ScenePrefab.empty()).copy(loaded = false)
        val motion = NodeAnimationTrack(target = body, property = NodeTrackProperty.POSITION,
            curves = listOf(TrackCurve(channel = 0, keys = listOf(CurveKey(0f, 4f), CurveKey(1f, 20f)))))
        val document = EditableAnimation(AnimationAsset(nodes = listOf(motion)), UndoHistory())
        Scene(ClientSceneContext()).use { stage ->
            val root = stage.create("stage")
            val timeline = AnimationTimelineSession(document) { root }
            timeline.sync()
            SceneAnimationPlayback().use { player ->
                SceneParticipants { it.position.x >= 16 }.use { cast ->
                    val actors = listOf(actor)
                    for (at in listOf(0f, 1f, 0f)) {
                        timeline.timeline.applyCurrentTime(at)
                        cast.sync(root, actors, timeline)
                        cast.evaluate(player, root, timeline, emptyMap())
                        assertNull(cast.error)
                        val preview = cast.actors.getValue(first)
                        assertEquals(at == 1f, preview.visible)
                        assertEquals(4f + 16f * at, preview.root.worldTransform.getTranslation().x)
                        val cached = preview.root
                        cast.sync(root, actors, timeline)
                        assertSame(cached, cast.actors.getValue(first).root)
                    }
                }
            }
        }
    }

    @Test
    fun `world views replace originals only while showing the participant scenes`() = TestComponentTypes().use { types ->
        types.register(SceneReplacement::class)
        Scene(ClientSceneContext()).use { stage ->
            val root = stage.create("stage")
            val timeline = AnimationTimelineSession(EditableAnimation(AnimationAsset(), UndoHistory())) { root }
            val binding = WorldSceneBinding.of(stage)
            WorldViewContext().use { context ->
                binding.attach(context)
                WorldView(context).use { view ->
                    SceneParticipants().use { cast ->
                        cast.sync(root, listOf(participant(first, 1.0, ScenePrefab.empty())), timeline)
                        WorldViews.withView(view) {
                            assertEquals(setOf(first), view.visibility.excludedEntities)
                            assertEquals(2, view.visibleScenes().size)
                        }
                        WorldViews.withView(view, WorldViewVisibility(sceneObjects = false)) {
                            assertEquals(first, view.visibleScenes().single().replaces)
                            assertEquals(setOf(first), view.visibility.excludedEntities)
                        }
                        WorldViews.withView(view, WorldViewVisibility(npcs = false)) {
                            assertSame(stage, view.visibleScenes().single().binding.scene)
                            assertEquals(setOf(first), view.visibility.excludedEntities)
                        }
                        val copy = root.create("visual")
                        copy.attach(SceneReplacement(first))
                        WorldViews.withView(view) {
                            assertSame(stage, view.visibleScenes().single().binding.scene)
                            assertEquals(setOf(first), view.visibility.excludedEntities)
                        }
                        WorldViews.withView(view, WorldViewVisibility(sceneObjects = false)) {
                            assertEquals(first, view.visibleScenes().single().replaces)
                        }
                        copy.remove()
                        WorldViews.withView(view) { assertEquals(2, view.visibleScenes().size) }
                    }
                    assertEquals(1, context.snapshot().size)
                    assertTrue(context.replacements().isEmpty())
                }
            }
        }
    }
}
