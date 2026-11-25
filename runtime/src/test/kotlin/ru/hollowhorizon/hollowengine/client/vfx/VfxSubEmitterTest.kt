package ru.hollowhorizon.hollowengine.client.vfx

import ru.hollowhorizon.hollowengine.api.extensions.ExtensionHandle
import ru.hollowhorizon.hollowengine.common.attachments.components.ComponentDescriptorRegistry
import ru.hollowhorizon.hollowengine.common.scene.Scene
import ru.hollowhorizon.hollowengine.common.scene.SceneContext
import ru.hollowhorizon.hollowengine.common.vfx.*
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class VfxSubEmitterTest {
    private val registeredHandles = ArrayList<ExtensionHandle>()

    @BeforeTest
    fun registerDescriptors() {
        val types = VfxNodeTypes.all.map { it.specClass.java } + listOf(VfxComponent::class.java)
        types.forEach { type ->
            if (ComponentDescriptorRegistry.descriptorOrNull(type.kotlin) == null) {
                registeredHandles += ComponentDescriptorRegistry.registerAnnotated(type)
            }
        }
    }

    @AfterTest
    fun unregisterDescriptors() {
        registeredHandles.forEach(ExtensionHandle::close)
        registeredHandles.clear()
    }

    private inline fun withSubEmitter(
        event: VfxParticleEvent,
        count: Float,
        rocketLifetime: Float = 0.1f,
        block: (VfxInstance) -> Unit,
    ) {
        Scene(SceneContext.CLIENT_DATA).use { scene ->
            val root = scene.create("effect")
            root.attach(VfxComponent(), id = VfxBranch.clockId)
            val rockets = root.create("rockets")
            rockets.localTransform.translate(2f, 0f, 0f)
            rockets.attach(
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.ZERO, burst = 4, duration = 5f, loop = false),
                    spawn = VfxSpawn(lifetime = VfxValue.Const(rocketLifetime), speed = VfxValue.ZERO),
                ),
                id = VfxBranch.settingsId,
            )
            val sparks = rockets.create("sparks")
            // A sub-emitter spawns where the particle is, not at its own place.
            sparks.localTransform.translate(0f, 5f, 0f)
            sparks.attach(
                VfxEmitterSpec(
                    emission = VfxEmission(rate = VfxValue.Const(100f), burst = 50),
                    spawn = VfxSpawn(lifetime = VfxValue.Const(5f), speed = VfxValue.ZERO),
                    subEmission = VfxSubEmission(event = event, count = VfxValue.Const(count)),
                ),
                id = VfxBranch.settingsId,
            )
            VfxInstance(root, "test").use(block)
        }
    }

    private fun VfxInstance.run(seconds: Float) {
        repeat((seconds * 60f).toInt()) { update(1f / 60f) }
    }

    @Test
    fun `every dying particle spawns its count where it died, and nothing else is emitted`() {
        withSubEmitter(VfxParticleEvent.DEATH, 3f) { instance ->
            instance.update(1f / 60f)
            val (rockets, sparks) = instance.emitters
            val rocketRandoms = rockets.particles.random.take(rockets.particles.count).toSet()
            instance.run(0.5f)

            assertEquals(0, rockets.particles.count)
            assertEquals(12, sparks.particles.count)
            for (slot in 0 until sparks.particles.count) {
                assertEquals(2f, sparks.particles.positionX[slot], 1e-4f)
                assertEquals(0f, sparks.particles.positionY[slot], 1e-4f)
            }
            val parents = sparks.particles.parentRandom.take(sparks.particles.count)
            assertEquals(rocketRandoms, parents.toSet())
            assertTrue(parents.groupingBy { it }.eachCount().values.all { it == 3 })
        }
    }

    @Test
    fun `a living particle spawns its count per second`() {
        withSubEmitter(VfxParticleEvent.ALIVE, 60f, rocketLifetime = 1f) { instance ->
            instance.run(0.5f)

            val sparks = instance.emitters[1].particles.count
            assertTrue(sparks in 116..124, "4 particles for half a second at 60 per second, got $sparks")
        }
    }
}
