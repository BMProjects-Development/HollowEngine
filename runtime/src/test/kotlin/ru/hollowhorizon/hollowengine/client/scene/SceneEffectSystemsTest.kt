package ru.hollowhorizon.hollowengine.client.scene

import org.joml.Matrix4f
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.decals.DecalDraw
import ru.hollowhorizon.hollowengine.client.decals.decalsOrNull
import ru.hollowhorizon.hollowengine.client.models.internal.NodeDefinition
import ru.hollowhorizon.hollowengine.client.models.renderModel
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.sounds.*
import ru.hollowhorizon.hollowengine.client.vfx.ActiveSceneVfx
import ru.hollowhorizon.hollowengine.client.vfx.SceneVfx
import ru.hollowhorizon.hollowengine.client.vfx.vfx
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptor
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.ScenePrefab
import ru.hollowhorizon.hollowengine.common.sounds.Sound
import ru.hollowhorizon.hollowengine.common.sounds.SoundPlayback
import ru.hollowhorizon.hollowengine.common.sounds.SoundSource
import ru.hollowhorizon.hollowengine.common.utils.math.TrsTransformF
import ru.hollowhorizon.hollowengine.common.utils.rl
import ru.hollowhorizon.hollowengine.common.vfx.VfxComponent
import kotlin.test.*

class SceneEffectSystemsTest {
    @Test
    fun `decal rendering reads current data from a prefab on a plain node and an imported bone`() {
        val standalone = ClientSceneContext()
        Scene(standalone).use { scene ->
            val empty = scene.create("empty")
            val value = Decal(width = 2f)
            val id = empty.attach(value)
            val prefab = ScenePrefab.capture(empty)
            assertEquals(2f, collect(standalone, 0f).single().spec.width)

            renderModel(
                NodeDefinition(
                    0,
                    "hand",
                    mutableListOf(),
                    TrsTransformF().translate(3f, 0f, 0f)
                )
            ).use { model ->
                val bone = model.sceneRoot.children.single()
                val context = model.sceneRoot.scene.context as ClientSceneContext
                val defaultDecalId = bone.attach(Decal(texture = "hollowengine:textures/default_decal.png"))
                assertTrue(bone.components.values.any { it is Decal })
                prefab.applyTo(bone)
                bone.setComponent(id, value.copy(width = 4f))

                val first = collect(context, 0f).single { it.key == "hand/$id" }
                val second = collect(context, 5f).single { it.key == "hand/$id" }
                assertEquals(4f, first.spec.width)
                assertEquals(3f, first.placement.m30())
                assertEquals(8f, second.placement.m30())
                assertEquals(77, second.light)
                assertEquals("hand/$id", second.key)

                bone.setEnabled(false)
                assertTrue(collect(context, 0f).isEmpty())
                bone.setEnabled(true)
                bone.detach(id)
                assertEquals("hollowengine:textures/default_decal.png", collect(context, 0f).single().spec.texture)
                bone.detach(defaultDecalId)
                assertTrue(collect(context, 0f).isEmpty())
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
                node.setComponent(id, value.copy(playback = value.playback.copy(volume = 0.25f)))
                assertSame(system, context.sounds)
                assertTrue(system.hasActive)
                assertEquals(before + 1, ActiveSceneSounds.activeCount)
                node.setEnabled(false)
                assertFalse(system.hasActive)
                assertEquals(before, ActiveSceneSounds.activeCount)
                node.setEnabled(true)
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
        ClientSceneContext.registerSystem(VfxComponent::class, ::SceneVfx).use {
            val before = ActiveSceneVfx.activeCount
            val context = ClientSceneContext()
            Scene(context).use { scene ->
                val node = scene.create("vfx")
                assertEquals(before, ActiveSceneVfx.activeCount)
                val id = node.attach(VfxComponent())
                val system = checkNotNull(context.vfx)
                assertTrue(system.hasDraws)
                assertEquals(before + 1, ActiveSceneVfx.activeCount)
                node.setEnabled(false)
                assertFalse(system.hasDraws)
                assertEquals(before, ActiveSceneVfx.activeCount)
                node.setEnabled(true)
                assertTrue(system.hasDraws)
                assertEquals(before + 1, ActiveSceneVfx.activeCount)
                node.detach(id)
                assertFalse(system.hasDraws)
                assertEquals(before, ActiveSceneVfx.activeCount)
                node.attach(VfxComponent())
                assertEquals(before + 1, ActiveSceneVfx.activeCount)
            }
            assertEquals(before, ActiveSceneVfx.activeCount)
        }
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

    private fun collect(context: ClientSceneContext, offset: Float): List<DecalDraw> {
        val frame = RenderFrame(isPreview = true)
        val view = Matrix4f().translation(offset, 0f, 0f)
        context.collect(frame, view, 77)
        return frame.decalsOrNull()?.draws.orEmpty()
    }

    companion object {
        private val descriptors = listOf(
            ComponentDescriptor("test:scene_decal".rl, Decal::class, Decal.serializer()),
            ComponentDescriptor("test:audio_system".rl, Sound::class, Sound.serializer()),
            ComponentDescriptor("test:vfx_system".rl, VfxComponent::class, VfxComponent.serializer()),
        )

        @JvmStatic
        @BeforeAll
        fun register() = descriptors.forEach(ComponentDescriptorRegistry::register)

        @JvmStatic
        @AfterAll
        fun unregister() = descriptors.forEach { ComponentDescriptorRegistry.unregisterDescriptor(it.id) }
    }
}
