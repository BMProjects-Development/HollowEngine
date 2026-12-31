package ru.hollowhorizon.hollowengine.client.models.internal.rendering

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.models.internal.PbrMaterial
import ru.hollowhorizon.hollowengine.client.models.internal.Primitive
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat4f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import kotlin.test.*

class MaterialBatchTest {
    private val skin = PbrMaterial(name = "skin")
    private val armor = PbrMaterial(name = "armor")
    private val part = PartSubmissions(3)

    private fun update(vararg materials: PbrMaterial?, moved: Boolean = false, shift: Float = 0f) {
        part.update(moved, { materials[it] }, { MutableMat4f().apply { m03 = shift + it + 1 } })
    }

    @Test
    fun `culling a merged part checks its own slots without hiding them from the next view`() {
        val primitive = Primitive(positions = arrayOf(Vec3f.ZERO, Vec3f.X_AXIS, Vec3f.Y_AXIS), material = skin)
        val slots = List(3) { i -> StaticSlot(i, primitive, i, i, i * 3, 3, 0) }
        val geometry = StaticPart({ error("Culling must not upload geometry") }, skin, slots, 0, 9)
        update(skin, armor, armor)
        val frustum = ModelFrustum()
        val placement = Matrix4f().translation(3f, 0f, 0f)
        val body = part.groups.first()
        val suit = part.groups.last()
        frustum.set(Matrix4f(), Matrix4f().translation(-7.5f, 0f, 0f))
        assertFalse(frustum.anyVisible(geometry, body, placement))
        assertTrue(frustum.anyVisible(geometry, suit, placement))
        frustum.set(Matrix4f(), Matrix4f().translation(-3.5f, 0f, 0f))
        assertTrue(frustum.anyVisible(geometry, body, placement))
        assertFalse(frustum.anyVisible(geometry, suit, placement))
        update(skin, armor.copy(hasVertexOffset = true), null)
        assertTrue(frustum.anyVisible(geometry, part.groups.last(), placement))
    }

    @Test
    fun `animating a shared material reuses matrices and resolves each slot once`() {
        update(skin, skin, skin)
        val before = part.groups.single().matrices
        var reads = 0
        part.update(false, { reads++; armor }, { fail("Unchanged pose") })
        assertEquals(3, reads)
        assertSame(before, part.groups.single().matrices)
        assertSame(armor, part.groups.single().material)
    }

    @Test
    fun `regrouping and hiding slots clears stale transforms and preserves queued views`() {
        update(skin, armor, armor)
        val retained = part.groups.last()
        retained.readers++
        val snapshot = retained.matrices.copyOf()
        update(null, armor, skin)
        assertContentEquals(snapshot, retained.matrices)
        assertContentEquals(booleanArrayOf(false, true, true), retained.drawn)
        assertContentEquals(booleanArrayOf(false, true, false), part.groups.first().drawn)
        assertTrue(part.groups.first().matrices.take(16).all { it == 0f })
        assertEquals(2f, part.groups.first().matrices[28])
        assertEquals(3f, part.groups.last().matrices[44])
        update(skin, null, skin, moved = true, shift = 10f)
        val merged = part.groups.single()
        assertEquals(11f, merged.matrices[12])
        assertTrue(merged.matrices.slice(16 until 32).all { it == 0f })
        assertEquals(13f, merged.matrices[44])
        update(null, null, null)
        assertTrue(part.groups.isEmpty())
    }
}
