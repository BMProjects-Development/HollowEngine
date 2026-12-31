package ru.hollowhorizon.hollowengine.client.scene

import ru.hollowhorizon.hollowengine.common.textures.TextureSource
import ru.hollowhorizon.hollowengine.common.scene.ComponentRegistry
import ru.hollowhorizon.hollowengine.common.scene.edited
import org.joml.Matrix4f
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.decalsOrNull
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.renderModel
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.collectDraws
import ru.hollowhorizon.hollowengine.client.sounds.*
import ru.hollowhorizon.hollowengine.client.vfx.ActiveSceneVfx
import ru.hollowhorizon.hollowengine.client.vfx.vfxEffects
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.MaterialSpec
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.scene.addComponent
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxBeamSpec
import kotlin.test.*

class SceneEffectSystemsTest {
    @Test
    fun `decal rendering reads current data from a prefab on a plain node and an imported bone`() {
        val standalone = ClientSceneContext()
        Scene(standalone).use { scene ->
            val empty = scene.create("empty")
            val decal = empty.addComponent<Decal> { width = 2f }
            val id = decal.componentId
            val prefab = ScenePrefab.capture(empty)
            assertEquals(2f, collect(scene, 0f).single().spec.width)

            renderModel(
                NodeDefinition(
                    0, "hand", mutableListOf(), TrsTransformF().translate(3f, 0f, 0f)
                )
            ).use { model ->
                val bone = model.sceneRoot.children.single()
                val modelScene = model.sceneRoot.scene
                val base = TextureSource.Asset("hollowengine:textures/default_decal.png")
                val defaultDecalId = bone.addComponent<Decal> {
                    material = MaterialRef.Inline(MaterialSpec(textures = mapOf(MaterialSpec.ALBEDO to base)))
                }.componentId
                assertTrue(bone.components.values.any { it is Decal })
                prefab.applyTo(bone)
                (bone.component(id) as Decal).width = 4f

                val first = collect(modelScene, 0f).single { it.key == "hand/$id" }
                val second = collect(modelScene, 5f).single { it.key == "hand/$id" }
                assertEquals(4f, first.spec.width)
                assertEquals(3f, first.placement.m30())
                assertEquals(8f, second.placement.m30())
                assertEquals(77, second.light)
                assertEquals("hand/$id", second.key)

                bone.enabled = false
                assertTrue(collect(modelScene, 0f).isEmpty())
                bone.enabled = true
                bone.detach(id)
                assertEquals(base, collect(modelScene, 0f).single().spec.textureInputs().single())
                bone.detach(defaultDecalId)
                assertTrue(collect(modelScene, 0f).isEmpty())
            }
        }
    }

    @Test
    fun `sound data can change while the same scene system keeps the binding active`() {
        ClientSceneContext.registerSystem(Sound::class, ::SceneSounds).use {
            val before = ActiveSceneSounds.activeCount
            val context = ClientSceneContext()
            Scene(context).use { scene ->
                val node = scene.create("sound")
                val value = Sound()
                assertNull(context.sounds)
                assertEquals(before, ActiveSceneSounds.activeCount)
                val id = node.attach(value)
                val system = checkNotNull(context.sounds)
                assertTrue(system.hasActive)
                assertEquals(before + 1, ActiveSceneSounds.activeCount)
                node.setComponent(id, value.edited { playback = playback.copy(volume = 0.25f) })
                assertSame(system, context.sounds)
                assertTrue(system.hasActive)
                assertEquals(before + 1, ActiveSceneSounds.activeCount)
                node.enabled = false
                assertFalse(system.hasActive)
                assertEquals(before, ActiveSceneSounds.activeCount)
                node.enabled = true
                assertTrue(system.hasActive)
                assertEquals(before + 1, ActiveSceneSounds.activeCount)
                node.detach(id)
                assertFalse(system.hasActive)
                assertEquals(before, ActiveSceneSounds.activeCount)
            }
            assertEquals(before, ActiveSceneSounds.activeCount)
        }
    }

    @Test
    fun `vfx system registers itself while active and unregisters on suspend or close`() {
        val before = ActiveSceneVfx.activeCount
        val context = ClientSceneContext()
        Scene(context).use { scene ->
            val node = scene.create("vfx")
            assertEquals(before, ActiveSceneVfx.activeCount)
            val id = node.attach(VfxBeamSpec())
            val system = checkNotNull(scene.vfxEffects)
            assertTrue(system.hasDraws)
            assertEquals(before + 1, ActiveSceneVfx.activeCount)
            node.enabled = false
            assertFalse(system.hasDraws)
            assertEquals(before, ActiveSceneVfx.activeCount)
            node.enabled = true
            assertTrue(system.hasDraws)
            assertEquals(before + 1, ActiveSceneVfx.activeCount)
            node.detach(id)
            assertFalse(system.hasDraws)
            assertEquals(before, ActiveSceneVfx.activeCount)
            node.attach(VfxBeamSpec())
            assertEquals(before + 1, ActiveSceneVfx.activeCount)
        }
        assertEquals(before, ActiveSceneVfx.activeCount)
    }

    @Test
    fun `reconfiguring volume keeps the current playback position`() {
        val source = SoundSource.Event("minecraft:block.beacon.ambient".rl)
        val playback = SoundPlayback()
        val emitter = SoundEmitter { SoundEmitterState.Listener }
        ManagedSound("volume-test", source, playback, emitter, start = 4.5).use { sound ->
            val quiet = playback.copy(volume = 0.25f)
            assertTrue(sound.reconfigure(source, quiet, emitter))
            assertEquals(quiet, sound.settings)
            assertEquals(4.5, sound.position)
        }
    }

    private fun collect(scene: Scene, offset: Float): List<DecalDraw> {
        val frame = RenderFrame(isPreview = true)
        val view = Matrix4f().translation(offset, 0f, 0f)
        scene.collectDraws(frame, view, 77)
        return frame.decalsOrNull()?.draws.orEmpty()
    }

    companion object {
        private val types = listOf(
            "test:audio_system".rl to Sound::class,
            "test:vfx_system".rl to VfxBeamSpec::class,
        )

        @JvmStatic
        @BeforeAll
        fun register() {
            if (ComponentRegistry.ofOrNull(Decal::class) == null) {
                ComponentRegistry.registerAnnotated(Decal::class.java)
            }
            types.forEach { (id, type) -> ComponentRegistry.register(id, type) }
        }

        @JvmStatic
        @AfterAll
        fun unregister() = types.forEach { (id, _) -> ComponentRegistry.unregister(id) }
    }
}
