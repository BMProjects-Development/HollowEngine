import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import ru.hollowhorizon.hollowengine.api.LooseOnDeath
import ru.hollowhorizon.hollowengine.api.SchemaType
import ru.hollowhorizon.hollowengine.common.attachments.components.*
import ru.hollowhorizon.hollowengine.common.attachments.components.ai.*
import ru.hollowhorizon.hollowengine.common.models.*
import ru.hollowhorizon.hollowengine.common.scene.*
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.*
import kotlin.reflect.KClass
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EntitySerializationTests {
    private val basicId = "test:basic_component".rl
    private val looseId = "test:loose_component".rl
    private val repeatableId = "test:repeatable_component".rl
    private val scopeSceneId = "test:scope_scene_only".rl
    private val hostCapId = "test:host_capability_only".rl
    private val lookAtId = "hollowengine:look_at_target".rl
    private val patrolId = "hollowengine:patrol_path".rl
    private val noAiId = "hollowengine:no_ai".rl
    private val meshId = "hollowengine:mesh".rl
    private val extrusionId = MeshExtrusionSpec.TYPE_ID.rl
    private val registeredForTest = mutableSetOf<ResourceLocation>()

    @AfterEach
    fun cleanup() {
        ComponentRegistry.unregister(basicId)
        ComponentRegistry.unregister(looseId)
        ComponentRegistry.unregister(repeatableId)
        ComponentRegistry.unregister(scopeSceneId)
        ComponentRegistry.unregister(hostCapId)
        registeredForTest.forEach(ComponentRegistry::unregister)
        registeredForTest.clear()
    }

    @Test
    fun `scene roundtrip preserves components, AI components, and strips loose on death recursively`() {
        registerTestDescriptors()
        ensureAiDescriptors()
        val tag = Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("root")
            root.attach(BasicComponent("keep"))
            root.attach(LooseComponent("drop_root"))
            scene.attach(
                LookAtTargetComponent(
                    enabled = true,
                    targetMode = LookTargetMode.ENTITY,
                    targetEntity = EntityReference(
                        uuid = UUID.fromString("123e4567-e89b-12d3-a456-426614174000"),
                        level = "minecraft:overworld".rl,
                    ),
                    targetPosition = Vec3(1.0, 2.0, 3.0),
                    yawSpeed = 25f,
                    pitchSpeed = 15f,
                )
            )
            scene.attach(
                PatrolPathComponent(
                    enabled = true,
                    points = listOf(
                        PatrolPoint(Vec3(1.0, 64.0, 1.0), waitTicks = 10, lookAtNextPoint = true),
                        PatrolPoint(Vec3(4.0, 64.0, 4.0), waitTicks = 0, lookAtNextPoint = false),
                    ),
                    loop = true,
                    speed = 1.25f,
                    arrivalRadius = 1.0f,
                )
            )
            val child = root.create("child")
            child.attach(BasicComponent("keep_child"))
            child.attach(LooseComponent("drop_child"))
            ScenePrefab.branch(root, ComponentProjection.TRANSFER, includeScene = true)
        }

        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("root")
            PrefabOverrides.replace(root, tag, includeScene = true)

            assertEquals("keep", root.componentOfType<BasicComponent>()?.value)
            assertEquals("drop_root", root.componentOfType<LooseComponent>()?.value)
            assertNull(root.componentOfType<LookAtTargetComponent>())
            assertNull(root.componentOfType<PatrolPathComponent>())
            val look = scene.componentOfType<LookAtTargetComponent>()
            val patrol = scene.componentOfType<PatrolPathComponent>()
            assertNotNull(look)
            assertNotNull(patrol)
            assertEquals(LookTargetMode.ENTITY, look.targetMode)
            assertEquals(UUID.fromString("123e4567-e89b-12d3-a456-426614174000"), look.targetEntity.uuid)
            assertEquals(10, patrol.points.first().waitTicks)
            assertEquals(1.25f, patrol.speed)

            root.stripLooseOnDeath()

            assertNull(root.componentOfType<LooseComponent>())
            assertNotNull(root.componentOfType<BasicComponent>())
            val child = root.children.single()
            assertNull(child.componentOfType<LooseComponent>())
            assertEquals("keep_child", child.componentOfType<BasicComponent>()?.value)
        }
    }

    @Test
    fun `component rules enforce owner and dependency checks while loading unordered data`() {
        registerTestDescriptors()
        ensureRegistered(noAiId, NoAi::class)
        ensureRegistered(meshId, Mesh::class)
        if (ComponentRegistry.ofOrNull(MeshExtrusionSpec::class) == null) {
            ComponentRegistry.registerAnnotated(MeshExtrusionSpec::class.java)
            registeredForTest += extrusionId
        }

        val basicType = ComponentRegistry.ofOrNull(basicId)!!
        val repeatableType = ComponentRegistry.ofOrNull(repeatableId)!!
        val extrusionType = ComponentRegistry.ofOrNull(MeshExtrusionSpec::class)!!
        val noAiType = ComponentRegistry.ofOrNull(noAiId)!!

        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("root")
            val child = root.create("child")

            // @RequiresExtension(Scene::class)
            assertFalse(root.accepts(SceneOnlyComponent("nope")))
            assertTrue(scene.accepts(SceneOnlyComponent("ok")))

            assertTrue(scene.accepts(NoAi()))
            assertTrue(scene.canOfferInEditor(noAiType))
            assertFalse(root.accepts(NoAi()))
            assertFalse(root.canOfferInEditor(noAiType))
            assertFalse(child.accepts(NoAi()))
            assertFalse(child.canOfferInEditor(noAiType))

            // Unique by default
            val id = root.setUniqueComponent(BasicComponent("first"))
            assertFalse(root.canOfferInEditor(basicType))
            assertThrows<IllegalArgumentException> { root.attach(BasicComponent("second")) }
            assertEquals(id, root.setUniqueComponent(BasicComponent("updated")))
            assertEquals("updated", root.componentOfType<BasicComponent>()?.value)

            // @AllowMultiple
            root.attach(RepeatableComponent("one"))
            root.attach(RepeatableComponent("two"))
            assertEquals(2, root.componentsOfType<RepeatableComponent>().size)
            assertTrue(root.canOfferInEditor(repeatableType))

            // Offline SceneContext does not enforce external capabilities (@RequiresExtension(CustomHostCapability::class))
            assertTrue(root.accepts(HostCapabilityComponent("offline")))

            assertFalse(child.canOfferInEditor(extrusionType))
            assertThrows<IllegalArgumentException> { child.attach(MeshExtrusionSpec()) }
            val mesh = child.attach(Mesh())
            assertTrue(child.canOfferInEditor(extrusionType))
            val extrusion = child.attach(MeshExtrusionSpec())
            assertFalse(child.detach(mesh))
            assertTrue(child.detach(extrusion))
            assertTrue(child.detach(mesh))

            val extrusionFirstId = UUID.fromString("00000000-0000-0000-0000-000000000001")
            val meshSecondId = UUID.fromString("ffffffff-ffff-ffff-ffff-ffffffffffff")
            val unorderedNbt = CompoundTag().apply {
                put(extrusionFirstId.toString(), SceneComponentData.encode(MeshExtrusionSpec(), enabled = true)!!)
                put(meshSecondId.toString(), SceneComponentData.encode(Mesh(), enabled = true)!!)
            }
            val loadedNode = root.create("loaded")
            SceneComponentData.apply(loadedNode, unorderedNbt, syncOnly = false)
            assertNotNull(loadedNode.componentOfType<MeshExtrusionSpec>())
            assertNotNull(loadedNode.componentOfType<Mesh>())
        }

        Scene(SceneContext.SERVER_ENFORCED).use { scene ->
            assertFalse(scene.create("root").accepts(HostCapabilityComponent("missing")))
        }

        Scene(SceneContext.SERVER_ENFORCED).use { scene ->
            scene.setExtension(CustomHostCapability)
            assertTrue(scene.create("root").accepts(HostCapabilityComponent("present")))
        }
    }

    private fun registerTestDescriptors() {
        ensureRegistered(basicId, BasicComponent::class)
        ensureRegistered(looseId, LooseComponent::class, looseOnDeath = true)
        ensureRegistered(repeatableId, RepeatableComponent::class)
        ensureRegistered(scopeSceneId, SceneOnlyComponent::class)
        ensureRegistered(hostCapId, HostCapabilityComponent::class)
    }

    private fun ensureAiDescriptors() {
        ensureRegistered(lookAtId, LookAtTargetComponent::class)
        ensureRegistered(patrolId, PatrolPathComponent::class)
    }

    private fun <T : Component> ensureRegistered(
        id: ResourceLocation,
        type: KClass<T>,
        looseOnDeath: Boolean = false,
    ) {
        if (ComponentRegistry.ofOrNull(id) != null) return
        ComponentRegistry.register(id, type, looseOnDeath = looseOnDeath)
        registeredForTest += id
    }
}

@SchemaType
private class BasicComponent(var value: String = "") : Component()

@LooseOnDeath
@SchemaType
private class LooseComponent(var value: String = "") : Component()

@AllowMultiple
@SchemaType
private class RepeatableComponent(var value: String = "") : Component()

@RequiresExtension(Scene::class)
@SchemaType
private class SceneOnlyComponent(var value: String = "") : Component()

private object CustomHostCapability

@RequiresExtension(CustomHostCapability::class)
@SchemaType
private class HostCapabilityComponent(var value: String = "") : Component()
