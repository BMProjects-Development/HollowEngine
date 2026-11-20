package ru.hollowhorizon.hollowengine.client.scene.migration

import java.util.UUID

/** Legacy `VfxEffect` ids are effect-local and may repeat across hand-edited files. */
internal object LegacyVfxInstanceMigration {
    fun legacyNodeId(occurrences: MutableMap<String, Int>, specId: String): UUID {
        val occurrence = occurrences.getOrDefault(specId, 0) + 1
        occurrences[specId] = occurrence
        return UUID.nameUUIDFromBytes("${occurrence}:${specId}".encodeToByteArray())
    }
}
