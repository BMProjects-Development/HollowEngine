package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.CompoundTag
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.animation.AnimationAsset
import ru.hollowhorizon.hollowengine.common.animation.AnimationAttachment
import ru.hollowhorizon.hollowengine.common.animation.AnimationMoment
import ru.hollowhorizon.hollowengine.common.animation.AnimationScenePlayer
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.*

class ComponentRulesTest {
    @SchemaType
    @RequiresExtension(ComponentOwner::class)
    private class Power : Component()

    @SchemaType
    private class Signal : Component()

    @SchemaType
    @RequiresExtension(ComponentOwner::class)
    @RequiresComponent(Power::class)
    private class Light : Component()

    @SchemaType
    @ExcludesComponent(Power::class, Signal::class)
    private class Isolated : Component()

    @RequiresComponent(Power::class, search = ComponentSearch.PARENT)
    private class Direct : Component()

    @RequiresComponent(Power::class, Signal::class, search = ComponentSearch.ANCESTORS)
    @RequiresComponent(Light::class, Isolated::class, match = ComponentMatch.ANY)
    private class Receiver : Component()

    @RequiresComponent(Power::class, search = ComponentSearch.SELF_AND_ANCESTORS)
    private class Consumer : Component()

    @RequiresComponent(Light::class, search = ComponentSearch.ANCESTORS)
    private class Sensor : Component()

    @RequiresComponent(Power::class, Signal::class)
    private class Circuit : Component()

    private interface Part

    @AllowsChildren(Part::class)
    private class Group : Component()

    @AllowsChildren
    private open class End : Component(), Part

    private class ExtensionPart : End()

    private class Service

    @RequiresExtension(Service::class)
    private class Client : Component()

    @ExcludesComponent(Power::class, Signal::class, search = ComponentSearch.ANCESTORS, match = ComponentMatch.ALL)
    private class Shield : Component()

    companion object {
        @BeforeAll
        @JvmStatic
        fun register() {
            ComponentRegistry.register("test:power".rl, Power::class, synced = true)
            ComponentRegistry.register("test:signal".rl, Signal::class, synced = true)
            ComponentRegistry.register("test:light".rl, Light::class, synced = true)
            ComponentRegistry.register("test:isolated".rl, Isolated::class, synced = true)
        }

        @AfterAll
        @JvmStatic
        fun unregister() {
            for (name in listOf("light", "power", "signal", "isolated")) ComponentRegistry.unregister("test:$name".rl)
        }
    }

