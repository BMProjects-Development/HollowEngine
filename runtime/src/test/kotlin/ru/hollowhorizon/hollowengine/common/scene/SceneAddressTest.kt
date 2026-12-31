package ru.hollowhorizon.hollowengine.common.scene

import kotlinx.serialization.json.Json
import org.joml.Vector3d
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.client.ui.inspector.SceneAddressPicker
import ru.hollowhorizon.hollowengine.common.utils.math.*
import ru.hollowhorizon.hollowengine.common.utils.nbt.NBTFormat
import java.util.*
import kotlin.test.*

class SceneAddressTest {
    @Test
    fun `SceneAddress serializes entity UUID and null owner cleanly in NBT and JSON`() {
        val entityId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val cases = listOf(
            SceneAddress.self("Hand"),
            SceneAddress.external(entityId, "Arm", "Hand"),
        )

        for (address in cases) {
            val tag = NBTFormat.omittingDefaults.serialize(SceneAddress.serializer(), address)
            val fromNbt = NBTFormat.deserialize(SceneAddress.serializer(), tag)
            assertEquals(address, fromNbt)

            val json = Json.encodeToString(SceneAddress.serializer(), address)
            val fromJson = Json.decodeFromString(SceneAddress.serializer(), json)
            assertEquals(address, fromJson)
        }
        assertFalse(cases[0].isExternal)
        assertTrue(cases[1].isExternal)
    }

    @Test
    fun `SceneWorldSpace matrixFrom stays accurate at huge double coordinates`() {
        val spaceA = SceneWorldSpace(
            position = Vector3d(1_000_000.0, 64.0, -2_000_000.0),
            rotation = eulerRotationXyz(Vec3f(0f, 90f, 0f)),
            scale = Vec3f(2f, 2f, 2f),
        )
        val spaceB = SceneWorldSpace(
            position = Vector3d(1_000_004.0, 66.0, -1_999_998.0),
            rotation = eulerRotationXyz(Vec3f(0f, 90f, 0f)),
            scale = Vec3f(2f, 2f, 2f),
        )

        val m = spaceA.matrixFrom(spaceB)
        val originInA = m.transform(MutableVec3f(0f, 0f, 0f), 1f)
        assertEquals(-1f, originInA.x, 1e-4f)
        assertEquals(1f, originInA.y, 1e-4f)
        assertEquals(2f, originInA.z, 1e-4f)
    }

    @Test
    fun `picker labels distinguish resolved and missing owners`() {
        val world = TestSceneWorld()
        val id = UUID.fromString("12345678-1111-2222-3333-444455556666")
        Scene(world.context()).use { scene ->
            val hero = scene.create("hero")
            val address = SceneAddress.external(id, "RightHand")
            fun label() = SceneAddressPicker.formatDisplay(hero, address, "None", "self", "missing")
            Scene(world.context()).use { external ->
                val guard = external.create("guard")
                guard.create("RightHand")
                world.register(guard, id)
                assertEquals("[guard] guard / RightHand", label())
            }
            assertEquals("[12345678] RightHand (missing)", label())
        }
    }
}
