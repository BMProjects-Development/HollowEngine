package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.*

class LiveComponentTest {
    @SchemaType
    @Serializable
    data class Stock(var count: Int = 0)

    @Registerable
    @SerialName("test:merchant")
    @AllowMultiple
    class Merchant : Component() {
        @Persistent @SerialName("balance") var money = 1
        @Syncable var visible = true
        @Persistent var items = mutableListOf("first")
        var weight = 0f
        @Local var custom = 0
        override fun onSave(tag: CompoundTag) { tag.putInt("manual", custom) }
        override fun onLoad(tag: CompoundTag) { custom = tag.getInt("manual") }
        @Persistent var stock = mutableMapOf("food" to mutableListOf(Stock(2)))
        @Local var peers = emptyList<Int>()
        @Local var observed = -1
        override fun onAwake() {
            check(owner.scene.extensionOrNull<ComponentLoad>() == null)
            observed = money
            peers = owner.componentsOfType<Merchant>().map { it.custom }.sorted()
        }
    }

    @BeforeTest
    fun register() { ComponentDescriptorRegistry.registerAnnotated(Merchant::class.java) }

    @AfterTest
    fun unregister() { ComponentDescriptorRegistry.unregisterDescriptor("test:merchant".rl) }

    @Test
    fun createsOwnedInstanceAndSelectsFields() {
        Scene(SceneContext.SERVER).use { scene ->
            val owner = scene.create("shop")
            val merchant = owner.addComponent<Merchant>(enabled = false) { money = 20 }
            assertSame(merchant, owner.component(merchant.componentId))
            assertEquals(20, merchant.observed)
            assertFalse(merchant.isActive)
            assertEquals(listOf("balance", "items", "stock"), merchant.schema().persistent.map { it.key })
            assertEquals(listOf("visible"), merchant.schema().synced.map { it.key })
            assertEquals(listOf("balance", "visible", "items", "weight", "stock"), merchant.schema().configuration.map { it.key })
            val tag = merchant.schema().stateCodec.save(merchant)
            assertEquals(setOf("balance", "items", "stock"), tag.allKeys)
            val another = Merchant()
            another.schema().stateCodec.restore(another, tag)
            assertEquals(20, another.money)
        }
    }

    @Test
    fun loadScopeIsLocalToTheSceneAndReleasedBeforeRetry() {
        Scene(SceneContext.SERVER).use { scene ->
            Scene(scene.context).use { other ->
                val owner = scene.create("shop")
                val failed = assertFailsWith<IllegalStateException> {
                    scene.loadComponents {
                        val batch = assertNotNull(scene.extensionOrNull<ComponentLoad>())
                        scene.loadComponents {
                            assertSame(batch, scene.extensionOrNull<ComponentLoad>())
                            assertNull(other.extensionOrNull<ComponentLoad>())
                            owner.addComponent<Merchant>()
                        }
                        error("Interrupted load")
                    }
                }
                assertEquals("Interrupted load", failed.message)
                assertNull(scene.extensionOrNull<ComponentLoad>())
                assertTrue(owner.componentsOfType<Merchant>().isEmpty())
                scene.loadComponents { owner.addComponent<Merchant> { money = 7 } }
                assertEquals(7, owner.requireSingleComponent<Merchant>().live.observed)
            }
        }
    }

    @Test
    fun transferRestoresLiveValuesAndManualSectionsBeforeAwake() {
        Scene(SceneContext.SERVER).use { scene ->
            val owner = scene.create("shop")
            val a = owner.addComponent<Merchant>(enabled = false) { money = 20 }
            val b = owner.addComponent<Merchant> { money = 30 }
            a.custom = 99
            b.custom = 101
            a.visible = false
            val saved = SceneTreeData.write(owner, false)
            val restored = scene.create("restored")
            SceneTreeData.apply(restored, saved, false)
            val result = restored.component(a.componentId) as Merchant
            assertEquals(20, result.observed)
            assertEquals(listOf(99, 101), result.peers)
            assertFalse(result.isActive)
            assertFalse(result.visible)
            assertEquals(99, result.custom)
            assertEquals(30, (restored.component(b.componentId) as Merchant).money)
            val deferred = SceneComponentData.forNetwork(SceneComponentData.write(owner).getCompound(a.componentId.toString()))
            assertFalse(assertNotNull(deferred).contains("state"))
            assertTrue(deferred.getCompound("data").isEmpty)
            val sync = SceneComponentData.write(owner, true)
            assertEquals(setOf("visible"), sync.getCompound(a.componentId.toString()).getCompound("data").allKeys)
            result.money = 42
            SceneComponentData.apply(restored, sync, true)
            assertSame(result, restored.component(a.componentId))
            assertEquals(42, result.money)
            assertFalse(result.visible)
            assertEquals(99, result.custom)
        }
    }