    @Test
    fun `a disabled provider suspends a chain of local and ancestor requirements`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val power = root.attach(Power())
            root.attach(Light())
            val sensor = Sensor()
            root.create("child").attachLocal(sensor)
            assertTrue(sensor.isActive)
            root.setComponentEnabled(power, false)
            assertFalse(sensor.isActive)
            root.setComponentEnabled(power, true)
            assertTrue(sensor.isActive)
        }
    }

    @Test
    fun `multiple missing prerequisites can be restored in separate edits`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val circuit = Circuit()
            scene.loadComponents { root.attachLocal(circuit) }
            assertFalse(circuit.isActive)
            root.attach(Power())
            assertFalse(circuit.isActive)
            val signal = root.attach(Signal())
            assertTrue(circuit.isActive)
            assertFalse(root.detach(signal))
        }
    }

    @Test
    fun `child policies accept interface implementations and inherited leaves, including through groups`() {
        Scene(SceneContext.SERVER).use { scene ->
            val parent = scene.create("root")
            val group = parent.attachLocal(Group())
            val node = parent.create("empty").create("leaf")
            assertFalse(node.canOfferInEditor(assertNotNull(ComponentRegistry.ofOrNull(Power::class))))
            assertFailsWith<IllegalArgumentException> { node.attach(Power()) }
            node.attachLocal(ExtensionPart())
            assertFailsWith<IllegalArgumentException> { node.importChild("unexpected") }
            val loaded = Power()
            scene.loadComponents { node.attach(loaded) }
            assertFalse(loaded.isActive)
            assertTrue(parent.detach(group))
            assertTrue(loaded.isActive)
        }
    }

    @Test
    fun `branch transfers and new child previews use extensions of the destination scene`() {
        Scene(SceneContext.SERVER_ENFORCED).use { source ->
            Scene(SceneContext.SERVER_ENFORCED).use { target ->
                source.setExtension(Service())
                val branch = source.create("root").create("branch")
                branch.create("nested").attachLocal(Client())
                val parent = target.create("target")
                assertFalse(ComponentPath.of(parent).canCreateChild(Client::class.java))
                assertNotNull(ComponentHierarchy.placementProblem(branch, parent))
                target.setExtension(Service())
                assertTrue(ComponentPath.of(parent).canCreateChild(Client::class.java))
                assertNull(ComponentHierarchy.placementProblem(branch, parent))
            }
        }
    }

    @Test
    fun `scene and its roots have independent owners and component sets`() {
        Scene(SceneContext.SERVER_ENFORCED).use { scene ->
            val a = scene.create("a")
            val b = scene.create("b")
            assertSame(scene, scene.extensionOrNull<ComponentOwner>())
            assertSame(scene, scene.extension<Scene> { error("The scene already owns this extension") })
            assertFailsWith<IllegalArgumentException> { scene.setExtension(a) }
            assertFailsWith<IllegalArgumentException> { scene.setExtension(ComponentOwner::class, a) }
            assertSame(a, a.extensionOrNull<ComponentOwner>())
            assertSame(b, b.extensionOrNull<SceneObject>())
            assertNull(a.extensionOrNull<Scene>())
            assertNull(scene.extensionOrNull<SceneObject>())
            assertFalse(scene.accepts(Light()))
            val id = scene.attach(Power())
            scene.attach(Light())
            assertFalse(scene.detach(id))
            assertFalse(a.accepts(Light()))
            a.attach(Power())
            assertTrue(a.accepts(Light()))
            assertFalse(b.accepts(Light()))
        }
    }

    @Test
    fun `local exclusion is symmetric for the menu direct calls and network edits`() {
        Scene(SceneContext.SERVER).use { scene ->
            val a = scene.create("a")
            val b = scene.create("b")
            a.attach(Isolated(), enabled = false)
            b.attach(Signal())
            assertFalse(a.canOfferInEditor(ComponentRegistry.ofOrNull(Power::class)!!))
            assertFalse(b.canOfferInEditor(ComponentRegistry.ofOrNull(Isolated::class)!!))
            assertFailsWith<IllegalArgumentException> { a.attachLocal(Power()) }
            assertFailsWith<IllegalArgumentException> { b.attach(Isolated()) }
            val data = assertNotNull(SceneComponentData.encode(Power(), true, syncOnly = true))
            assertFalse(SceneEdit.Component(a.address, UUID.randomUUID(), null, data).applyTo(a, true))
            assertNull(a.componentOfType<Power>())
        }
    }

    @Test
    fun `parent and ancestor queries check the prospective path including moves and changes above a dependency`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val middle = root.create("middle")
            val leaf = middle.create("leaf")
            val power = root.attach(Power())
            middle.attachLocal(Direct())
            assertFailsWith<IllegalArgumentException> { leaf.attachLocal(Direct()) }
            leaf.attach(Isolated())
            assertFailsWith<IllegalArgumentException> { leaf.attachLocal(Receiver()) }
            val signal = middle.attach(Signal())
            val receiver = Receiver()
            leaf.attachLocal(receiver)
            assertTrue(receiver.isActive)
            assertFalse(root.detach(power))
            assertFalse(middle.detach(signal))
            middle.setComponentEnabled(signal, false)
            assertFalse(receiver.isActive)
            middle.setComponentEnabled(signal, true)
            assertTrue(receiver.isActive)
            assertFailsWith<IllegalArgumentException> { leaf.reparent(root) }
            assertSame(middle, leaf.parent)
            val alternative = root.create("alternative")
            alternative.attach(Signal())
            leaf.reparent(alternative)
            assertTrue(middle.detach(signal))
            assertTrue(receiver.isActive)
        }
    }

    @Test
    fun `ancestor exclusions check the entire combination in either order`() {
        Scene(SceneContext.SERVER_DATA).use { scene ->
            val root = scene.create("root")
            val child = root.create("child")
            root.attach(Power())
            child.attachLocal(Shield())
            assertFailsWith<IllegalArgumentException> { root.attach(Signal()) }
            val both = root.create("both")
            both.attach(Signal())
            assertFailsWith<IllegalArgumentException> { both.create("grandchild").attachLocal(Shield()) }
            assertFailsWith<IllegalArgumentException> { child.reparent(both) }
            assertSame(root, child.parent)
        }
    }

    @Test
    fun `self and ancestors can fall back to another provider`() {
        Scene(SceneContext.SERVER).use { scene ->
            val parent = scene.create("root")
            val child = parent.create("child")
            val local = child.attach(Power())
            child.attachLocal(Consumer())
            assertFalse(child.detach(local))
            val inherited = parent.attach(Power())
            assertTrue(child.detach(local))
            assertFalse(parent.detach(inherited))
        }
    }

    @Test
    fun `load preserves a missing dependency without activating it until repaired`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val light = UUID.randomUUID()
            val wire = assertNotNull(SceneComponentData.encode(Light(), true))
            SceneComponentData.apply(root, CompoundTag().apply { put(light.toString(), wire) }, syncOnly = false)
            val loaded = assertIs<Light>(root.component(light))
            assertFalse(loaded.isActive)
            assertTrue(ComponentHierarchy.diagnostics(root).single().message.contains("Power"))
            root.attach(Power())
            assertTrue(loaded.isActive)
            assertTrue(ComponentHierarchy.diagnostics(root).isEmpty())
        }
    }

    @Test
    fun `animation skips invalid temporary components without interrupting playback`() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val id = UUID.randomUUID()
            val attachment = AnimationAttachment(SceneAddress.self(), id, assertNotNull(SceneComponentData.encode(Light(), true)))
            val moment = AnimationMoment(AnimationAsset(attachments = listOf(attachment)), 0f, 1f)
            val player = AnimationScenePlayer()
            player.apply(root, null, listOf(moment))
            assertNull(root.component(id))
            root.attach(Power())
            player.apply(root, null, listOf(moment))
            assertIs<Light>(root.component(id))
            player.clear()
            assertNull(root.component(id))
            val existing = root.addComponent<Light>()
            player.apply(root, null, listOf(moment))
            assertNull(root.component(id))
            assertSame(existing, root.componentOfType<Light>())
        }
    }
}
