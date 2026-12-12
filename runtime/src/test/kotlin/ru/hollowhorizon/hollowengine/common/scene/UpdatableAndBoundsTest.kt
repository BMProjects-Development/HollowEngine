package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.Serializable
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentSyncPolicy
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient
import ru.hollowhorizon.hollowengine.common.utils.lazyOnClient
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

class UpdatableAndBoundsTest {
    @Serializable
    private data class MutableSlot(val key: String, var value: Int) : Updatable<MutableSlot> {
        var updateCalls = 0
            private set

        override fun canUpdate(new: MutableSlot): Boolean = key == new.key

        override fun update(new: MutableSlot): Boolean {
            updateCalls++
            if (value == new.value) return false
            value = new.value
            return true
        }
    }

    private class RecordingContext : SceneContext {
        override val side = LogicalSide.CLIENT
        val valueChanges = ArrayList<Pair<UUID, Any>>()

        override fun onComponentChanged(component: ComponentHandle, change: ComponentChange) {
            valueChanges += component.id to component.snapshot()
        }
    }

    @Test
    fun `Updatable component updates in place and bumps revision only when update returns true`() {
        val type = "test:updatable_slot".rl
        ComponentDescriptorRegistry.register(
            ComponentDescriptor(type, MutableSlot::class, MutableSlot.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
        )
        try {
            val context = RecordingContext()
            Scene(context).use { scene ->
                val node = scene.create("node")
                val initial = MutableSlot("a", 1)
                val id = node.attach(initial)
                var saveEvents = 0
                scene.onChanged.register { if (it.persistent) saveEvents++ }

                node.setComponent(id, MutableSlot("a", 1))
                assertSame(initial, node.components[id])
                assertEquals(1, initial.updateCalls)
                assertEquals(0, saveEvents)
                assertEquals(0, context.valueChanges.size)

                node.setComponent(id, MutableSlot("a", 2))
                assertSame(initial, node.components[id])
                assertEquals(2, initial.value)
                assertEquals(2, initial.updateCalls)
                assertEquals(1, saveEvents)
                assertEquals(1, context.valueChanges.size)
                assertSame(initial, context.valueChanges.single().second)

                val replacement = MutableSlot("b", 3)
                node.setComponent(id, replacement)
                assertNotSame(initial, node.components[id])
                assertSame(replacement, node.components[id])
                assertEquals(2, saveEvents)
            }
        } finally {
            ComponentDescriptorRegistry.unregister(type)
        }
    }

    @Test
    fun `lazyOnClient throws on server and initializes lazily on client`() {
        val previous = isPhysicalClient
        try {
            isPhysicalClient = false
            var count = 0
            val serverHolder = lazyOnClient { ++count }
            assertFailsWith<IllegalStateException> { serverHolder.value }
            assertEquals(0, count)

            isPhysicalClient = true
            val clientHolder = lazyOnClient { ++count }
            assertEquals(0, count)
            assertEquals(1, clientHolder.value)
            assertEquals(1, clientHolder.value)
            assertEquals(1, count)
        } finally {
            isPhysicalClient = previous
        }
    }

    @Test
    fun `SceneObject calculateBounds aggregates active visible Bounded components`() {
        val type = "test:bounded_mesh".rl
        val registered = ComponentDescriptorRegistry.descriptorOrNull(Mesh::class) == null
        if (registered) {
            ComponentDescriptorRegistry.register(
                ComponentDescriptor(type, Mesh::class, Mesh.serializer(), syncPolicy = ComponentSyncPolicy.SYNC),
            )
        }
        try {
            Scene(RecordingContext()).use { scene ->
                val root = scene.create("root")
                val boxA = root.create("a")
                boxA.localTransform.translate(2f, 1f, 0f).scale(2f)
                val meshA = boxA.attach(Mesh(BuiltInMeshIds.CUBE))

                val boxB = root.create("b")
                boxB.localTransform.translate(-3f, 0f, 0f)
                boxB.attach(Mesh(BuiltInMeshIds.CUBE))

                val combined = root.calculateBounds()
                assertEquals(Bounds3f(Vec3f(-3.5f, -0.5f, -1f), Vec3f(3f, 2f, 1f)), combined)

                boxB.persistedEnabled = false
                assertEquals(Bounds3f(Vec3f(1f, 0f, -1f), Vec3f(3f, 2f, 1f)), root.calculateBounds())

                boxA.setComponentEnabled(meshA, false)
                assertNull(root.calculateBounds())

                boxA.setComponentEnabled(meshA, true)
                root.persistedEnabled = false
                assertNull(root.calculateBounds())
            }
        } finally {
            if (registered) ComponentDescriptorRegistry.unregister(type)
        }
    }

    @Test
    fun `BoundsBuilder merges and inflates bounds accurately`() {
        val builder = BoundsBuilder()
        assertNull(builder.build())
        builder.merge(Bounds3f(Vec3f(-1f, 0f, -2f), Vec3f(1f, 2f, 2f)))
        builder.include(3f, -1f, 0f)
        val built = builder.build()
        assertEquals(Bounds3f(Vec3f(-1f, -1f, -2f), Vec3f(3f, 2f, 2f)), built)
        assertEquals(4f, built?.span)
        assertEquals(Vec3f(1f, 0.5f, 0f), built?.center)
    }
}
