package ru.hollowhorizon.hollowengine.client.sounds

import net.minecraft.world.phys.Vec3
import org.joml.Quaterniond
import kotlin.math.PI
import kotlin.test.Test
import kotlin.test.assertEquals

class CameraAudioTest {
    @Test
    fun `each camera uses its own distance orientation and gain`() {
        val source = Vec3(5.0, 0.0, 0.0)
        val mix = SpatialMix()
        mix.addLinear(ListeningPoint(Vec3.ZERO, Quaterniond(), 0.5f), source, 10f)
        mix.addLinear(ListeningPoint(Vec3(7.5, 0.0, 0.0), Quaterniond(), 1f), source, 10f)
        mix.addLinear(ListeningPoint(Vec3(50.0, 0.0, 0.0), Quaterniond(), 1f), source, 10f)
        assertEquals(1f, mix.gain)
        assertEquals(-0.5, mix.position.x, 0.00001)
        val turned = SpatialMix()
        turned.addLinear(ListeningPoint(Vec3.ZERO, Quaterniond().rotationY(PI / 2), 1f), source, 10f)
        assertEquals(-1.0, turned.position.z, 0.00001)
    }

    @Test
    fun `muting and crossfading listeners do not duplicate a source`() {
        val source = Vec3(0.0, 0.0, -1.0)
        val mix = SpatialMix()
        mix.add(ListeningPoint(Vec3.ZERO, Quaterniond(), 0f), source, 1f)
        assertEquals(0f, mix.gain)
        assertEquals(Vec3.ZERO, mix.position)
        mix.add(ListeningPoint(Vec3.ZERO, Quaterniond(), 0.25f), source, 1f, 1.4f)
        mix.add(ListeningPoint(Vec3.ZERO, Quaterniond(), 0.75f), source, 1f, 1f)
        assertEquals(1f, mix.gain)
        assertEquals(1.1f, mix.pitch, 0.0001f)
    }
}
