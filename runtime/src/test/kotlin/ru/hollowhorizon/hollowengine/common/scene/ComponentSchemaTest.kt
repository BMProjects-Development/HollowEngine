package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.api.schema.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.*

class ComponentSchemaTest {
    @SchemaType
    @Serializable
    data class Pose(var amount: Float = 0f, var label: String? = null)

    @SchemaType
    data class Groups(val groups: Map<String, List<Pose?>?>)

    @SchemaType
    data class Inventory(
        val poses: MutableList<Pose>,
        val names: MutableMap<String, String?>,
        val tags: MutableSet<Int>,
    )

    @Registerable
    @Serializable
    @AllowMultiple
    @RequiresCapability(ComponentOwner::class)
    @SerialName("test:schema_behavior")
    data class Behavior(
        @Syncable @SerialName("weight") var factor: Float = 0f,
        var pose: Pose = Pose(),
        @Transient var secret: Int = 7,
    ) {
        fun incrementSecret() { secret++ }
    }

    private val key = "test:schema_behavior".rl

    @BeforeTest
    fun register() {
        ComponentDescriptorRegistry.register(ComponentDescriptor(key, Behavior::class, Behavior.serializer()))
    }

    @AfterTest
    fun unregister() {
        ComponentDescriptorRegistry.unregisterDescriptor(key)
    }

    @Test
    fun snapshotIsolatesNestedNullableCollectionsAndTheirElements() {
        val pose = Pose(3f)
        val original = Groups(mapOf("group" to listOf(null, pose), "empty" to null))
        val snapshot = published(original) as Groups
        val draft = detached(snapshot) as Groups
        pose.amount = 9f
        draft.groups.getValue("group")!![1]!!.amount = 7f
        assertEquals(listOf(null, Pose(3f)), snapshot.groups["group"])
        assertTrue(snapshot.groups.containsKey("empty"))
        assertNull(snapshot.groups["empty"])
        assertFailsWith<IllegalStateException> { snapshot.groups.getValue("group")!![1]!!.amount = 2f }
    }

    @Test
    fun componentEventsPreserveOwnershipAndPathsAfterLiveChanges() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val changes = mutableListOf<SceneChangedEvent.Component>()
            scene.onChanged.register { if (it is SceneChangedEvent.Component) changes += it }
            val id = scene.attach(Behavior())
            val ref = scene.requireSingleComponent<Behavior>()
            ref.live.factor = 3f
            scene.setComponentEnabled(id, false)
            scene.detach(id)
            scene.attach(Behavior(), id)

