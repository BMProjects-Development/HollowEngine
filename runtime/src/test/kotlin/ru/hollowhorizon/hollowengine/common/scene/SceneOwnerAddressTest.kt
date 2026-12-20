package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import net.minecraft.nbt.CompoundTag
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.client.ui.ide.files.HollowIdePrefabDocument
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.common.animation.*
import ru.hollowhorizon.hollowengine.common.attachments.components.NoAi
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.io.File
import java.util.UUID
import kotlin.test.*

class SceneOwnerAddressTest {
    @Registerable
    @SerialName("test:scene_link")
    @RequiresExtension(ComponentOwner::class)
    class Link : Component() {
        @Syncable var target: SceneObject? by nodeRef()
        @Syncable var sibling: Link? by componentRef()
        @Syncable var amount: Float = 1f
        @Local var starts = 0
        @Local var serviceActive = false

        override fun onEnable() {
            starts++
            serviceActive = scene.componentOfType<Link>()?.isActive == true
        }
    }

    @Registerable
    @SerialName("test:address_boundary")
    class Boundary : Component(), LocalSceneScope

    private val types = TestComponentTypes()

    @BeforeTest
    fun setup() {
        types.register(Link::class)
        types.register(Boundary::class)
        types.register(NoAi::class)
        types.register(ChildOf::class)
    }

    @AfterTest
    fun cleanup() = types.close()

    @Test
    fun explicitOwnersAndSubtreesRemainDistinctAcrossRewrites() {
        Scene(SceneContext.SERVER).use { scene ->
            val first = scene.create("first")
            val second = scene.create("second")
            val id = UUID.randomUUID()
            val service = scene.addComponent<Link>(id)
            val root = second.addComponent<Link>(id)
            service.target = second
            service.sibling = root
            root.sibling = service
            assertSame(second, service.target)
            assertSame(root, service.sibling)
            assertSame(service, root.sibling)
            assertNull(scene.resolveOwner(SceneAddress.self()))
            assertSame(second, second.resolveOwner(SceneAddress.self()))
            assertNull(first.resolveAddress(SceneAddress.scene()))
            assertSame(scene, first.resolveOwner(SceneAddress.scene()))
            assertSame(service, second.componentAddressOf(service).resolve<Link>(second))
            assertSame(root, scene.componentAddressOf(root).resolve<Link>(scene))
            val encoded = NBTFormat.serialize(ComponentAddress.serializer(), second.componentAddressOf(service)) as CompoundTag
            SceneAddressRewriter.remapSelfAddresses(encoded, first.address)
            val ref = NBTFormat.deserialize(ComponentAddress.serializer(), encoded)
            assertSame(service, ref.resolve<Link>(second))
            second.remove()
            assertNull(service.target)
            assertNull(service.sibling)
            assertNull(root.sibling)
            assertSame(service, scene.component(id))
        }
    }

    @Test
    fun externalRolesResolveAgainstTheCurrentWorldAndRespectSpatialScopes() {
        val world = TestSceneWorld()
        Scene(world.context()).use { stage ->
            val host = stage.addComponent<Link>()
            Scene(world.context()).use { a ->
                val root = a.create("a")
                val id = world.register(root)
                val first = a.addComponent<Link>()
                host.setRefAddress("target", SceneAddress.external(id))
                host.setRefAddress("sibling", SceneAddress.scene(id))
                assertSame(root, host.target)
                assertSame(first, host.sibling)
                Scene(world.context()).use { b ->
                    val next = b.create("b")
                    world.register(next, id)
                    assertSame(next, host.target)
                    assertNull(host.sibling)
                    val second = b.addComponent<Link>()
                    assertSame(second, host.sibling)
                    next.attach(Boundary())
                    val inner = next.create("inner")
                    host.setRefAddress("target", SceneAddress.external(id, "inner"))
                    assertNull(host.target)
                    assertNull(inner.resolveOwner(SceneAddress.scene()))
                    world.unregister(id)
                    assertNull(host.sibling)
                }
            }
        }
    }

