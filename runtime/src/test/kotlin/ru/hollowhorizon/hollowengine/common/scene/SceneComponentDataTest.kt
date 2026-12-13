package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SceneComponentDataTest {
    @SchemaType
    @Syncable
    @SerialName("test:scene_data")
    class Label(var text: String = "") : Component()

    @SchemaType
    @SerialName("test:server_data")
    class PrivateValue(var value: Int = 1) : Component()

    @SchemaType
    class Unregistered : Component()

    @AfterTest
    fun tearDown() {
        ComponentRegistry.unregister("test:scene_data".rl)
        ComponentRegistry.unregister("test:server_data".rl)
    }

    @Test
    fun `registered components persist and only tracked data is applied from network snapshots`() {
        ComponentRegistry.register("test:scene_data".rl, Label::class)
        ComponentRegistry.register("test:server_data".rl, PrivateValue::class)
        val context = object : SceneContext { override val side = LogicalSide.SERVER }
        Scene(context).use { from ->
            Scene(context).use { to ->
                val original = from.create("original")
                assertFailsWith<IllegalArgumentException> { original.attach(Unregistered()) }
                val loaded = to.create("loaded")
                val id = original.attach(Label("before"), enabled = false)
                val privateId = original.attach(PrivateValue())
                SceneComponentData.apply(loaded, SceneComponentData.write(original), syncOnly = false)
                assertEquals("before", (loaded.components[id] as? Label)?.text)
                assertEquals(1, (loaded.components[privateId] as? PrivateValue)?.value)
                assertFalse(loaded.componentEnabled(id))

                original.setComponent(id, Label("after"))
                original.setComponentEnabled(id, true)
                val update = SceneComponentData.write(original, syncOnly = true)
                assertFalse(update.contains(privateId.toString()))
                SceneComponentData.apply(loaded, update, syncOnly = true)
                assertEquals("after", (loaded.components[id] as? Label)?.text)
                assertTrue(loaded.componentEnabled(id))
                SceneComponentData.apply(loaded, CompoundTag(), syncOnly = true)
                assertEquals(setOf(privateId), loaded.components.keys)
                assertEquals(1, (loaded.components[privateId] as? PrivateValue)?.value)
            }
        }
    }

    @Test
    fun `authored effect retains its source and identity across tracker updates`() {
        val context = object : SceneContext { override val side = LogicalSide.SERVER }
        val id = UUID.randomUUID()
        Scene(context).use { first ->
            Scene(context).use { second ->
                val from = first.create("from")
                val to = second.create("to")
                val owner = from.create("effect")
                owner.setSceneSource(SceneSource("hollowengine:vfx/soul.vfx"))
                owner.localTransform.set(TrsTransformF().translate(0f, 2f, 0f))
                assertEquals(SceneSource("hollowengine:vfx/soul.vfx"), owner.sceneSource)

                SceneTreeData.apply(to, SceneTreeData.write(from, syncOnly = false), syncOnly = false)
                val copy = to.children.single()
                assertEquals(owner.name, copy.name)
                assertFalse(copy.isImported)
                assertEquals(owner.sceneSource, copy.sceneSource)
                owner.localTransform.set(TrsTransformF().set(owner.localTransform).translate(4f, 0f, 0f))
                SceneTreeData.apply(to, SceneTreeData.write(from, syncOnly = true), syncOnly = true)
                assertSame(copy, to.children.single())
                assertEquals(Vec3f(4f, 2f, 0f), copy.localTransform.translation)
                owner.remove()
                SceneTreeData.apply(to, SceneTreeData.write(from, syncOnly = true), syncOnly = true)
                assertTrue(to.children.isEmpty())
            }
        }
    }
}
