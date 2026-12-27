package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import net.minecraft.nbt.CompoundTag
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.api.schema.get
import ru.hollowhorizon.hollowengine.api.schema.markChanged
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentJson
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneSyncUpdate
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.*

class SceneFieldSyncTest {
    @Registerable
    @SerialName("test:profile")
    class Profile : Component() {
        var label = "default"
        @Persistent @Syncable @SerialName("score") var points = 0
        @Syncable var visible = true
        @Persistent var reputation = 0
        @Transient @Syncable var progress = 0f
        @Local private var secret = "private"
        @Local val observed = mutableListOf<String>()
        override fun onChanged(paths: Set<SchemaPath>) {
            observed += paths.mapNotNull { it.rootField?.key }
        }
    }

    @Registerable
    @SerialName("test:mutable_fields")
    class MutableFields : Component() {
        @Syncable @SerialName("data") var tag = CompoundTag()
        @Syncable var offset = Vector3f()
        var privateTag = CompoundTag()
    }

    @BeforeTest
    fun register() {
        ComponentRegistry.registerAnnotated(Profile::class.java)
        ComponentRegistry.registerAnnotated(MutableFields::class.java)
    }

    @AfterTest
    fun unregister() {
        ComponentRegistry.unregister("test:mutable_fields".rl)
        ComponentRegistry.unregister("test:profile".rl)
    }

