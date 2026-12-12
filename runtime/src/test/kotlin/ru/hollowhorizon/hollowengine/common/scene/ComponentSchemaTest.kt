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

    private class Clock : SceneContext {
        override val side = LogicalSide.CLIENT
        override var interpolationTick = 0
        override var partialTick = 0.5f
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
    fun componentEventsPreserveOwnershipAndCommitPathsAfterLiveChanges() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val changes = mutableListOf<SceneChangedEvent.Component>()
            scene.onChanged.register { if (it is SceneChangedEvent.Component) changes += it }
            val id = scene.attach(Behavior())
            val ref = scene.requireSingleComponent<Behavior>()
            ref.live.factor = 3f
            ref[Behavior::factor].commit()
            ref.enabled.current = false
            scene.detach(id)
            scene.attach(Behavior(), id)

            assertEquals(6, changes.size)
            assertTrue(changes.all { it.owner === scene && it.id == id })
            assertEquals(ComponentChange.Added, changes.first().change)
            val update = assertIs<ComponentChange.Properties>(changes[1].change)
            assertEquals("weight", update.paths.single().fields.single().key)
            assertFalse(changes[1].persistent)
            assertEquals(update, changes[2].change)
            assertTrue(changes[2].persistent)
            assertEquals(ComponentChange.Enabled(false), changes[3].change)
            assertEquals(ComponentChange.Removed, changes[4].change)
            assertEquals(ComponentChange.Added, changes[5].change)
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
    fun generatedMetadataAndClientReads() {
        val clock = Clock()
        Scene(clock).use { scene ->
            val id = scene.attach(Behavior())
            val ref = assertNotNull(scene.componentRef<Behavior>(id))
            val live = ref.live
            assertEquals(listOf("weight"), live.schema().synced.map { it.key })
            assertNull(live.schema()["secret"])
            assertSame(live, scene.requireSingleComponent<Behavior>().live)
            val factor = live[Behavior::factor]
            assertSame(factor, live[Behavior::factor])
            assertSame(live.pose[Pose::amount], live[Behavior::pose].child(Pose::amount))
            live.factor = 6f
            live.factor = 10f
            assertEquals(0f, factor.previous)
            assertEquals(10f, factor.current)
            assertEquals(10f, live.readExact(Behavior::factor))
            assertEquals(5f, live.factor)
            assertEquals(10f, live.copy().factor)
            assertEquals(10f, Json.decodeFromString<Behavior>(Json.encodeToString(live)).factor)
            assertEquals(10f, ComponentFields.read(live, "weight")?.single())
            clock.partialTick = 0f
            assertEquals(0f, live.factor)
            clock.partialTick = 1f
            assertEquals(10f, live.factor)
            clock.partialTick = 0.5f
            live.pose.amount = 8f
            live.set { this.factor = 10f }
            assertEquals(10f, live.factor)
            assertEquals(4f, live.pose.amount)
            live.set { this.factor = 5f }
            factor.modify { it + 4f }
            assertEquals(5f, factor.previous)
            assertEquals(7f, live.factor)
            assertEquals(9f, factor.current)
            clock.interpolationTick++
            assertEquals(9f, live.factor)
            assertEquals(9f, factor.previous)
            ref.edit {
                set { this.factor = 3f }
                this.factor = 7f
            }
            assertEquals(3f, factor.previous)
            assertEquals(5f, live.factor)
            assertEquals(7f, factor.current)
            assertEquals(Behavior(), scene.persistedComponent(id))
        }
    }

    @Test
    fun detachedPropertiesShareTheirGeneratedStorage() {
        val behavior = Behavior(secret = 7)
        val secret = behavior[Behavior::secret]
        assertSame(secret, behavior[Behavior::secret])
        secret.current = 12
        assertEquals(12, behavior.secret)
        behavior.secret = 17
        assertEquals(17, secret.current)
        behavior.incrementSecret()
        assertEquals(18, secret.current)
        assertEquals(18, behavior.copy().secret)
        assertEquals(SourceValue.Absent, secret.persisted)
    }

    @Test
    fun immediateSubtreeReplacementResetsInterpolationAndInvalidatesItsOldHandles() {
        Scene(Clock()).use { scene ->
            scene.attach(Behavior())
            val live = scene.requireSingleComponent<Behavior>().live
            val previousPose = live.pose
            val previousAmount = previousPose[Pose::amount]
            live[Behavior::pose].set(Pose(amount = 8f))
            assertEquals(8f, live.pose.amount)
            assertFailsWith<IllegalStateException> { previousAmount.current = 4f }
            live.pose.amount = 10f
            assertEquals(9f, live.pose.amount)
            live[Behavior::pose].set(Pose(amount = 10f))
            assertEquals(10f, live.pose.amount)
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
            ref.live.pose[Pose::amount].current = 4f
            assertEquals(listOf(setOf(listOf("weight")), setOf(listOf("pose", "amount"))),
                changes.map { assertIs<ComponentChange.Properties>(it.change).paths.mapTo(linkedSetOf()) { path -> path.keys } })
            assertTrue(changes.all { it.id == id && !it.persistent })
            assertEquals(Behavior(), scene.persistedComponent(id))
        }
    }

    @Test
    fun resetUsesProtectedDefinitionAndPreservesNeighborOverrides() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val node = scene.create("actor")
            val initial = Behavior(1f, Pose(2f))
            val id = UUID.randomUUID()
            node.setDefaultComponent(id, initial)
            initial.pose.amount = 99f
            val ref = node.requireSingleComponent<Behavior>()
            val amount = ref[Behavior::pose].child(Pose::amount)
            assertEquals(SourceValue.Present(2f), amount.definition)
            ref[Behavior::factor].setPersisted(3f)
            amount.setPersisted(4f)
            amount.current = 5f
            amount.restore()
            assertEquals(4f, amount.current)
            amount.reset()
            assertEquals(Behavior(3f, Pose(2f)), node.persistedComponent(id))
            assertEquals(2f, amount.current)
        }
    }

    @Test
    fun selectivePersistenceAndTransactionalEdits() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val node = scene.create("actor")
            val id = node.attach(Behavior())
            val ref = node.requireSingleComponent<Behavior>()
            val pose = ref.live.pose
            val label = ref[Behavior::pose].child(Pose::label)
            assertEquals(SourceValue.Absent, label.definition)
            assertEquals(SourceValue.Present(null), label.persisted)
            var changes = 0
            scene.onChanged.register { changes++ }
            ref.edit {
                factor = 10f
                this.pose.amount = 2f
                this.pose.label = "value"
            }
            assertEquals(1, changes)
            assertEquals(2f, pose.amount)
            assertFailsWith<IllegalStateException> {
                ref.edit {
                    this.pose.amount = 100f
                    error("rollback")
                }
            }
            assertEquals(1, changes)
            assertEquals(2f, pose.amount)
            ref.enabled.current = false
            label.commit()
            assertEquals(Behavior(pose = Pose(label = "value")), node.persistedComponent(id))
            assertTrue(node.persistedComponentEnabled(id))
            assertEquals(10f, ref.live.factor)
            ref[Behavior::factor].restore()
            assertEquals(0f, ref.live.factor)
            ref.live.pose = Pose(8f)
            assertFailsWith<IllegalStateException> { pose.amount = 4f }
            assertEquals(8f, ref.live.pose.amount)
            val snapshot = ref.data.current
            snapshot.pose.amount = 99f
            assertEquals(8f, ref.live.pose.amount)
            node.detach(id)
            node.attach(Behavior(), id)
            assertFailsWith<IllegalStateException> { label.commit() }
            assertEquals(Behavior(), node.component(id))
        }
    }

    @Test
    fun immutableNestedPropertyAndTemporaryOwner() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val node = scene.create("sound")
            node.attach(Sound(), persistent = false)
            val ref = node.requireSingleComponent<Sound>()
            val volume = ref[Sound::playback].child(SoundPlayback::volume)
            val changes = mutableListOf<SceneChangedEvent.Component>()
            scene.onChanged.register { if (it is SceneChangedEvent.Component) changes += it }
            volume.current = 0.25f
            assertEquals(0.25f, ref.live.playback.volume)
            assertEquals(setOf(listOf("playback", "volume")), assertIs<ComponentChange.Properties>(changes.single().change).paths.mapTo(linkedSetOf()) { it.keys })
            assertEquals(SourceValue.Absent, volume.persisted)
            assertFailsWith<IllegalStateException> { volume.commit() }
            assertFailsWith<IllegalStateException> { volume.reset() }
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
    fun animationMixesFromClientValueOnceAndDoesNotSaveTheFrame() {
        val clock = Clock()
        Scene(clock).use { scene ->
            val node = scene.create("actor")
            val id = node.attach(Behavior())
            val ref = node.requireSingleComponent<Behavior>()
            ref.live.factor = 8f
            val track = PropertyAnimationTrack(
                target = node.address, componentId = id, property = "weight",
                curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 10f, CurveInterpolation.LINEAR)))),
            )
            val moment = AnimationMoment(AnimationAsset(properties = listOf(track)), 0f, 0.5f)
            val player = AnimationScenePlayer()
            repeat(2) { player.apply(node, null, listOf(moment)) }
            assertEquals(7f, (node.component(id) as Behavior).factor)
            ref.data.commit()
            assertEquals(8f, (node.persistedComponent(id) as Behavior).factor)
            assertEquals(4f, ref.live.factor)
            assertEquals(7f, (node.component(id) as Behavior).factor)
            clock.interpolationTick++
            player.apply(node, null, listOf(moment))
            assertEquals(9f, (node.component(id) as Behavior).factor)
            player.clear()
            assertEquals(8f, (node.component(id) as Behavior).factor)
        }
    }

    @Test
    fun directAnimationAccessNeedsNoSerializerAndPreservesCurrent() {
        val curve = TrackCurve(keys = listOf(CurveKey(0f, 10f, CurveInterpolation.LINEAR)))
        val track = PropertyAnimationTrack(property = "amount", curves = listOf(curve))
        assertEquals(Pose(6f), ComponentFields.driveAll(Pose(2f), listOf(track), 0f, 0.5f))
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val node = scene.create("actor")
            val id = node.attach(Behavior())
            val ref = node.requireSingleComponent<Behavior>()
            ref.live.factor = 2f
            ref.enabled.current = false
            val tracks = listOf("weight", ComponentFields.ENABLED_PROPERTY).map {
                track.copy(target = node.address, componentId = id, property = it)
            }
            val moments = listOf(AnimationMoment(AnimationAsset(properties = tracks), 0f, 0.5f))
            val player = AnimationScenePlayer()
            val saved = node.editComponentData(id, syncOnly = false)
            repeat(2) { player.apply(node, null, moments) }
            assertEquals(6f, (node.component(id) as Behavior).factor)
            assertTrue(node.componentEnabled(id))
            assertEquals(2f, ref.live.factor)
            assertFalse(ref.enabled.current)
            assertEquals(Behavior(), node.persistedComponent(id))
            assertEquals(saved, node.editComponentData(id, syncOnly = false))
            val second = AnimationScenePlayer()
            second.apply(node, null, listOf(AnimationMoment(moments.single().animation, 0f, 1f)))
            assertEquals(10f, (node.component(id) as Behavior).factor)
            second.clear()
            assertEquals(6f, (node.component(id) as Behavior).factor)
            ref[Behavior::factor].commit()
            ref.enabled.commit()
            assertEquals(6f, (node.component(id) as Behavior).factor)
            assertTrue(node.componentEnabled(id))
            assertEquals(Behavior(factor = 2f), node.persistedComponent(id))
            assertFalse(node.persistedComponentEnabled(id))
            player.clear()
            assertEquals(2f, (node.component(id) as Behavior).factor)
            assertFalse(node.componentEnabled(id))
        }
    }
}
