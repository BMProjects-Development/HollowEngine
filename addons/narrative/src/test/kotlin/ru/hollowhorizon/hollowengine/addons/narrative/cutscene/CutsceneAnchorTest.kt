package ru.hollowhorizon.hollowengine.addons.narrative.cutscene

import net.minecraft.core.registries.Registries
import net.minecraft.resources.ResourceKey
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import org.junit.jupiter.api.Test
import ru.hollowhorizon.hollowengine.common.entities.objects.registry.WorldObjectRecord
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CutsceneAnchorTest {

    @Test
    fun `cutscene UUID anchor uses live entity when loaded and indexed metadata fallback when unloaded`() {
        val overworld = ResourceKey.create(Registries.DIMENSION, ResourceLocation.withDefaultNamespace("overworld"))
        val nether = ResourceKey.create(Registries.DIMENSION, ResourceLocation.withDefaultNamespace("the_nether"))
        val uuid = UUID.randomUUID()
        val origin = CutsceneBasis.atYaw(1f, 2f, 3f, 45f)

        val liveAnchor = assertNotNull(
            resolveCutsceneEntityAnchor(
                targetUuid = uuid,
                playerDimension = overworld,
                loadedEntityId = 77,
                loadedPosition = Vec3(10.0, 65.0, -4.0),
                loadedYaw = 90f,
                indexedRecord = null,
            )
        )
        assertEquals(CutsceneAnchorKind.ENTITY, liveAnchor.kind)
        assertEquals(77, liveAnchor.entityId)
        assertEquals(uuid.toString(), liveAnchor.entityUuid)
        assertTrue(liveAnchor.hasFallbackPosition)

        val record = WorldObjectRecord(uuid, "Stage", overworld, Vec3(24.0, 70.0, -12.0))
        val fallbackAnchor = assertNotNull(
            resolveCutsceneEntityAnchor(
                targetUuid = uuid,
                playerDimension = overworld,
                loadedEntityId = null,
                loadedPosition = null,
                loadedYaw = null,
                indexedRecord = record,
                rotate = false,
            )
        )
        assertEquals(-1, fallbackAnchor.entityId)
        assertEquals(uuid.toString(), fallbackAnchor.entityUuid)
        assertTrue(fallbackAnchor.hasFallbackPosition)

        val resolved = CutsceneAnchors.place(origin, fallbackAnchor, target = null)
        assertEquals(CutsceneBasis(24.0, 70.0, -12.0, origin.rotation), resolved)

        assertNull(
            resolveCutsceneEntityAnchor(
                targetUuid = uuid,
                playerDimension = nether,
                loadedEntityId = null,
                loadedPosition = null,
                loadedYaw = null,
                indexedRecord = record,
            )
        )
        assertNull(
            resolveCutsceneEntityAnchor(
                targetUuid = uuid,
                playerDimension = overworld,
                loadedEntityId = null,
                loadedPosition = null,
                loadedYaw = null,
                indexedRecord = null,
            )
        )

        val otherUuid = UUID.randomUUID()
        val reloaded = "reloaded" to uuid
        val wrongEntity = "wrong" to otherUuid

        val reacquiredAfterUnload = CutsceneAnchors.resolveAnchoredEntity(
            anchor = liveAnchor,
            findById = { null },
            findByUuid = { id -> reloaded.takeIf { id == uuid } },
            uuidOf = { it.second },
        )
        assertEquals(reloaded, reacquiredAfterUnload)

        val reacquiredAfterIdReuse = CutsceneAnchors.resolveAnchoredEntity(
            anchor = liveAnchor,
            findById = { id -> wrongEntity.takeIf { id == 77 } },
            findByUuid = { id -> reloaded.takeIf { id == uuid } },
            uuidOf = { it.second },
        )
        assertEquals(reloaded, reacquiredAfterIdReuse)
    }
}
