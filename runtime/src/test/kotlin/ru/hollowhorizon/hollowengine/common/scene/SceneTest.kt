package ru.hollowhorizon.hollowengine.common.scene

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.pose.poseDriver
import ru.hollowhorizon.hollowengine.common.scene.pose.poseDriverOrNull
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.*

class SceneTest {
    @Test
    fun removingBranchReleasesOnlyItsPoseDrivers() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val parent = root.create("parent")
            val child = parent.create("child")
            val retained = root.poseDriver()
            parent.poseDriver()
            child.poseDriver()
            parent.remove()
            assertNull(parent.poseDriverOrNull())
            assertNull(child.poseDriverOrNull())
            assertSame(retained, root.poseDriverOrNull())
        }
    }

    @Test
    fun `scene follows an external parent matrix without allocating a new world matrix`() {
        val parent = object : SceneTransformParent {
            override val matrix = MutableMat4f()
            override var version = 0
        }
        val scene = Scene(object : SceneContext { override val side = LogicalSide.CLIENT }, parent)
        val node = scene.create("node")
        node.localTransform.translate(1f, 0f, 0f)
        val matrix = node.worldTransform
        assertEquals(1f, matrix.getTranslation().x)

        parent.matrix.translate(3f, 0f, 0f)
        parent.version++
        assertSame(matrix, node.worldTransform)
        assertEquals(4f, matrix.getTranslation().x)
        scene.close()
    }
    private fun scene(side: LogicalSide = LogicalSide.SERVER) = Scene(object : SceneContext {
        override val side = side
    })

    @SchemaType
    @AllowMultiple
    private open class TestComponent(
        var value: String = "",
        @Local val onAwakeHook: (TestComponent.() -> Unit)? = null,
        @Local val onEnableHook: (TestComponent.() -> Unit)? = null,
        @Local val onChangedHook: (TestComponent.() -> Unit)? = null,
        @Local val onDisableHook: (TestComponent.() -> Unit)? = null,
        @Local val onDestroyHook: (TestComponent.() -> Unit)? = null,
    ) : Component() {
        override fun onAwake() { onAwakeHook?.invoke(this) }
        override fun onEnable() { onEnableHook?.invoke(this) }
        override fun onChanged(paths: Set<SchemaPath>) { onChangedHook?.invoke(this) }
        override fun onDisable() { onDisableHook?.invoke(this) }
        override fun onDestroy() { onDestroyHook?.invoke(this) }
    }

    @SchemaType
    @RequiresCapability(Scene::class)
    private class RootComponent : Component()

    @SchemaType
    @Runtime(ObjectOnlyRuntime::class, LogicalSide.SERVER)
    private open class ObjectOnlySpec(var label: String = "obj") : Component()

    private class ObjectOnlyRuntime : ObjectOnlySpec()

    @SchemaType
    @RequiresCapability(ComponentOwner::class)
    @Runtime(OwnerRuntime::class, LogicalSide.SERVER)
    private open class OwnerSpec(var label: String = "owner") : Component()

    private class OwnerRuntime : OwnerSpec()

    companion object {
        @JvmStatic
        @BeforeAll
        fun registerComponents() {
            ComponentRegistry.register("test:scene_fixture".rl, TestComponent::class)
            ComponentRegistry.register("test:scene_root_only".rl, RootComponent::class)
            ComponentRegistry.register("test:object_only_runtime".rl, ObjectOnlySpec::class)
            ComponentRegistry.register("test:owner_runtime".rl, OwnerSpec::class)
        }

        @JvmStatic
        @AfterAll
        fun unregisterComponents() {
            ComponentRegistry.unregister("test:scene_fixture".rl)
            ComponentRegistry.unregister("test:scene_root_only".rl)
            ComponentRegistry.unregister("test:object_only_runtime".rl)
            ComponentRegistry.unregister("test:owner_runtime".rl)
        }
    }

    @Test
    fun `world matrix follows parent changes without reallocating`() {
        val scene = scene()
        val parent = scene.create("parent")
        val child = parent.create("child")
        val matrix = child.worldTransform
        assertEquals(0f, matrix.getTranslation().x)
        assertSame(matrix, child.worldTransform)

        parent.localTransform.translate(2f, 0f, 0f)
        assertSame(matrix, child.worldTransform)
        assertEquals(2f, child.worldTransform.getTranslation().x)
        scene.close()
    }

    @Test
    fun `path addresses resolve nested instances without ambiguity`() {
        val scene = scene()
        val character = scene.create("character")
        val left = character.importChild("left").importChild("hand")
        val right = character.importChild("right").importChild("hand")
        val sword = right.create("sword")
        val swordBone = sword.importChild("hand")
        val second = scene.create("second").importChild("right").importChild("hand")

        assertEquals(listOf("character", "left", "hand"), left.address.path)
        assertNotEquals(left.address, right.address)
        assertNotEquals(right.address, second.address)
        assertEquals(listOf("character", "right", "hand", "sword", "hand"), swordBone.address.path)
        listOf(character, left, right, sword, swordBone, second).forEach { assertSame(it, scene.resolve(it.address)) }
        assertNull(scene.resolve(SceneAddress(listOf("character", "right", "sword", "hand"))))
        assertFailsWith<IllegalArgumentException> { character.importChild("right") }
        assertFailsWith<IllegalArgumentException> { left.rename("  ") }
        assertFailsWith<IllegalArgumentException> { scene.create("character") }
        val oldAddress = left.address
        left.rename("renamed/hand")
        assertNull(scene.resolve(oldAddress))
        assertSame(left, scene.resolve(left.address))
        val swordAddress = swordBone.address
        sword.remove()
        assertNull(scene.resolve(swordAddress))
    }

    @Test
    fun `unique sibling names keep distinct addresses even when names contain numbers`() {
        val scene = scene()
        val root = scene.create("model")
        val first = root.importChild("hand")
        val second = root.importChild("hand#2")
        val named = root.importChild("hand (2)")
        val other = root.importChild("other").importChild("hand")
        assertEquals(listOf("model", "hand"), first.address.path)
        assertEquals(listOf("model", "hand#2"), second.address.path)
        assertNotEquals(second.address, named.address)
        assertNotEquals(second.address, other.address)
        listOf(first, second, named, other).forEach { assertSame(it, scene.resolve(it.address)) }
        assertFailsWith<IllegalArgumentException> { root.create("hand") }
        assertFailsWith<IllegalArgumentException> { root.importChild("hand") }
    }

    @Test
    fun `paths resolve after rebuilding an instance with the same structure`() {
        val firstScene = scene()
        val original = firstScene.create("model")
        original.importChild("hand")
        val originalSecond = original.importChild("hand#2").importChild("finger")
        val address = originalSecond.address
        firstScene.close()

        val secondScene = scene()
        val reloaded = secondScene.create("model")
        reloaded.importChild("hand")
        val reloadedSecond = reloaded.importChild("hand#2").importChild("finger")
        assertSame(reloadedSecond, secondScene.resolve(address))
    }

    @Test
    fun `children snapshots and lookup update through synthetic branches`() {
        val scene = scene()
        val root = scene.create("root")
        val roots = scene.children
        assertSame(roots, scene.children)
        val initial = root.children
        assertSame(initial, root.children)
        val firstHidden = root.importSynthetic("correction")
        val secondHidden = firstHidden.importSynthetic("pivot")
        val first = secondHidden.importChild("hand")
        val snapshot = root.children
        assertSame(snapshot, root.children)
        assertEquals(listOf(first), snapshot)
        assertTrue(initial.isEmpty())
        assertSame(root, first.parent)
        assertSame(first, scene.resolve(first.address))

        val second = secondHidden.importChild("hand#2")
        assertNotEquals(snapshot.size, root.children.size)
        assertSame(second, scene.resolve(second.address))
        first.rename("renamed")
        assertSame(first, scene.resolve(first.address))
        assertNull(scene.resolve(SceneAddress(listOf("root", "hand"))))
        second.remove()
        assertEquals(listOf(first), root.children)
        firstHidden.remove()
        assertTrue(root.children.isEmpty())
        root.remove()
        assertTrue(scene.children.isEmpty())
        assertEquals(listOf(root), roots)
    }

    @Test
    fun `moving imported nodes across synthetic transforms preserves objects and components`() {
        val scene = scene()
        val root = scene.create("model")
        val oldPivot = root.importSynthetic("old")
        oldPivot.localTransform.translate(2f, 0f, 0f)
        val hand = oldPivot.importChild("hand")
        val sword = hand.create("sword")
        val value = TestComponent("sound")
        val id = hand.attach(value)
        val address = hand.address
        assertEquals(2f, hand.worldTransform.getTranslation().x)

        val newPivot = root.importSynthetic("new")
        newPivot.localTransform.translate(5f, 0f, 0f)
        hand.moveWithinLogicalParent(newPivot)
        oldPivot.remove()

        assertSame(hand, scene.resolve(address))
        assertSame(root, hand.parent)
        assertSame(sword, hand.children.single())
        assertSame(value, hand.components[id])
        assertEquals(5f, hand.worldTransform.getTranslation().x)
        assertFailsWith<IllegalArgumentException> { hand.moveWithinLogicalParent(sword) }
        assertSame(hand, scene.resolve(address))
        scene.close()
    }

    @Test
    fun `moving into and out of disabled synthetic branches suspends and resumes components`() {
        val scene = scene()
        val root = scene.create("model")
        val active = root.importSynthetic("active")
        val disabled = root.importSynthetic("disabled")
        disabled.enabled = false
        val node = active.importChild("bone")
        val events = mutableListOf<String>()
        node.attach(
            TestComponent(
                value = "value",
                onEnableHook = { events += "activate" },
                onDisableHook = { events += "suspend" },
            ),
        )

        node.moveWithinLogicalParent(disabled)
        assertFalse(node.isActive)
        node.moveWithinLogicalParent(active)
        assertTrue(node.isActive)
        assertEquals(listOf("activate", "suspend", "activate"), events)
        scene.close()
    }

    @Test
    fun `component snapshots are reused and invalidated on mutation and rollback`() {
        val node = scene().create("owner")
        val empty = node.components
        val first = TestComponent("first")
        val id = node.attach(first)
        val all = node.components
        assertSame(all, node.components)
        assertSame(first, node.components[id])
        val second = TestComponent("second")
        val secondId = node.attach(second)
        assertTrue(empty.isEmpty())
        assertEquals(mapOf(id to first), all)
        assertEquals(listOf(first, second), node.componentsOfType<TestComponent>())
        node.detach(id)
        assertEquals(mapOf(secondId to second), node.components)

        val failing = TestComponent(
            value = "bad",
            onAwakeHook = {
                assertEquals(2, owner.components.size)
                error("failed")
            },
        )
        assertFailsWith<IllegalStateException> { node.attach(failing) }
        assertEquals(mapOf(secondId to second), node.components)
    }

    @Test
    fun `world transform composes parent and local matrices`() {
        val root = scene().create("root")
        val child = root.create("child")
        root.localTransform.translate(2f, 0f, 0f)
        child.localTransform.translate(0f, 3f, 0f)
        val point = MutableVec3f()
        child.worldTransform.transform(point, 1f)
        assertEquals(2f, point.x)
        assertEquals(3f, point.y)
    }

    @Test
    fun `world matrix is reused and follows changes at every level`() {
        val root = scene().create("root")
        val parent = root.create("parent")
        val child = parent.create("child")
        val other = root.create("other")
        val childMatrix = child.worldTransform
        val otherMatrix = other.worldTransform

        fun position() = MutableVec3f().also { child.worldTransform.transform(it, 1f) }

        assertSame(childMatrix, child.worldTransform)
        child.localTransform.translate(1f, 0f, 0f)
        assertEquals(1f, position().x)
        parent.localTransform.translate(0f, 2f, 0f)
        assertEquals(2f, position().y)
        root.localTransform.translate(0f, 0f, 3f)
        assertEquals(3f, position().z)
        assertSame(childMatrix, child.worldTransform)
        assertSame(otherMatrix, other.worldTransform)
        assertEquals(3f, MutableVec3f().also { other.worldTransform.transform(it, 1f) }.z)

        root.localTransform.translation.z = 4f
        root.localTransform.markDirty()
        assertEquals(4f, position().z)

        repeat(100) {
            root.localTransform.translate(1f, 0f, 0f)
            root.worldTransform
        }
        assertEquals(101f, position().x)
        assertEquals(2f, position().y)
        assertEquals(4f, position().z)
    }

    @Test
    fun `components enforce owner restrictions and unique IDs`() {
        val scene = scene()
        val node = scene.create("root")
        val sound = TestComponent("first")
        val id = node.attach(sound)
        val second = TestComponent("second")
        node.attach(second)
        assertEquals(listOf(sound, second), node.componentsOfType<TestComponent>())
        node.setComponent(id, TestComponent("updated"))
        assertEquals("updated", (node.components[id] as TestComponent).value)
        assertFailsWith<IllegalArgumentException> { node.attach(TestComponent("duplicate"), id) }

        val rootOnly = RootComponent()
        assertFailsWith<IllegalArgumentException> { node.attach(rootOnly) }
        val rootId = scene.attach(rootOnly)
        assertSame(rootOnly, scene.components[rootId])
        assertTrue(scene.detach(rootId))
    }

    @Test
    fun `disabling branch preserves own states and invokes ordered lifecycle exactly once`() {
        val events = mutableListOf<String>()
        fun component(value: String) = TestComponent(
            value = value,
            onAwakeHook = { events += "attach $value" },
            onEnableHook = { events += "activate $value" },
            onDisableHook = { events += "suspend $value" },
            onDestroyHook = { events += "remove $value" },
        )
        val scene = scene()
        val root = scene.create("root")
        val child = root.create("child")
        root.attach(component("root"))
        val childId = child.attach(component("child"))
        events.clear()

        root.enabled = false
        assertEquals(listOf("suspend child", "suspend root"), events)
        assertTrue(child.enabled)
        assertFalse(child.isActive)
        child.setComponentEnabled(childId, false)
        root.enabled = true
        assertEquals(listOf("suspend child", "suspend root", "activate root"), events)
        assertFalse(child.componentEnabled(childId))
        child.setComponentEnabled(childId, true)
        assertTrue(child.componentEnabled(childId))

        scene.close()
        scene.close()
        root.remove()
        assertTrue(root.components.isEmpty())
        assertEquals(1, events.count { it == "remove root" })
        assertEquals(1, events.count { it == "remove child" })
        assertFailsWith<IllegalStateException> { child.setComponent(childId, component("late")) }
    }

    @Test
    fun `lifecycle callbacks see updated activity throughout the branch`() {
        val root = scene().create("root")
        val first = root.create("first")
        val second = root.create("second")
        val observations = mutableListOf<List<Boolean>>()
        fun component() = TestComponent(
            value = "observe",
            onEnableHook = { observations += listOf(root.isActive, first.isActive, second.isActive) },
            onDisableHook = { observations += listOf(root.isActive, first.isActive, second.isActive) },
        )
        root.attach(component())
        first.attach(component())
        second.attach(component())
        observations.clear()

        root.enabled = false
        assertEquals(List(3) { listOf(false, false, false) }, observations)
        observations.clear()
        root.enabled = true
        assertEquals(List(3) { listOf(true, true, true) }, observations)
    }

    @Test
    fun `cleanup continues after callback failures and cannot be reentered`() {
        val events = mutableListOf<String>()
        fun component(value: String) = TestComponent(
            value = value,
            onDestroyHook = {
                events += value
                if (value == "bad") {
                    assertFailsWith<IllegalStateException> { owner.scene.create("reentrant") }
                    error("cleanup failed")
                }
            },
        )
        val scene = scene()
        val root = scene.create("root")
        root.attach(component("good"))
        root.attach(component("bad"))
        assertFailsWith<IllegalStateException> { scene.close() }
        assertEquals(listOf("bad", "good"), events)
        assertTrue(scene.isClosed)
        assertTrue(root.isRemoved)
        assertTrue(root.components.isEmpty())
        scene.close()
    }

    @Test
    fun `failed activation rolls back addition and leaves its owner usable`() {
        var removed = 0
        val failed = TestComponent(
            value = "bad",
            onEnableHook = { error("failed") },
            onDestroyHook = { removed++ },
        )
        val node = scene().create("root")
        assertFailsWith<IllegalStateException> { node.attach(failed) }
        assertTrue(node.components.isEmpty())
        assertEquals(1, removed)
        node.create("still usable")
    }

    @Test
    fun `activation failure disables component cleans partial runtime and allows retry`() {
        val events = mutableListOf<String>()
        var fail = false
        val component = TestComponent(
            value = "data",
            onEnableHook = {
                events += "activate"
                if (fail) error("failed")
            },
            onDisableHook = { events += "suspend" },
        )
        val root = scene().create("root")
        val id = root.attach(component)
        root.enabled = false
        fail = true
        assertFailsWith<IllegalStateException> { root.enabled = true }
        assertFalse(root.componentEnabled(id))
        fail = false
        root.setComponentEnabled(id, true)
        assertTrue(root.componentEnabled(id))
        assertEquals(listOf("activate", "suspend", "activate", "suspend", "activate"), events)
    }

    @Test
    fun `failed data change keeps updated data and suspends the component`() {
        var suspensions = 0
        val component = TestComponent(
            value = "old",
            onChangedHook = { error("failed") },
            onDisableHook = { suspensions++ },
        )
        val owner = scene().create("root")
        val id = owner.attach(component)
        assertFailsWith<IllegalStateException> { owner.setComponent(id, TestComponent("new")) }
        assertEquals("new", (owner.components[id] as TestComponent).value)
        assertFalse(owner.componentEnabled(id))
        assertEquals(1, suspensions)
    }

    @Test
    fun `runtime annotation promotes base components to sided subclasses on valid owners`() {
        Scene(object : SceneContext { override val side = LogicalSide.SERVER }).use { scene ->
            val obj = scene.create("obj")

            assertFailsWith<IllegalArgumentException> { scene.attach(ObjectOnlySpec("on-scene")) }

            val objOnlyId = obj.attach(ObjectOnlySpec("on-obj"))
            assertTrue(obj.component(objOnlyId) is ObjectOnlyRuntime)

            val sceneOwnerId = scene.attach(OwnerSpec("scene-owner"))
            assertTrue(scene.component(sceneOwnerId) is OwnerRuntime)

            val objOwnerId = obj.attach(OwnerSpec("obj-owner"))
            assertTrue(obj.component(objOwnerId) is OwnerRuntime)
        }
    }

    @Test
    fun `scene extensions close AutoCloseable values when the scene closes`() {
        var closedCount = 0
        class CloseableExt : AutoCloseable {
            override fun close() {
                closedCount++
            }
        }
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val ext = scene.extension { CloseableExt() }
            assertEquals(ext, scene.extensionOrNull<CloseableExt>())
            assertEquals(0, closedCount)
        }
        assertEquals(1, closedCount)
    }
}
