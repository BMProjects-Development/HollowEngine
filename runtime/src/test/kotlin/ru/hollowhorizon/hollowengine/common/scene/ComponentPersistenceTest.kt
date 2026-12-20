package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.SerialName
import net.minecraft.nbt.CompoundTag
import ru.hollowhorizon.hollowengine.api.Local
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.common.attachments.components.*
import ru.hollowhorizon.hollowengine.common.attachments.sync.SceneFieldSync
import ru.hollowhorizon.hollowengine.common.colliders.ColliderOverride
import ru.hollowhorizon.hollowengine.common.colliders.CollidersComponent
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.utils.rl
import java.util.UUID
import kotlin.test.*

class ComponentPersistenceTest {
    private val types = TestComponentTypes()

    @AfterTest
    fun tearDown() = types.close()

    @Test
    fun fieldlessMarkersRoundTripIndependentlyOfReplication() {
        types.register(HideVanillaEntityModelComponent::class)
        types.register(NoAi::class)
        val hidden = UUID.randomUUID()
        val frozen = UUID.randomUUID()
        val saved = Scene(SceneContext.SERVER).use { server ->
            val owner = server.create("entity")
            val queue = SceneFieldSync()
            server.onChanged.register { queue.record(it) }
            server.attach(NoAi(), frozen)
            owner.attach(HideVanillaEntityModelComponent(), hidden, enabled = false)
            val snapshot = assertNotNull(SceneWorldData.write(owner))
            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("entity")
                assertNotNull(queue.drain(owner)).applyTo(mirror)
                assertNull(mirror.component(frozen))
                assertIs<HideVanillaEntityModelComponent>(mirror.component(hidden))
                assertFalse(mirror.hasEnabledComponent<HideVanillaEntityModelComponent>())
                owner.setComponentEnabled(hidden, true)
                assertNotNull(queue.drain(owner)).applyTo(mirror)
                assertTrue(mirror.hasEnabledComponent<HideVanillaEntityModelComponent>())
                owner.detach(hidden)
                assertNotNull(queue.drain(owner)).applyTo(mirror)
                assertNull(mirror.component(hidden))
            }
            snapshot
        }
        Scene(SceneContext.SERVER).use { scene ->
            val restored = scene.create("entity")
            SceneWorldData.apply(restored, saved)
            assertIs<NoAi>(scene.component(frozen))
            assertNull(restored.component(frozen))
            assertIs<HideVanillaEntityModelComponent>(restored.component(hidden))
            assertFalse(restored.componentEnabled(hidden))
            assertEquals(saved, SceneWorldData.write(restored))
        }
    }

    @Test
    fun temporaryConstraintsAndDecalsReplicateWithoutEnteringWorldState() {
        types.register(ChildOf::class)
        types.register(Decal::class)
        Scene(SceneContext.SERVER).use { server ->
            val root = server.create("mug")
            val link = root.attach(ChildOf(target = SceneAddress.external(UUID.randomUUID())))
            val stamp = root.attach(Decal(width = 3f))
            val local = root.attachLocal(Decal())
            assertNull(SceneWorldData.write(root))
            Scene(SceneContext.CLIENT_DATA).use { client ->
                val mirror = client.create("mug")
                SceneFieldSync().baseline(root).applyTo(mirror)
                assertIs<ChildOf>(mirror.component(link))
                assertEquals(3f, assertIs<Decal>(mirror.component(stamp)).width)
                assertNull(mirror.component(local))
            }
        }
    }

    @Test
    fun savedAttachmentWithoutPersistenceDoesNotRecreateAnEmptyConstraint() {
        types.register(ChildOf::class)
        val id = UUID.randomUUID()
        val entry = CompoundTag().apply {
            putString("type", ChildOf.TYPE_ID)
            putBoolean("added", true)
        }
        val saved = CompoundTag().apply {
            put("state", CompoundTag().apply { put("#$id", entry) })
        }
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("mug")
            SceneWorldData.apply(root, saved)
            assertNull(root.component(id))
            assertNull(SceneWorldData.write(root))
        }
    }

    @Test
    fun prefabRestoresItsOwnDecalAndKeepsExplicitRemoval() {
        types.register(Decal::class)
        val prefabs = TestPrefabSource("stamps")
        val id = UUID.randomUUID()
        val asset = "stamps:door".rl
        prefabs.files[asset] = ScenePrefab.of(ops = listOf(
            PrefabOp.SetComponent(emptyList(), id, assertNotNull(SceneComponentData.encode(Decal(width = 2f), true))),
        ))
        ScenePrefabs.register(prefabs)
        try {
            Scene(SceneContext.SERVER).use { scene ->
                val root = scene.create("door")
                root.setSceneSource(SceneSource(asset.toString()))
                assertIs<Decal>(root.component(id)).width = 4f
                val restored = scene.create("copy")
                SceneWorldData.apply(restored, assertNotNull(SceneWorldData.write(root)))
                assertEquals(2f, assertIs<Decal>(restored.component(id)).width)
                root.detach(id)
                val without = scene.create("without")
                SceneWorldData.apply(without, assertNotNull(SceneWorldData.write(root)))
                assertNull(without.component(id))
            }
        } finally {
            ScenePrefabs.unregister(prefabs.namespace)
        }
    }

    @Test
    fun entityOverridesKeepTheirValuesInsteadOfReappearingWithDefaults() {
        types.register(PlayerSkinComponent::class)
        types.register(NameplateComponent::class)
        types.register(CollidersComponent::class)
        val overrides = mapOf("arm" to ColliderOverride(hit = false, force = 2f))
        val saved = Scene(SceneContext.SERVER).use { scene ->
            val owner = scene.create("player")
            owner.attach(PlayerSkinComponent("skin", "cape", "elytra", PlayerArms.SLIM))
            owner.attach(NameplateComponent(NameplateMode.SHOW_ON_HOVER))
            owner.attach(CollidersComponent(overrides))
            assertNotNull(SceneWorldData.write(owner))
        }
        Scene(SceneContext.SERVER).use { scene ->
            val owner = scene.create("player")
            SceneWorldData.apply(owner, saved)
            val skin = assertNotNull(owner.componentOfType<PlayerSkinComponent>())
            assertEquals(listOf("skin", "cape", "elytra"), listOf(skin.skin, skin.cape, skin.elytra))
            assertEquals(PlayerArms.SLIM, skin.arms)
            assertEquals(NameplateMode.SHOW_ON_HOVER, owner.componentOfType<NameplateComponent>()?.mode)
            assertEquals(overrides, owner.componentOfType<CollidersComponent>()?.overrides)
        }
    }

    @Registerable
    @SerialName("test:load_only")
    class LoadOnly : Component() {
        @Local var loaded = false
        override fun onLoad(tag: CompoundTag) { loaded = true }
    }

    @Test
    fun loadHookOptsIntoRestorationEvenWithAnEmptySection() {
        types.register(LoadOnly::class)
        Scene(SceneContext.SERVER).use { scene ->
            val root = scene.create("root")
            val id = root.attach(LoadOnly())
            val restored = scene.create("copy")
            SceneWorldData.apply(restored, assertNotNull(SceneWorldData.write(root)))
            assertTrue(assertIs<LoadOnly>(restored.component(id)).loaded)
        }
    }
}
