package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Persistent
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.api.schema.schema
import ru.hollowhorizon.hollowengine.api.schema.get
import ru.hollowhorizon.hollowengine.client.scene.ClientSceneContext
import ru.hollowhorizon.hollowengine.client.scene.SceneComponentKey
import ru.hollowhorizon.hollowengine.client.scene.SceneComponentSystem
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ComponentFields
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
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

    abstract class BaseProps : Component() {
        @Syncable var offset: Vec3f = Vec3f.ZERO
    }

    @Registerable
    @SerialName("test:sided_beacon")
    @Runtime(ClientBeacon::class, LogicalSide.CLIENT)
    open class Beacon : BaseProps() {
        @Syncable var radius: Float = 1f
        @Syncable var target: SceneObject? by nodeRef()
        @Syncable var merchant: Merchant? by componentRef()
        @Persistent var extra: CompoundTag = CompoundTag()
        @Local val changedKeys = mutableListOf<String>()

        override fun onChanged(paths: Set<SchemaPath>) {
            changedKeys += paths.mapNotNull { it.rootField?.key }
        }
    }

    class ClientBeacon : Beacon() {
        var clientFlag = true
    }

    @Registerable
    @SerialName("test:ambiguous")
    @Runtime(First::class, LogicalSide.SERVER)
    @Runtime(Second::class, LogicalSide.SERVER)
    open class Ambiguous : Component()
    class First : Ambiguous()
    class Second : Ambiguous()

    @Test
    fun duplicateRuntimeDoesNotPublishAPartialRegistration() {
        assertFailsWith<IllegalArgumentException> { ComponentRegistry.registerAnnotated(Ambiguous::class.java) }
        assertNull(ComponentRegistry.ofOrNull(Ambiguous::class))
        assertNotNull(ComponentRegistry.ofOrNull(Beacon::class))
    }

    @BeforeTest
    fun register() {
        ComponentRegistry.registerAnnotated(Merchant::class.java)
        ComponentRegistry.registerAnnotated(Beacon::class.java)
    }

    @AfterTest
    fun unregister() {
        ComponentRegistry.unregister("test:merchant".rl)
        ComponentRegistry.unregister("test:sided_beacon".rl)
    }

    @Test
    fun clientSystemReceivesRuntimeActivityAndFieldChangesUnderTheSameType() {
        val events = mutableListOf<ComponentActivity>()
        val radii = mutableListOf<Float>()
        val system = object : SceneComponentSystem {
            override fun onStateChanged(binding: SceneComponentKey, state: ComponentActivity) {
                events += state
            }

            override fun onValueChanged(binding: SceneComponentKey, value: Any) {
                radii += assertIs<ClientBeacon>(value).radius
            }
        }
        ClientSceneContext.registerSystem(Beacon::class) { system }.use {
            Scene(ClientSceneContext()).use { scene ->
                val owner = scene.create("tower")
                val beacon = owner.addComponent<Beacon>()
                beacon.radius = 5f
                owner.setComponentEnabled(beacon.componentId, false)
                beacon.radius = 7f
                owner.detach(beacon.componentId)
            }
        }
        assertEquals(listOf(ComponentActivity.ACTIVE, ComponentActivity.SUSPENDED, ComponentActivity.REMOVED), events)
        assertEquals(listOf(5f), radii)
    }

    @Test
    fun createsOwnedInstanceAndSelectsFields() {
        Scene(SceneContext.SERVER).use { scene ->
            val owner = scene.create("shop")
            val merchant = owner.addComponent<Merchant>(enabled = false) { money = 20 }
            assertSame(merchant, owner.component(merchant.componentId))
            assertEquals(20, merchant.observed)
            assertFalse(merchant.isActive)
            assertEquals(listOf("balance", "items", "stock"), merchant.schema().persistentFields.map { it.key })
            assertEquals(listOf("visible"), merchant.schema().syncedFields.map { it.key })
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
                assertEquals(7, owner.componentsOfType<Merchant>().single().observed)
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
            val saved = ScenePrefab.branch(owner, ComponentProjection.TRANSFER)
            val restored = scene.create("restored")
            PrefabOverrides.replace(restored, saved)
            val result = restored.component(a.componentId) as Merchant
            assertEquals(20, result.observed)
            assertEquals(listOf(99, 101), result.peers)
            assertFalse(result.isActive)
            assertFalse(result.visible)
            assertEquals(99, result.custom)
            assertEquals(30, (restored.component(b.componentId) as Merchant).money)
            val deferred = SceneComponentData.forNetwork(SceneComponentData.write(owner).getCompound(a.componentId.toString()))
            assertFalse(assertNotNull(deferred).contains("state"))
            assertEquals(setOf("visible"), deferred.getCompound("data").allKeys)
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
            val items = merchant.items
            val observed = mutableListOf<Triple<Int, Int, Int>>()
            scene.onChanged.register {
                if (it !is SceneChangedEvent.Component || it.change !is ComponentChange.Properties) return@register
                observed += Triple(merchant.money, merchant.stock.getValue("food").single().count, items.size)
            }
            assertFailsWith<IllegalStateException> {
                merchant.apply {
                    money = 50
                    assertEquals(50, merchant.money)
                    stock.getValue("food").single().count = 9
                    items.add("second")
                    error("Interrupted edit")
                }
            }
            assertSame(merchant, owner.component(merchant.componentId))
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
    fun localCollectionWritesRetainOwnershipAndReferencesUseTheSchemaAddress() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("shop")
            val target = root.create("target")
            val merchant = target.addComponent<Merchant>()
            val beacon = root.addComponent<Beacon>()
            val events = mutableListOf<Boolean>()
            scene.onChanged.register { if (it is SceneChangedEvent.Component) events += it.replicate }
            val items = merchant.items
            merchant[Merchant::items].setLocal(mutableListOf("second"))
            assertFailsWith<IllegalStateException> { items.add("stale") }
            merchant.items.add("third")
            val stock = merchant.stock.getValue("food").single()
            stock[Stock::count].setLocal(4)
            assertEquals(4, stock.count)
            stock.count++
            beacon[Beacon::target].setLocal(target)
            beacon[Beacon::merchant].setLocal(merchant)
            assertSame(target, beacon.target)
            assertSame(merchant, beacon.merchant)
            assertEquals(listOf(false, true, false, true, false, false), events)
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
            merchant.items.add("second")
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

    @Test
    fun configurationCopyIsolatedFromLiveFieldsAndRuntimeState() {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("root")
            val beacon = root.addComponent<Beacon> { radius = 4f }
            assertEquals(Beacon::class, beacon::class)
            beacon.extra.putInt("value", 1)
            beacon.changedKeys += "private"
            val copy = beacon.cloneConfig()
            assertEquals(4f, copy.radius)
            copy.extra.putInt("value", 2)
            assertEquals(1, beacon.extra.getInt("value"))
            assertTrue(copy.changedKeys.isEmpty())
            assertNull(copy.sceneObject)
            val merchant = root.addComponent<Merchant>()
            val preview = merchant.cloneConfig()
            preview.stock.getValue("food").single().count = 9
            assertEquals(2, merchant.stock.getValue("food").single().count)
        }
    }

    @Test
    fun runtimeSubclassInheritanceRefsAndSerializableFieldsWork() {
        Scene(object : SceneContext { override val side = LogicalSide.CLIENT }).use { clientScene ->
            val root = clientScene.create("root")
            val other = root.create("other")
            val merchant = other.addComponent<Merchant>()
            val beacon = root.addComponent<Beacon>()

            assertIs<ClientBeacon>(beacon)
            assertTrue(beacon.clientFlag)
            assertSame(beacon, root.componentOfType<Beacon>())

            beacon.offset = Vec3f(1f, 2f, 3f)
            beacon.radius = 5f
            beacon.target = other
            beacon.merchant = merchant
            assertSame(other, beacon.target)
            assertSame(merchant, beacon.merchant)
            assertEquals(listOf("offset", "radius", "target", "merchant"), beacon.changedKeys)

            val savedSync = beacon.schema().syncCodec.save(beacon)
            val restored = Beacon()
            restored.schema().syncCodec.restore(restored, savedSync)
            assertEquals(Vec3f(1f, 2f, 3f), restored.offset)
            assertEquals(5f, restored.radius)

            val mirror = root.create("mirror")
            val attachedId = mirror.attach(restored)
            val liveMirror = assertIs<ClientBeacon>(mirror.component(attachedId))
            assertEquals(beacon.offset, liveMirror.offset)
            assertEquals(beacon.radius, liveMirror.radius)
            assertFailsWith<IllegalStateException> { mirror.create("another").attach(beacon) }
            mirror.setUniqueComponent(Beacon().apply { radius = 7f })
            assertSame(liveMirror, mirror.component(attachedId))
            assertEquals(7f, liveMirror.radius)
            mirror.setComponent(attachedId, restored)
            assertSame(other, liveMirror.target)
            assertSame(merchant, liveMirror.merchant)

            other.remove()
            assertNull(beacon.target)
            assertNull(beacon.merchant)
        }

        Scene(SceneContext.SERVER).use { serverScene ->
            val beacon = serverScene.create("root").addComponent<Beacon>()
            assertEquals(Beacon::class, beacon::class)
            beacon.extra = CompoundTag().apply { putInt("k", 7) }
            val stateTag = beacon.schema().stateCodec.save(beacon)
            val restored = Beacon()
            restored.schema().stateCodec.restore(restored, stateTag)
            assertEquals(7, restored.extra.getInt("k"))
        }
    }
}
