package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Transient
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.ui.inspector.ComponentJson
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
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
    }

    @BeforeTest
    fun register() { ComponentDescriptorRegistry.registerAnnotated(Profile::class.java) }

    @AfterTest
    fun unregister() { ComponentDescriptorRegistry.unregisterDescriptor("test:profile".rl) }

    @Test
    fun inspectorWorldAndTrackingUseIndependentSelections() = TestScenePrefab(Profile()).use { fixture ->
        Scene(SceneContext.SERVER).use { server ->
            val owner = server.create("seller")
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            owner.setSceneSource(fixture.source)
            val profile = owner.requireSingleComponent<Profile>().live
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
                SceneTreeData.apply(preview, SceneTreeData.writeNode(owner, ComponentProjection.CONFIGURATION), false)
                val configuration = preview.requireSingleComponent<Profile>().live
                assertEquals("custom", configuration.label)
                assertFalse(configuration.visible)
                assertEquals(0f, configuration.progress)
            }
            val save = assertNotNull(SceneWorldData.write(owner))
            Scene(SceneContext.SERVER).use { loaded ->
                val restored = loaded.create("copy", owner.address.instanceId)
                SceneWorldData.apply(restored, save)
                val saved = restored.requireSingleComponent<Profile>().live
                assertEquals(30, saved.points)
                assertEquals(17, saved.reputation)
                assertEquals("default", saved.label)
                assertTrue(saved.visible)
                assertEquals(0f, saved.progress)
            }

            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("seller", owner.address.instanceId)
                val baseline = assertNotNull(queue.drain(owner))
                SceneTreeData.apply(mirror, assertNotNull(baseline.tree), true)
                val replica = mirror.requireSingleComponent<Profile>().live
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
                assertNull(update.tree)
                assertEquals(setOf("score"), update.fields.single().fields.allKeys)
                val codec = SceneSyncUpdate.serializer()
                NBTFormat.deserialize(codec, NBTFormat.serialize(codec, update)).applyFields(mirror)
                assertEquals(32, replica.points)
                assertFalse(replica.visible)
                assertEquals(0, replica.reputation)
                assertNull(queue.drain(owner))
            }
        }
    }
}