            assertEquals(5, changes.size)
            assertTrue(changes.all { it.owner === scene && it.id == id })
            assertEquals(ComponentChange.Added, changes.first().change)
            val update = assertIs<ComponentChange.Properties>(changes[1].change)
            assertEquals("weight", update.paths.single().fields.single().key)
            assertFalse(changes[1].persistent)
            assertEquals(ComponentChange.Enabled(false), changes[2].change)
            assertEquals(ComponentChange.Removed, changes[3].change)
            assertEquals(ComponentChange.Added, changes[4].change)
            assertFailsWith<IllegalStateException> { ref.snapshot() }
        }
    }

    @Test
    fun prefabRemovalEventsReportChangedIdsWithoutLiveEntries() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val node = scene.create("actor")
            val first = UUID.randomUUID()
            val second = UUID.randomUUID()
            val events = mutableListOf<SceneChangedEvent.RemovedDefaults>()
            scene.onChanged.register { if (it is SceneChangedEvent.RemovedDefaults) events += it }
            node.applyRemovedDefaults(setOf(first, second)) { true }
            node.applyRemovedDefaults(setOf(first)) { true }
            node.applyRemovedDefaults(setOf(first)) { true }
            assertEquals(listOf(setOf(first, second), setOf(second)), events.map { it.ids })
            assertTrue(events.all { it.owner === node && it.persistent })
        }
    }

    @Test
    fun generatedPropertiesReadTheLastWriteAndSerializeByKey() {
        val behavior = Behavior()
        behavior.factor = 3f
        behavior.incrementSecret()
        assertEquals(3f, behavior.factor)
        assertEquals(8, behavior.secret)
        assertEquals(listOf("weight"), behavior.schema().synced.map { it.key })
        val encoded = Json.encodeToString(Behavior.serializer(), behavior)
        assertEquals(Behavior(3f), Json.decodeFromString(Behavior.serializer(), encoded))
        assertEquals(behavior, behavior.copy())
    }

    @Test
    fun replacingNestedDataInvalidatesItsOldWriter() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            scene.attach(Behavior())
            val live = scene.requireSingleComponent<Behavior>().live
            val old = live.pose
            live.pose = Pose(8f)
            assertFailsWith<IllegalStateException> { old.amount = 1f }
            assertEquals(8f, live.pose.amount)
        }
    }

    @Test
    fun writesPublishOnlyTheChangedPropertyPath() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val id = scene.attach(Behavior())
            val ref = scene.requireSingleComponent<Behavior>()
            val changes = mutableListOf<SceneChangedEvent.Component>()
            scene.onChanged.register { if (it is SceneChangedEvent.Component) changes += it }

            ref.live.factor = 3f
            ref.live.factor = 3f
            ref.live.pose.amount = 4f
            assertEquals(listOf(setOf(listOf("weight")), setOf(listOf("pose", "amount"))),
                changes.map { assertIs<ComponentChange.Properties>(it.change).paths.mapTo(linkedSetOf()) { path -> path.keys } })
            assertTrue(changes.all { it.id == id && !it.persistent })
            assertEquals(Behavior(), scene.persistedComponent(id))
        }
    }

    @Test
    fun collectionEditsAreIsolatedAndPublishOnce() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val node = scene.create("inventory")
            val original = Inventory(
                mutableListOf(Pose(1f), Pose(2f), Pose(3f)),
                mutableMapOf("first" to null),
                mutableSetOf(1, 2),
            )
            val id = node.attach(original, persistent = false)
            val ref = node.requireSingleComponent<Inventory>()
            original.poses.first().amount = 99f
            assertEquals(1f, ref.live.poses.first().amount)
            assertFailsWith<IllegalStateException> { (node.component(id) as Inventory).poses.first().amount = 90f }
            assertFailsWith<UnsupportedOperationException> { ref.live.poses.clear() }
            var changes = 0
            scene.onChanged.register { changes++ }
            assertFailsWith<IllegalStateException> {
                ref.edit {
                    poses.first().amount = 10f
                    names.clear()
                    error("rollback")
                }
            }
            assertEquals(0, changes)
            assertTrue(ref.live.names.containsKey("first"))
            ref.edit {
                poses.subList(1, 3).clear()
                poses.single().amount += 2f
                names.entries.first().setValue("updated")
                tags.iterator().apply { next(); remove() }
            }
            assertEquals(1, changes)
            assertEquals(listOf(Pose(3f)), ref.live.poses)
            assertEquals("updated", ref.live.names["first"])
            assertEquals(setOf(2), ref.live.tags)
        }
    }

    @Test
    fun handlesAreScopedToOneEntryAndStaleAfterClose() {
        val scene = Scene(SceneContext.SERVER_DATA)
        val live = scene.use {
            val first = scene.attach(Behavior(), enabled = false)
            scene.attach(Behavior())
            assertEquals(2, scene.componentRefs<Behavior>().size)
            assertFailsWith<IllegalArgumentException> { scene.requireSingleComponent<Behavior>() }
            assertNull(scene.componentRef<Sound>(first))
            val ref = assertNotNull(scene.componentRef<Behavior>(first))
            ref.live.factor = 3f
            assertEquals(0f, scene.componentRefs<Behavior>().last().live.factor)
            ref.live
        }
        assertFailsWith<IllegalStateException> { live.factor = 1f }
    }

    @Test
    fun autoKeySeparatesGeneratedFieldsBySerialName() {
        val before = Behavior()
        val after = Behavior(0.7f, Pose(2f), secret = 10)
        assertEquals(listOf("weight", "pose.amount"), ComponentFields.changed(before, after))
        assertEquals(Behavior(pose = Pose(2f)), ComponentFields.copy(after, before, listOf("pose.amount")))
        assertEquals(Pose(1f), ComponentFields.copy(Pose(1f), Pose(), listOf("amount")))
    }

    @Test
    fun tracksResolveSerialNamesAndNestedPropertiesWithoutASerializer() {
        fun track(name: String) = PropertyAnimationTrack(
            property = name,
            curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 6f, CurveInterpolation.LINEAR)))),
        )
        val input = Behavior(2f, Pose(4f))
        val value = ComponentFields.driveAll(input, listOf(track("weight"), track("pose.amount")), 0f, 0.5f)
        assertEquals(Behavior(4f, Pose(5f)), value)
        assertEquals(Behavior(2f, Pose(4f)), input)
        val inventory = Inventory(mutableListOf(Pose()), mutableMapOf(), mutableSetOf())
        assertEquals(6f, (ComponentFields.driveAll(inventory, listOf(track("poses.0.amount")), 0f, 1f) as Inventory).poses.single().amount)
    }
}
