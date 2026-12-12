import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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
        ComponentDescriptorRegistry.unregisterDescriptor(basicId)
        ComponentDescriptorRegistry.unregisterDescriptor(looseId)
        ComponentDescriptorRegistry.unregisterDescriptor(repeatableId)
        ComponentDescriptorRegistry.unregisterDescriptor(scopeSceneId)
        ComponentDescriptorRegistry.unregisterDescriptor(hostCapId)
        registeredForTest.forEach(ComponentDescriptorRegistry::unregisterDescriptor)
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
            root.attach(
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
            root.attach(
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
            SceneTreeData.writeNode(root, syncOnly = false)
        }

        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("root")
            SceneTreeData.apply(root, tag, syncOnly = false)

            assertEquals(BasicComponent("keep"), root.componentOfType<BasicComponent>())
            assertEquals(LooseComponent("drop_root"), root.componentOfType<LooseComponent>())
            val look = root.componentOfType<LookAtTargetComponent>()
            val patrol = root.componentOfType<PatrolPathComponent>()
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
            assertEquals(BasicComponent("keep_child"), child.componentOfType<BasicComponent>())
        }
    }

    @Test
    fun `component rules enforce default uniqueness, AllowMultiple, RootOnly, RequiresCapability, and editor-only Requires`() {
        registerTestDescriptors()
        ensureRegistered(noAiId, NoAi::class, NoAi.serializer())
        ensureRegistered(meshId, Mesh::class, Mesh.serializer())
        ensureRegistered(extrusionId, MeshExtrusionSpec::class, MeshExtrusionSpec.serializer())

        val basicDescriptor = ComponentDescriptorRegistry.descriptorOrNull(basicId)!!
        val repeatableDescriptor = ComponentDescriptorRegistry.descriptorOrNull(repeatableId)!!
        val extrusionDescriptor = ComponentDescriptorRegistry.descriptorOrNull(extrusionId)!!
        val noAiDescriptor = ComponentDescriptorRegistry.descriptorOrNull(noAiId)!!

        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("root")
            val child = root.create("child")

            // @RequiresCapability(Scene::class)
            assertFalse(root.accepts(SceneOnlyComponent("nope")))
            assertTrue(scene.accepts(SceneOnlyComponent("ok")))

            // @RootOnly
            assertTrue(root.accepts(NoAi()))
            assertTrue(root.canOfferInEditor(noAiDescriptor))
            assertFalse(child.accepts(NoAi()))
            assertFalse(child.canOfferInEditor(noAiDescriptor))

            // Unique by default
            val id = root.setUniqueComponent(BasicComponent("first"))
            assertFalse(root.canOfferInEditor(basicDescriptor))
            assertThrows<IllegalArgumentException> { root.attach(BasicComponent("second")) }
            assertEquals(id, root.setUniqueComponent(BasicComponent("updated")))
            assertEquals(BasicComponent("updated"), root.componentOfType<BasicComponent>())

            // @AllowMultiple
            root.attach(RepeatableComponent("one"))
            root.attach(RepeatableComponent("two"))
            assertEquals(2, root.componentsOfType<RepeatableComponent>().size)
            assertTrue(root.canOfferInEditor(repeatableDescriptor))

            // Offline SceneContext does not enforce external capabilities (@RequiresCapability(CustomHostCapability::class))
            assertTrue(root.accepts(HostCapabilityComponent("offline")))

            // @Requires(Mesh::class) in editor vs arbitrary-order NBT deserialization
            assertFalse(child.canOfferInEditor(extrusionDescriptor))
            child.attach(Mesh())
            assertTrue(child.canOfferInEditor(extrusionDescriptor))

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

        val withoutCapability = object : SceneContext {
            override val side = ru.hollowhorizon.hollowengine.common.events.LogicalSide.SERVER
            override val enforcesCapabilities = true
        }
        Scene(withoutCapability).use { scene ->
            assertFalse(scene.create("root").accepts(HostCapabilityComponent("missing")))
        }

        val withCapability = object : SceneContext {
            override val side = ru.hollowhorizon.hollowengine.common.events.LogicalSide.SERVER
            override val enforcesCapabilities = true
            @Suppress("UNCHECKED_CAST")
            override fun <T : Any> capability(type: KClass<T>): T? =
                if (type == CustomHostCapability::class) CustomHostCapability as T else null
        }
        Scene(withCapability).use { scene ->
            assertTrue(scene.create("root").accepts(HostCapabilityComponent("present")))
        }
    }

    private fun registerTestDescriptors() {
        ensureRegistered(basicId, BasicComponent::class, BasicComponent.serializer())
        ensureRegistered(
            looseId,
            LooseComponent::class,
            LooseComponent.serializer(),
            persistencePolicy = ComponentPersistencePolicy.LOOSE_ON_DEATH,
        )
        ensureRegistered(repeatableId, RepeatableComponent::class, RepeatableComponent.serializer())
        ensureRegistered(scopeSceneId, SceneOnlyComponent::class, SceneOnlyComponent.serializer())
        ensureRegistered(hostCapId, HostCapabilityComponent::class, HostCapabilityComponent.serializer())
    }

    private fun ensureAiDescriptors() {
        ensureRegistered(lookAtId, LookAtTargetComponent::class, LookAtTargetComponent.serializer())
        ensureRegistered(patrolId, PatrolPathComponent::class, PatrolPathComponent.serializer())
    }

    private fun <T : Any> ensureRegistered(
        id: ResourceLocation,
        type: KClass<T>,
        serializer: kotlinx.serialization.KSerializer<T>,
        persistencePolicy: ComponentPersistencePolicy = ComponentPersistencePolicy.PERSIST,
    ) {
        if (ComponentDescriptorRegistry.descriptorOrNull(id) != null) return
        ComponentDescriptorRegistry.register(
            ComponentDescriptor(
                id = id,
                value = type,
                serializer = serializer,
                persistencePolicy = persistencePolicy,
            )
        )
        registeredForTest += id
    }
}

@Serializable
private data class BasicComponent(val value: String)

@Serializable
private data class LooseComponent(val value: String)

@AllowMultiple
@Serializable
private data class RepeatableComponent(val value: String)

@RequiresCapability(Scene::class)
@Serializable
private data class SceneOnlyComponent(val value: String)

private object CustomHostCapability

@RequiresCapability(CustomHostCapability::class)
@Serializable
private data class HostCapabilityComponent(val value: String)