    @Test
    fun editsPublishEachWriteAndKeepChangesOnFailure() {
        Scene(SceneContext.SERVER).use { scene ->
            val owner = scene.create("shop")
            val merchant = owner.addComponent<Merchant>()
            val ref = owner.requireSingleComponent<Merchant>()
            val items = merchant.items
            val observed = mutableListOf<Triple<Int, Int, Int>>()
            scene.onChanged.register {
                if (it !is SceneChangedEvent.Component || it.change !is ComponentChange.Properties) return@register
                observed += Triple(merchant.money, merchant.stock.getValue("food").single().count, items.size)
            }
            assertFailsWith<IllegalStateException> {
                ref.edit {
                    money = 50
                    assertEquals(50, merchant.money)
                    stock.getValue("food").single().count = 9
                    items.add("second")
                    error("Interrupted edit")
                }
            }
            assertSame(merchant, ref.live)
            assertSame(items, merchant.items)
            assertEquals(50, merchant.money)
            assertEquals(9, merchant.stock.getValue("food").single().count)
            assertEquals(listOf("first", "second"), merchant.items)
            assertEquals(listOf(Triple(50, 2, 1), Triple(50, 9, 1), Triple(50, 9, 2)), observed)
        }
    }

    @Test
    fun malformedCollectionDoesNotPublishEarlierDecodedFields() {
        Scene(SceneContext.SERVER).use { scene ->
            val merchant = scene.create("shop").addComponent<Merchant>()
            val invalid = CompoundTag().apply {
                putInt("balance", 50)
                putString("items", "invalid")
            }
            var changes = 0
            scene.onChanged.register { changes++ }
            assertFailsWith<IllegalStateException> { merchant.schema().stateCodec.restore(merchant, invalid) }
            assertEquals(1, merchant.money)
            assertEquals(0, changes)
        }
    }

    @Test
    fun editorPreviewDoesNotMutateTheSourceOrPublishChanges() {
        Scene(SceneContext.SERVER).use { scene ->
            val merchant = scene.create("shop").addComponent<Merchant>()
            val track = PropertyAnimationTrack(
                property = "balance",
                curves = listOf(TrackCurve(keys = listOf(CurveKey(0f, 20f, CurveInterpolation.LINEAR)))),
            )
            var changes = 0
            scene.onChanged.register { changes++ }
            val shown = ComponentFields.driveAll(merchant, listOf(track), 0f, 1f) as Merchant
            assertEquals(20, shown.money)
            assertEquals(1, merchant.money)
            assertEquals(0, changes)
        }
    }

    @Test
    fun clientWritesAreVisibleImmediately() {
        Scene(object : SceneContext { override val side = LogicalSide.CLIENT }).use { scene ->
            val merchant = scene.create("shop").addComponent<Merchant>()
            merchant.weight = 2f
            merchant.weight = 8f
            assertEquals(8f, merchant.weight)
        }
    }

    @Test
    fun directCollectionChangesPublishAndRemovedBranchesLoseWriteAccess() {
        Scene(SceneContext.SERVER).use { scene ->
            val owner = scene.create("shop")
            val merchant = owner.addComponent<Merchant>()
            var changes = 0
            scene.onChanged.register { changes++ }
            val food = merchant.stock.getValue("food")
            val stock = food.first()
            stock.count++
            assertEquals(1, changes)
            food.listIterator().apply { next(); remove() }
            assertFailsWith<IllegalStateException> { stock.count++ }
            merchant.stock.entries.single().setValue(mutableListOf(Stock(5)))
            assertFailsWith<IllegalStateException> { food.add(Stock(10)) }
            assertEquals(3, changes)
            owner.requireSingleComponent<Merchant>().edit { items.add("second") }
            merchant.items.subList(0, 1).clear()
            assertEquals(listOf("second"), merchant.items)
            assertEquals(5, changes)
            val saved = merchant.schema().stateCodec.save(merchant)
            val reloaded = Merchant()
            reloaded.schema().stateCodec.restore(reloaded, saved)
            assertEquals(5, reloaded.stock.getValue("food").single().count)
            owner.detach(merchant.componentId)
            assertFailsWith<IllegalStateException> { merchant.items.add("third") }
        }
    }
}