    @Test
    fun inPlaceChangesPublishOnlyMarkedPublicFields() {
        Scene(SceneContext.SERVER).use { server ->
            val root = server.create("object")
            val fields = root.addComponent<MutableFields>()
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("object")
                queue.baseline(root).applyTo(mirror)
                val replica = assertIs<MutableFields>(mirror.component(fields.componentId))
                fields.tag.putInt("count", 1)
                fields.offset.set(1f, 2f, 3f)
                fields.privateTag.putInt("hidden", 2)
                fields.markChanged(MutableFields::privateTag)
                assertNull(queue.drain(root))
                fields.markChanged(MutableFields::tag)
                fields.tag.putInt("count", 3)
                fields.markChanged(MutableFields::tag)
                val update = assertNotNull(queue.drain(root))
                assertEquals(setOf("data"), update.fields.single().fields.allKeys)
                update.applyTo(mirror)
                assertEquals(3, replica.tag.getInt("count"))
                assertEquals(Vector3f(), replica.offset)
                assertTrue(replica.privateTag.isEmpty)
                fields.markChanged(MutableFields::offset)
                assertNotNull(queue.drain(root)).applyTo(mirror)
                assertEquals(fields.offset, replica.offset)
            }
        }
    }

    @Test
    fun deferredCompoundUpdatesRemoveOldKeysAndPreserveUnchangedFields() {
        Scene(SceneContext.SERVER).use { server ->
            val root = server.create("model")
            val child = root.create("body")
            val fields = child.addComponent<MutableFields> {
                tag.putString("obsolete", "old")
                offset.set(1f, 2f, 3f)
            }
            val initial = assertNotNull(SceneComponentData.network(child, fields.componentId))
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create(root.name)
                mirror.unresolvedOps = listOf(PrefabOp.SetComponent(listOf(child.name), fields.componentId, initial))
                fields.tag = CompoundTag().apply { putString("current", "new") }
                assertNotNull(queue.drain(root)).applyTo(mirror)
                val target = mirror.create(child.name)
                PrefabOverrides.applyDeferredOverrides(mirror, syncOnly = true)
                val replica = assertIs<MutableFields>(target.component(fields.componentId))
                assertEquals(fields.tag, replica.tag)
                assertEquals(fields.offset, replica.offset)
            }
        }
    }

    @Test
    fun localWriteNotifiesObserversAndOnlyAppearsInFullState() {
        Scene(SceneContext.SERVER).use { server ->
            val owner = server.create("seller")
            val profile = owner.addComponent<Profile>()
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            val points = profile[Profile::points]
            assertEquals("score", points.descriptor.key)
            points.setLocal(7)
            assertEquals(7, profile.points)
            assertEquals(listOf("score"), profile.observed)
            assertNull(queue.drain(owner))
            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("seller")
                queue.baseline(owner).applyTo(mirror)
                val replica = assertIs<Profile>(mirror.component(profile.componentId))
                assertEquals(7, replica.points)
                profile.points = 12
                assertEquals(12, points.value)
                assertNotNull(queue.drain(owner)).applyTo(mirror)
                assertEquals(12, replica.points)
                profile.points = 13
                profile.visible = false
                points.setLocal(14)
                val update = assertNotNull(queue.drain(owner))
                assertEquals(setOf("visible"), update.fields.single().fields.allKeys)
                update.applyTo(mirror)
                assertFalse(replica.visible)
                assertEquals(12, replica.points)
                points.setLocal(15)
                profile.points = 16
                assertNotNull(queue.drain(owner)).applyTo(mirror)
                assertEquals(16, replica.points)
            }
        }
    }

    @Test
    fun lateJoinReceivesRestValuesAndDelayedPlaybackKeepsTheServerCorrection() {
        Scene(SceneContext.SERVER).use { server ->
            val owner = server.create("seller")
            val profile = owner.addComponent<Profile> { points = 10 }
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            val asset = AnimationAsset(
                duration = 2f,
                properties = listOf(PropertyAnimationTrack(
                    componentId = profile.componentId,
                    property = "score",
                    curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 30f, CurveInterpolation.LINEAR)))),
                )),
            )
            val moments = listOf(AnimationMoment(asset, 1f, 0.5f))
            val first = AnimationScenePlayer()
            val second = AnimationScenePlayer()
            first.apply(owner, null, moments)
            second.apply(owner, null, moments)
            first.clear()
            assertEquals(20, profile.points)
            assertFalse(queue.pending)
            profile.visible = false
            owner.create("child")
            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("seller")
                assertNotNull(queue.drain(owner)).applyTo(mirror)
                val replica = assertIs<Profile>(mirror.component(profile.componentId))
                assertEquals(10, replica.points)
                assertFalse(replica.visible)
                assertEquals(20, profile.points)
                val delayed = AnimationScenePlayer()
                delayed.apply(mirror, null, moments)
                assertEquals(20, replica.points)
                second.clear()
                assertEquals(10, profile.points)
                assertFalse(profile.visible)
                assertNotNull(queue.drain(owner)).applyTo(mirror)
                assertEquals(10, replica.points)
                profile.points = 12
                assertNotNull(queue.drain(owner)).applyTo(mirror)
                delayed.apply(mirror, null, moments)
                delayed.clear()
                assertEquals(12, replica.points)
            }
        }
    }

    @Test
    fun localAttachmentParticipatesInAuthoringButNeverReplicates() {
        Scene(SceneContext.SERVER).use { server ->
            val root = server.create("root")
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            val id = root.attachLocal(Profile())
            assertIs<Profile>(root.component(id)).points = 9
            assertTrue(ScenePrefab.branch(root).ops.filterIsInstance<PrefabOp.SetComponent>().any { it.id == id })
            assertTrue(queue.baseline(root).nodes!!.single().components.isEmpty)
            root.detach(id)
            assertFalse(queue.pending)
        }
    }

    @Test
    fun structuralBatchKeepsClientStateAndSupersedesQueuedFields() {
        Scene(SceneContext.SERVER).use { server ->
            val owner = server.create("root")
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            val child = owner.create("seller")
            val profile = child.addComponent<Profile> { points = 3 }
            val local = owner.attachLocal(Profile())
            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("mirror")
                val codec = SceneSyncUpdate.serializer()
                fun deliver() {
                    val update = assertNotNull(queue.drain(owner))
                    assertTrue(update.fields.isEmpty())
                    val tag = NBTFormat.serialize(codec, update)
                    NBTFormat.deserialize(codec, tag).applyTo(mirror)
                }
                deliver()
                assertNull(mirror.component(local))
                val replica = assertNotNull(mirror.child("seller")).componentsOfType<Profile>().single()
                replica.label = "local"
                profile.points = 9
                child.setComponentEnabled(profile.componentId, false)
                deliver()
                assertSame(replica, mirror.child("seller")?.component(profile.componentId))
                assertEquals(9, replica.points)
                assertEquals("local", replica.label)
                assertFalse(replica.owner.componentEnabled(replica.componentId))
                child.detach(profile.componentId)
                val replacement = child.addComponent<Profile> { points = 11 }
                deliver()
                assertNull(mirror.child("seller")?.component(profile.componentId))
                assertEquals(11, (mirror.child("seller")?.component(replacement.componentId) as Profile).points)
                child.remove()
                deliver()
                assertNull(mirror.child("seller"))
                assertFalse(queue.pending)
            }
        }
    }

    @Test
    fun inspectorWorldAndTrackingUseIndependentSelections() = TestScenePrefab(Profile()).use { fixture ->
        Scene(SceneContext.SERVER).use { server ->
            val owner = server.create("seller")
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            owner.setSceneSource(fixture.source)
            val profile = owner.componentsOfType<Profile>().single()
            val json = assertNotNull(ComponentJson.encode(profile))
            assertEquals(setOf("label", "score", "visible", "reputation"), json.keys)
            val network = assertNotNull(ComponentJson.serializerOf(profile, syncOnly = true))
            assertEquals(setOf("score", "visible", "progress"), assertNotNull(ComponentJson.encode(profile, network)).keys)
            val edited = JsonObject(json + ("score" to JsonPrimitive(30)))
            val decoded = ComponentJson.decode(assertNotNull(ComponentJson.serializerOf(profile)), edited)
            profile.progress = 0.25f
            val change = SceneEdit.Component(
                owner.address, profile.componentId, owner.editComponentData(profile.componentId, false),
                SceneComponentData.encode(assertIs<Profile>(decoded), enabled = true),
            )
            assertTrue(change.applyTo(owner))
            assertEquals(0.25f, profile.progress)
            assertEquals(30, profile.points)
            profile.label = "custom"
            profile.visible = false
            profile.reputation = 17
            profile.progress = 0.5f
            Scene(SceneContext.SERVER_DATA).use { editor ->
                val preview = editor.create("preview")
                PrefabOverrides.replace(preview, ScenePrefab.branch(owner))
                val configuration = preview.componentsOfType<Profile>().single()
                assertEquals("custom", configuration.label)
                assertFalse(configuration.visible)
                assertEquals(0f, configuration.progress)
            }
            val save = assertNotNull(SceneWorldData.write(owner))
            Scene(SceneContext.SERVER).use { loaded ->
                val restored = loaded.create("copy")
                SceneWorldData.apply(restored, save)
                val saved = restored.componentsOfType<Profile>().single()
                assertEquals(30, saved.points)
                assertEquals(17, saved.reputation)
                assertEquals("default", saved.label)
                assertTrue(saved.visible)
                assertEquals(0f, saved.progress)
            }

            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("seller")
                val baseline = assertNotNull(queue.drain(owner))
                baseline.applyTo(mirror)
                val replica = mirror.componentsOfType<Profile>().single()
                assertEquals(30, replica.points)
                assertFalse(replica.visible)
                assertEquals(0.5f, replica.progress)
                assertEquals(0, replica.reputation)
                profile.reputation++
                profile.label = "hidden"
                assertFalse(queue.pending)
                profile.points++
                profile.points++
                val update = assertNotNull(queue.drain(owner))
                assertNull(update.nodes)
                assertEquals(setOf("score"), update.fields.single().fields.allKeys)
                val codec = SceneSyncUpdate.serializer()
                NBTFormat.deserialize(codec, NBTFormat.serialize(codec, update)).applyTo(mirror)
                assertEquals(32, replica.points)
                assertFalse(replica.visible)
                assertEquals(0, replica.reputation)
                assertNull(queue.drain(owner))
            }
        }
    }
}
