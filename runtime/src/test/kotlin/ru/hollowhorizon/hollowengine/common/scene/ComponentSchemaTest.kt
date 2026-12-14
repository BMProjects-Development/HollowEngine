package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import net.minecraft.nbt.CompoundTag
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.api.schema.*
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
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

    @Registerable
    @AllowMultiple
    @RequiresCapability(ComponentOwner::class)
    @SerialName("test:live_behavior")
    class LiveBehavior : Component() {
        @Syncable @SerialName("weight") var factor = 0f
        var pose = Pose()
        var tags = mutableMapOf<String, MutableList<CompoundTag>>()
        var offset = Vector3f()
    }

    @Test
    fun mutableFieldsAndInsertedCollectionElementsBelongToTheirInstance() {
        Scene(SceneContext.SERVER).use { scene ->
            val live = scene.addComponent<LiveBehavior>()
            val vector = Vector3f(1f, 2f, 3f)
            val item = CompoundTag().apply { putInt("value", 7) }
            live.offset = vector
            live.tags["items"] = mutableListOf(item)
            live.tags.getValue("items").add(item)
            vector.zero()
            item.putInt("value", 0)
            val copy = live.cloneConfig()
            live.offset.zero()
            live.tags.getValue("items")[0].putInt("value", 8)
            assertEquals(7, live.tags.getValue("items")[1].getInt("value"))
            assertEquals(Vector3f(1f, 2f, 3f), copy.offset)
            assertEquals(listOf(7, 7), copy.tags.getValue("items").map { it.getInt("value") })
        }
    }

    @Test
    fun localNestedWritesRetainBindingAndInvalidateReplacedValues() {
        Scene(SceneContext.SERVER).use { scene ->
            val live = scene.addComponent<LiveBehavior>()
            val changes = mutableListOf<Boolean>()
            scene.onChanged.register { if (it is SceneChangedEvent.Component) changes += it.replicate }
            val original = live.pose[Pose::amount]
            original.setLocal(4f)
            assertEquals(4f, live.pose.amount)
            live[LiveBehavior::pose].setLocal(Pose(9f))
            assertFailsWith<IllegalStateException> { original.setLocal(3f) }
            live.pose.amount = 5f
            assertEquals(listOf(false, false, true), changes)
        }
    }

    @BeforeTest
    fun register() {
        ComponentRegistry.registerAnnotated(LiveBehavior::class.java)
    }

    @AfterTest
    fun unregister() {
        ComponentRegistry.unregister("test:live_behavior".rl)
    }

    @Test
    fun copiesIsolateNestedNullableCollectionsAndTheirElements() {
        val pose = Pose(3f)
        val original = Groups(mapOf("group" to listOf(null, pose), "empty" to null))
        val snapshot = original.copyForSchema() as Groups
        val draft = snapshot.copyForSchema() as Groups
        pose.amount = 9f
        draft.groups.getValue("group")!![1]!!.amount = 7f
        assertEquals(listOf(null, Pose(3f)), snapshot.groups["group"])
        assertTrue(snapshot.groups.containsKey("empty"))
        assertNull(snapshot.groups["empty"])
    }

    @Test
    fun componentEventsPreserveOwnershipAndPathsAfterLiveChanges() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val changes = mutableListOf<SceneChangedEvent.Component>()
            scene.onChanged.register { if (it is SceneChangedEvent.Component) changes += it }
            val live = scene.addComponent<LiveBehavior>()
            val id = live.componentId
            live.factor = 3f
            scene.setComponentEnabled(id, false)
            scene.detach(id)
            scene.addComponent<LiveBehavior>(id)

            assertEquals(5, changes.size)
            assertTrue(changes.all { it.owner === scene && it.id == id })
            assertEquals(ComponentChange.Added, changes.first().change)
            val update = assertIs<ComponentChange.Properties>(changes[1].change)
            assertEquals("weight", update.paths.single().fields.single().key)
            assertTrue(changes[1].replicate)
            assertEquals(ComponentChange.Enabled(false), changes[2].change)
            assertEquals(ComponentChange.Removed, changes[3].change)
            assertEquals(ComponentChange.Added, changes[4].change)
            assertFailsWith<IllegalStateException> { live.factor = 5f }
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
            assertTrue(events.all { it.owner === node && it.replicate })
        }
    }

    @Test
    fun generatedPropertiesReadTheLastWriteAndSerializeByKey() {
        val behavior = Behavior()
        behavior.factor = 3f
        behavior.incrementSecret()
        assertEquals(3f, behavior.factor)
        assertEquals(8, behavior.secret)
        assertEquals(listOf("weight"), behavior.schema().syncedFields.map { it.key })
        val encoded = Json.encodeToString(Behavior.serializer(), behavior)
        assertEquals(Behavior(3f), Json.decodeFromString(Behavior.serializer(), encoded))
        assertEquals(behavior, behavior.copy())
    }

    @Test
    fun replacingNestedDataInvalidatesItsOldWriter() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val live = scene.addComponent<LiveBehavior>()
            val old = live.pose
            live.pose = Pose(8f)
            assertFailsWith<IllegalStateException> { old.amount = 1f }
            assertEquals(8f, live.pose.amount)
        }
    }

    @Test
    fun writesPublishOnlyTheChangedPropertyPath() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val live = scene.addComponent<LiveBehavior>()
            val id = live.componentId
            val changes = mutableListOf<SceneChangedEvent.Component>()
            scene.onChanged.register { if (it is SceneChangedEvent.Component) changes += it }

            live.factor = 3f
            live.factor = 3f
            live.pose.amount = 4f
            assertEquals(listOf(setOf(listOf("weight")), setOf(listOf("pose", "amount"))),
                changes.map { assertIs<ComponentChange.Properties>(it.change).paths.mapTo(linkedSetOf()) { path -> path.keys } })
            assertTrue(changes.all { it.id == id && it.replicate })
        }
    }

    @Test
    fun copiedCollectionsAreIsolatedFromTheirSource() {
        val original = Inventory(
            mutableListOf(Pose(1f), Pose(2f), Pose(3f)),
            mutableMapOf("first" to null),
            mutableSetOf(1, 2),
        )
        val snapshot = assertIs<Inventory>(original.copyForSchema())
        original.poses.first().amount = 99f
        original.names.clear()
        original.tags.clear()
        assertEquals(1f, snapshot.poses.first().amount)
        assertTrue(snapshot.names.containsKey("first"))
        assertEquals(setOf(1, 2), snapshot.tags)
        snapshot.poses.clear()
        assertEquals(3, original.poses.size)
    }

    @Test
    fun componentsAreIndependentAndStaleAfterClose() {
        val live = Scene(SceneContext.SERVER_DATA).use { scene ->
            val first = scene.addComponent<LiveBehavior>(enabled = false)
            val second = scene.addComponent<LiveBehavior>()
            first.factor = 3f
            assertEquals(0f, second.factor)
            first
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
