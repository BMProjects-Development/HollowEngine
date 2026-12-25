package ru.hollowhorizon.hollowengine.common.scene

import net.minecraft.nbt.NbtIo
import net.minecraft.nbt.TagParser
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.models.internal.animator.PoseTarget
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.models.ModelNodeSource
import ru.hollowhorizon.hollowengine.common.models.setModelSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ScenePrefabTest {
    @AllowMultiple
    @SchemaType
    private class Label(var text: String = "") : Component()

    private fun assertLabel(expected: String, actual: Any?) {
        assertEquals(expected, (actual as? Label)?.text)
    }

    @SchemaType
    private class Behavior(var text: String = "") : Component() {
        private val context: Context get() = owner.scene.context as Context

        override fun onAwake() {
            check(!context.rejectBehavior) { "Rejected behavior" }
            context.events.add("attach")
        }

        override fun onEnable() {
            context.events.add("activate")
        }

        override fun onDisable() {
            context.events.add("suspend")
        }

        override fun onChanged(paths: Set<SchemaPath>) {
            context.events.add(text)
        }

        override fun onDestroy() {
            context.events.add("remove")
        }
    }

    private class Context(val rejectBehavior: Boolean = false) : SceneContext {
        override val side = LogicalSide.SERVER
        val events = ArrayList<String>()
    }

    companion object {
        private val types = listOf(
            "test:prefab_label".rl to Label::class,
            "test:prefab_behavior".rl to Behavior::class,
        )

        @BeforeAll
        @JvmStatic
        fun register() {
            types.forEach { (id, type) -> ComponentRegistry.register(id, type) }
        }

        @AfterAll
        @JvmStatic
        fun unregister() {
            types.forEach { (id, _) -> ComponentRegistry.unregister(id) }
        }
    }

    @Test
    fun `a saved prefab merges by binding id and preserves behavior on a bone`() {
        Scene(Context()).use { source ->
            val original = source.create("template")
            val first = original.attach(Label("first"))
            val second = original.attach(Label("second"))
            val behavior = original.attach(Behavior("initial"))
            val marker = original.create("marker").also { it.localTransform.set(TrsTransformF().translate(2f, 0f, 0f)) }

            val initial = roundTrip(original)
            original.setComponent(first, Label("edited"))
            original.setComponent(behavior, Behavior("changed"))
            val edited = roundTrip(original)

            val context = Context()
            Scene(context).use { scene ->
                val owner = scene.create("owner")
                val target = owner.importChild("bone").also { it.localTransform.translate(7f, 0f, 0f) }
                val other = target.attach(Label("keep"))
                initial.applyTo(target)
                val appliedMarker = target.children.single()
                assertNotSame(marker, appliedMarker)
                assertEquals(9f, appliedMarker.worldTransform.getTranslation().x)

                edited.applyTo(target)
                assertSame(appliedMarker, target.children.single())
                assertLabel("edited", target.component(first))
                assertLabel("second", target.component(second))
                assertLabel("keep", target.component(other))
                assertEquals("changed", (target.component(behavior) as Behavior).text)
                target.enabled = false
                target.enabled = true
                target.detach(behavior)
                assertEquals(listOf("attach", "activate", "changed", "suspend", "activate", "suspend", "remove"), context.events)

                val empty = scene.create("empty")
                initial.applyTo(empty)
                assertLabel("first", empty.component(first))
                assertNotSame(appliedMarker, empty.children.single())
            }
        }
    }

    @Test
    fun `applying a prefab updates the named imported node without changing model rest data`() {
        Scene(Context()).use { scene ->
            val template = scene.create("template")
            template.importChild("leftHand")
            val authored = template.importChild("hand")
            authored.localTransform.set(TrsTransformF().translate(3f, 0f, 0f))
            val label = authored.attach(Label("held object"))
            val prefab = roundTrip(template)

            val target = scene.create("target")
            val first = target.importChild("leftHand")
            val second = target.importChild("hand")
            val asset = object : ModelNodeSource {
                override val index = 0
                override val name = "hand"
                override val path = "hand"
                override val hasMesh = false
                override val skinJoints = emptyList<Int>()
                override val restTransform = TrsTransformF()
            }
            second.setModelSource(asset)
            prefab.applyTo(target)

            assertTrue(first.components.isEmpty())
            assertLabel("held object", second.component(label))
            assertEquals(3f, second.localTransform.translation.x)
            val poses = PoseTarget(mapOf(0 to second), emptyMap())
            second.localTransform.translate(2f, 0f, 0f)
            poses.resetPose()
            assertEquals(3f, second.localTransform.translation.x)
            assertEquals(0f, asset.restTransform.translation.x)

            val reset = SceneEdit.Pose(second.address, second.editPoseData(), null)
            assertTrue(reset.applyTo(target))
            second.localTransform.translate(2f, 0f, 0f)
            poses.resetPose()
            assertEquals(0f, second.localTransform.translation.x)
            assertEquals(0f, asset.restTransform.translation.x)

            val incomplete = scene.create("incomplete")
            incomplete.importChild("leftHand")
            assertFailsWith<IllegalArgumentException> { prefab.applyTo(incomplete) }
            assertTrue(incomplete.children.single().components.isEmpty())
        }
    }

    @Test
    fun `prefab application removes partial additions on a lifecycle failure`() {
        Scene(Context()).use { source ->
            val root = source.create("template")
            root.attach(Behavior("test"))
            root.create("child")
            val prefab = roundTrip(root)

            Scene(Context(rejectBehavior = true)).use { scene ->
                val target = scene.create("target")
                val unaffected = target.attach(Label("keep"), enabled = false)
                assertFailsWith<IllegalStateException> { prefab.applyTo(target) }
                assertTrue(target.children.isEmpty())
                assertEquals(setOf(unaffected), target.components.keys)
                assertLabel("keep", target.component(unaffected))
                assertFalse(target.componentEnabled(unaffected))
            }
        }
    }

    @Test
    fun `prefab writes UTF-8 SNBT and reads both SNBT and legacy binary NBT`() {
        Scene(Context()).use { source ->
            val template = source.create("template")
            val label = "Café ☕"
            val binding = template.attach(Label(label))
            template.create("child")
            val prefab = ScenePrefab.capture(template)

            val snbtBytes = prefab.snbt()
            assertFalse(ScenePrefab.isBinaryNbt(snbtBytes))
            val written = TagParser.parseTag(snbtBytes.decodeToString(throwOnInvalidSequence = true))
            assertTrue(written.contains("ops"))
            assertFalse(written.contains("base"))
            assertFalse(written.contains("mounts"))

            val tag = NBTFormat.serialize(ScenePrefab.serializer(), prefab)
            val binaryBytes = ByteArrayOutputStream().also { out ->
                DataOutputStream(out).use { NbtIo.writeUnnamedTag(tag, it) }
            }.toByteArray()
            assertTrue(ScenePrefab.isBinaryNbt(binaryBytes))

            Scene(Context()).use { targetScene ->
                for ((name, bytes) in listOf("snbt" to snbtBytes, "binary" to binaryBytes)) {
                    val node = targetScene.create(name)
                    val decoded = ScenePrefab.read(bytes.inputStream())
                    assertNull(decoded.base)
                    decoded.applyTo(node)
                    assertLabel(label, node.component(binding))
                    assertEquals(listOf("child"), node.children.map { it.name })
                }
            }
        }
    }

    @Test
    fun `an empty prefab round trips but unsupported data is rejected`() {
        val empty = ScenePrefab.empty().snbt()
        assertEquals(ScenePrefab.empty(), ScenePrefab.read(empty.inputStream()))
        assertFailsWith<IllegalArgumentException> { ScenePrefab.read("{contents:{}}".byteInputStream()) }
    }

    private fun ScenePrefab.snbt() = ByteArrayOutputStream().also(::write).toByteArray()

    private fun roundTrip(owner: SceneObject) = ScenePrefab.read(ScenePrefab.capture(owner).snbt().inputStream())
}