    @Test
    fun sameIdCanBeEditedRestoredAndReplicatedIndependently() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val link = scene.addComponent<Link>()
            val id = link.componentId
            val node = root.addComponent<Link>(id)
            val queue = SceneFieldSync()
            scene.onChanged.register { queue.record(it) }
            val before = scene.editComponentData(id, false)
            val after = SceneComponentData.encode(link.edited { amount = 5f }, true)
            val edit = SceneEdit.Component(SceneAddress.scene(), id, before, after)
            assertTrue(edit.applyTo(root))
            assertEquals(5f, link.amount)
            assertEquals(1f, node.amount)
            assertFalse(edit.applyTo(root.create("child")))
            assertFalse(edit.copy(target = SceneAddress.scene(UUID.randomUUID())).applyTo(root))
            assertTrue(edit.inverse().applyTo(root))
            assertEquals(1f, link.amount)
            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("root")
                assertNotNull(queue.drain(root)).applyTo(mirror)
                val replica = assertIs<Link>(client.component(id))
                link.amount = 7f
                val delta = assertNotNull(queue.drain(root))
                assertEquals(SceneAddress.scene(), delta.fields.single().target)
                delta.applyTo(mirror)
                assertEquals(7f, replica.amount)
                assertEquals(1f, assertIs<Link>(mirror.component(id)).amount)
                scene.detach(id)
                assertNotNull(queue.drain(root)).applyTo(mirror)
                assertNull(client.component(id))
                assertNotNull(mirror.component(id))
            }
        }
    }

    @Test
    fun legacyPlacementUpgradesOnceAndKeepsItsUuid() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("actor")
            val id = UUID.randomUUID()
            val legacy = PrefabOp.SetComponent(emptyList(), id, assertNotNull(SceneComponentData.encode(NoAi(), true)))
            ScenePrefab.of(ops = listOf(legacy)).applyTo(root)
            assertNull(root.component(id))
            val component = assertIs<NoAi>(scene.component(id))
            assertSame(component, ComponentAddress(SceneAddress.self(), id).resolve<NoAi>(root))
            assertEquals(listOf(scene), scene.activeBindings(NoAi::class).map { it.owner })
            assertFalse(root.accepts(NoAi()))
            val state = assertNotNull(SceneWorldData.write(root)).getCompound("state")
            val key = state.allKeys.single()
            val old = CompoundTag().apply { put("state", CompoundTag().apply { put("#$id", state.getCompound(key)) }) }
            Scene(SceneContext.SERVER).use { restored ->
                SceneWorldData.apply(restored.create("other"), old)
                assertIs<NoAi>(restored.component(id))
            }
        }
    }

    @Test
    fun editorUndoAndReloadPreserveBothOwnersAndExplicitNodeBindings() {
        val id = UUID.randomUUID()
        val bytes = HollowIdePrefabDocument(byteArrayOf()).use { document ->
            val root = document.root
            val node = assertNotNull(SceneComponentData.encode(Link(), true))
            val scene = assertNotNull(SceneComponentData.encode(Link().apply { target = root }, true))
            assertTrue(document.edit(SceneEdit.Component(root.address, id, null, node)))
            assertTrue(document.edit(SceneEdit.Component(SceneAddress.scene(), id, null, scene)))
            assertTrue(document.history.undo())
            assertNotNull(root.component(id))
            assertNull(root.scene.component(id))
            assertTrue(document.history.redo())
            assertSame(root, assertIs<Link>(root.scene.component(id)).target)
            document.encode()
        }
        val prefab = ScenePrefab.read(bytes)
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("renamed")
            prefab.applyTo(root)
            val service = assertIs<Link>(scene.component(id))
            val node = assertIs<Link>(root.component(id))
            assertSame(root, service.target)
            assertTrue(node.serviceActive)
            assertEquals(1, node.starts)
            assertEquals(1, service.starts)
            assertEquals(setOf(scene, root), scene.activeBindings(Link::class).map { it.owner }.toSet())
            val snapshot = ScenePrefab.branch(root, ComponentProjection.TRANSFER, includeScene = true)
            PrefabOverrides.replace(root, snapshot, includeScene = true)
            assertSame(service, scene.component(id))
            assertEquals(1, service.starts)
        }
    }

    @Test
    fun worldVariantStoresIndependentEditsAndRestoresTheSceneFirst(@TempDir project: File) {
        val previous = ScenePrefabs.sandbox
        ScenePrefabs.reloadSandbox(SandboxPrefabSource(project, "owners"))
        try {
            val id = UUID.randomUUID()
            val saved = Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("actor")
                fun add(owner: ComponentOwner, amount: Float) {
                    val tag = assertNotNull(SceneComponentData.encode(Link().apply { this.amount = amount }, true))
                    val edit = SceneEdit.Component(owner.ownerAddress, id, null, tag)
                    assertTrue(SceneWorldVariant.edit(root, edit, true) { edit.applyTo(root, true) })
                }
                add(root, 2f)
                add(scene, 8f)
                assertNotNull(SceneWorldData.write(root))
            }
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("another")
                SceneWorldData.apply(root, saved)
                val node = assertIs<Link>(root.component(id))
                assertEquals(2f, node.amount)
                assertTrue(node.serviceActive)
                assertEquals(8f, assertIs<Link>(scene.component(id)).amount)
            }
        } finally {
            ScenePrefabs.reloadSandbox(previous)
        }
    }

    @Test
    fun mountedSceneDefaultsBelongOnlyToTheSupplyingBranch() {
        val provider = TestPrefabSource("owner_test")
        val key = "owner_test:actor".rl
        val id = UUID.randomUUID()
        val tag = assertNotNull(SceneComponentData.encode(Link(), true))
        provider.files[key] = ScenePrefab.of(ops = listOf(PrefabOp.SetComponent(emptyList(), id, tag, isScene = true)))
        ScenePrefabs.register(provider)
        try {
            Scene(SceneContext.SERVER).use { scene ->
                val branch = scene.create("actor")
                val other = scene.create("other")
                branch.setSceneSource(SceneSource(key.toString()))
                val service = assertIs<Link>(scene.component(id))
                other.remove()
                scene.reloadSources()
                assertSame(service, scene.component(id))
                assertEquals(1, service.starts)
                branch.remove()
                assertNull(scene.component(id))
                val next = scene.create("next")
                next.setSceneSource(SceneSource(key.toString()))
                next.unpackSceneSource()
                assertFalse(scene.hasDefaultComponent(id))
                next.remove()
                assertNotNull(scene.component(id))
            }
        } finally {
            ScenePrefabs.unregister(provider.namespace)
        }
    }

    @Test
    fun aSceneConstraintCannotStartSpanningTwoSpaces() {
        Scene(SceneContext.SERVER).use { scene ->
            val branch = scene.create("nested")
            val target = branch.create("target")
            scene.attach(ChildOf(target.address))
            assertFailsWith<IllegalArgumentException> { branch.attach(Boundary()) }
            assertSame(target, scene.componentOfType<ChildOf>()?.target)
        }
    }

    @Test
    fun externalSceneTracksUseTheBoundActorAndReleaseTheirClaim() {
        val id = UUID.randomUUID()
        Scene(SceneContext.SERVER).use { stage ->
            val root = stage.create("stage")
            Scene(SceneContext.SERVER).use { actor ->
                val model = actor.create("model")
                val service = actor.addComponent<Link>()
                val track = PropertyAnimationTrack(SceneAddress.scene(id), service.componentId, "amount",
                    listOf(TrackCurve(channel = 0, keys = listOf(CurveKey(0f, 9f)))))
                val asset = AnimationAsset(duration = 1f, properties = listOf(track))
                assertFailsWith<IllegalArgumentException> { SceneAnimationBinding.bind(root, asset, emptyMap()) }
                val cast = mapOf(SceneAddress.external(id) to model)
                SceneAnimationBinding.bind(root, asset, cast).use {
                    it.evaluate(0.5f)
                    assertEquals(9f, service.amount)
                    assertFailsWith<IllegalArgumentException> { SceneAnimationBinding.bind(root, asset, cast) }
                }
                assertEquals(1f, service.amount)
                SceneAnimationBinding.bind(root, asset, cast).close()
            }
        }
    }

    @Test
    fun animationOwnsOnlyItsSceneFieldAndTemporaryConstraint() {
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("actor")
            val hand = root.create("hand")
            val link = scene.addComponent<Link>()
            val node = root.addComponent<Link>(link.componentId)
            val constraint = UUID.randomUUID()
            val tag = assertNotNull(SceneComponentData.encode(ChildOf(SceneAddress.self("hand")), true))
            val track = PropertyAnimationTrack(SceneAddress.scene(), link.componentId, "amount",
                listOf(TrackCurve(channel = 0, keys = listOf(CurveKey(0f, 4f)))))
            val asset = AnimationAsset(duration = 1f, properties = listOf(track),
                attachments = listOf(AnimationAttachment(SceneAddress.scene(), constraint, tag)))
            SceneAnimationBinding.bind(root, asset, emptyMap()).use { binding ->
                binding.evaluate(0.5f)
                assertEquals(4f, link.amount)
                assertEquals(1f, node.amount)
                assertSame(hand, assertIs<ChildOf>(scene.component(constraint)).target)
                assertNull(root.component(constraint))
            }
            assertEquals(1f, link.amount)
            assertNull(scene.component(constraint))
            assertEquals(1, link.starts)
        }
    }
}
