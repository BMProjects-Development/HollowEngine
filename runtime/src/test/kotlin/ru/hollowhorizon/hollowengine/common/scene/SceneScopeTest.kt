package ru.hollowhorizon.hollowengine.common.scene

import kotlin.test.*

class SceneScopeTest {
    private interface Service
    private class Room : Component(), LocalSceneScope, Service
    private class Boundary : Component(), SceneScope

    @RequiresExtension(Service::class)
    private class LocalConsumer : Component() {
        var service: Service? = null
        override fun onEnable() { service = owner.extensionOrNull() }
        override fun onDisable() { service = null }
    }

    @RequiresComponent(Room::class, search = ComponentSearch.SCOPE)
    private class RoomConsumer : Component()

    @RequiresExtension(SceneWorldSpace::class)
    private class WorldConsumer : Component()

    @Test
    fun `ordinary links traverse scopes but constraints cannot split their endpoints`() {
        TestComponentTypes().use { types ->
            types.register(ChildOf::class)
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("root")
                val room = root.create("room")
                room.attachLocal(Room())
                val a = room.create("a")
                val b = room.create("b")
                assertSame(a, root.resolveAddress(root.targetAddressOf(a)))
                assertNull(root.resolveAddressInOwnSpace(a.address))
                assertFailsWith<IllegalArgumentException> { root.attach(ChildOf(a.address)) }
                val constraint = a.addComponent<ChildOf>()
                constraint.target = b
                assertFailsWith<IllegalArgumentException> { constraint.target = root }
                assertSame(b, constraint.target)
                assertFailsWith<IllegalArgumentException> { b.reparent(root) }
                assertFailsWith<IllegalArgumentException> { a.reparent(root) }
                constraint.target = null
                b.reparent(root)
                assertSame(root, b.parent)
            }
        }
    }

    @Test
    fun `the nearest provider supplies descendants and moving a branch rebinds its services`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val a = root.create("a")
            val b = root.create("b")
            val first = Room()
            val second = Room()
            val id = a.attachLocal(first)
            b.attachLocal(second)
            val group = a.create("group")
            val node = group.create("child")
            val consumer = LocalConsumer()
            node.attachLocal(consumer)
            node.attachLocal(RoomConsumer())
            assertSame(first, consumer.service)
            assertNull(a.extensionOrNull<Service>())
            assertSame(node, node.extensionOrNull<SceneObject>())
            assertFailsWith<IllegalArgumentException> { a.attachLocal(Boundary()) }
            assertFailsWith<IllegalArgumentException> { node.attachLocal(WorldConsumer()) }
            a.setComponentEnabled(id, false)
            assertNull(consumer.service)
            assertSame(first, node.scope)
            a.setComponentEnabled(id, true)
            assertSame(first, consumer.service)
            group.reparent(b)
            assertSame(second, consumer.service)
            assertFailsWith<IllegalArgumentException> { group.reparent(root) }
            assertSame(b, group.parent)
            val nested = b.create("nested")
            nested.attachLocal(Boundary())
            val child = nested.create("child")
            assertNull(child.extensionOrNull<Service>())
            assertFailsWith<IllegalArgumentException> { child.attachLocal(RoomConsumer()) }
        }
    }

    @Test
    fun `scope insertion and reparenting check existing requirements before changing the tree`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val world = root.create("world")
            val obj = world.create("body")
            val body = WorldConsumer()
            obj.attachLocal(body)
            assertFailsWith<IllegalArgumentException> { world.attachLocal(Room()) }
            val room = root.create("room")
            room.attachLocal(Room())
            assertFailsWith<IllegalArgumentException> { obj.reparent(room) }
            assertTrue(body.isActive)
            assertNull(obj.scope)
            assertSame(world, obj.parent)
        }
    }
}
