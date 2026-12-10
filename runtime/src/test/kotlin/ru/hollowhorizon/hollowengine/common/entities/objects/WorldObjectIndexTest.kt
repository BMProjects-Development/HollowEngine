package ru.hollowhorizon.hollowengine.common.entities.objects

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.NbtIo
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.WorldObjectIndex
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.WorldObjectRecord
import java.nio.file.Files
import java.nio.file.Path
import java.util.*
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class WorldObjectIndexTest {
    @Test
    fun `adopt and flushSync durably persist migrated entity NBT without duplicating UUIDs`(@TempDir dir: Path) {
        val file = dir.resolve("world_objects.nbt")
        val uuid = UUID.randomUUID()
        val legacyRecord = WorldObjectRecord(
            uuid = uuid,
            name = "Tavern Mug",
            dimension = Level.OVERWORLD,
            position = Vec3(12.5, 64.0, -8.25),
            id = "tavern:mug",
        )
        val legacyFileTag = CompoundTag().apply {
            putInt("version", 1)
            put("objects", ListTag().apply { add(legacyRecord.save()) })
        }
        NbtIo.writeCompressed(legacyFileTag, file)

        val index = WorldObjectIndex(file)
        index.load()
        assertEquals(1, index.size)
        assertFalse(index.hasEntityNbt(uuid))

        val entityNbt = CompoundTag().apply {
            putString("CustomName", "Mug")
            put("SceneTree", CompoundTag().apply { putString("base", "hollowengine:prefabs/mug.prefab") })
        }
        val adopted = index.adopt(legacyRecord.copy(id = null), entityNbt)
        assertEquals("tavern:mug", adopted.id)
        assertTrue(index.requiresSyncFlush)
        assertTrue(index.flushSync())
        assertFalse(index.requiresSyncFlush)

        index.adopt(legacyRecord, entityNbt)
        assertFalse(index.requiresSyncFlush)

        val reloaded = WorldObjectIndex(file)
        reloaded.load()
        assertEquals(1, reloaded.size)
        assertEquals(adopted, reloaded[uuid])
        assertEquals(adopted, reloaded["tavern:mug"])
        assertEquals(entityNbt, reloaded.entityNbt(uuid))
    }

    @Test
    fun `failed flushSync keeps requiresSyncFlush until a retry succeeds`(@TempDir dir: Path) {
        val parentBlocker = dir.resolve("registry-dir")
        Files.writeString(parentBlocker, "not-a-directory")
        val file = parentBlocker.resolve("world_objects.nbt")

        val uuid = UUID.randomUUID()
        val record = WorldObjectRecord(
            uuid = uuid,
            name = "Legacy Prop",
            dimension = Level.OVERWORLD,
            position = Vec3(3.0, 70.0, 4.0),
            id = "scene:prop",
        )
        val entityNbt = CompoundTag().apply {
            putString("id", "hollowengine:object")
            put("NestedComponents", CompoundTag().apply { putInt("count", 2) })
        }

        val index = WorldObjectIndex(file)
        index.adopt(record, entityNbt)
        assertTrue(index.requiresSyncFlush)

        assertFalse(index.flushSync(), "Write must fail cleanly when parent directory is blocked by a regular file")
        assertTrue(index.requiresSyncFlush, "Migration must not be considered complete after a failed write")

        Files.delete(parentBlocker)

        assertTrue(index.flushSync(), "Retry after clearing disk error must succeed")
        assertFalse(index.requiresSyncFlush)

        val reloaded = WorldObjectIndex(file)
        reloaded.load()
        assertEquals(1, reloaded.size)
        assertEquals(record, reloaded[uuid])
        assertEquals(entityNbt, reloaded.entityNbt(uuid))
    }

    @Test
    fun `relocating an object by UUID updates chunk lookup and preserves nested entity NBT`(@TempDir dir: Path) {
        val file = dir.resolve("world_objects.nbt")
        val uuid = UUID.randomUUID()
        val initial = WorldObjectRecord(
            uuid = uuid,
            name = "Crate",
            dimension = Level.OVERWORLD,
            position = Vec3(0.0, 64.0, 0.0),
            id = "dock:crate",
        )
        val entityNbt = CompoundTag().apply {
            put("SceneComponents", CompoundTag().apply { putString("child", "lantern") })
        }

        val index = WorldObjectIndex(file)
        index.put(initial, entityNbt)
        assertTrue(index.flushSync())

        val relocated = initial.copy(position = Vec3(512.0, 72.0, -320.0))
        assertTrue(index.putMetadata(relocated))
        assertTrue(index.inChunk(Level.OVERWORLD, initial.chunk).isEmpty())
        assertEquals(listOf(relocated), index.inChunk(Level.OVERWORLD, relocated.chunk))
        assertTrue(index.flushSync())

        val reloaded = WorldObjectIndex(file)
        reloaded.load()
        assertEquals(1, reloaded.size)
        assertEquals(relocated, assertNotNull(reloaded[uuid]))
        assertEquals(entityNbt, reloaded.entityNbt(uuid))
    }
}
