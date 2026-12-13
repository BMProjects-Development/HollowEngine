package ru.hollowhorizon.hollowengine.common.scene

import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.utils.isPhysicalClient
import ru.hollowhorizon.hollowengine.common.utils.lazyOnClient
import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f
import ru.hollowhorizon.hollowengine.common.utils.math.BoundsBuilder
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.rl
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class UpdatableAndBoundsTest {
    private class ClientContext : SceneContext {
        override val side = LogicalSide.CLIENT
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
        val registered = ComponentRegistry.ofOrNull(Mesh::class) == null
        if (registered) {
            ComponentRegistry.register(type, Mesh::class, synced = true)
        }
        try {
            Scene(ClientContext()).use { scene ->
                val root = scene.create("root")
                val boxA = root.create("a")
                boxA.localTransform.translate(2f, 1f, 0f).scale(2f)
                val meshA = boxA.attach(Mesh(BuiltInMeshIds.CUBE))

                val boxB = root.create("b")
                boxB.localTransform.translate(-3f, 0f, 0f)
                boxB.attach(Mesh(BuiltInMeshIds.CUBE))

                val combined = root.calculateBounds()
                assertEquals(Bounds3f(Vec3f(-3.5f, -0.5f, -1f), Vec3f(3f, 2f, 1f)), combined)

                boxB.enabled = false
                assertEquals(Bounds3f(Vec3f(1f, 0f, -1f), Vec3f(3f, 2f, 1f)), root.calculateBounds())

                boxA.setComponentEnabled(meshA, false)
                assertNull(root.calculateBounds())

                boxA.setComponentEnabled(meshA, true)
                root.enabled = false
                assertNull(root.calculateBounds())
            }
        } finally {
            if (registered) ComponentRegistry.unregister(type)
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
