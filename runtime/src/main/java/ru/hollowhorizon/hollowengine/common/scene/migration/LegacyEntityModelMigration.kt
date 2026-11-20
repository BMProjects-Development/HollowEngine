package ru.hollowhorizon.hollowengine.common.scene.migration

import ru.hollowhorizon.hollowengine.common.attachments.binding.ModelNodeEntry
import ru.hollowhorizon.hollowengine.common.attachments.binding.modelNodes
import ru.hollowhorizon.hollowengine.common.attachments.snapshot.Snapshot

/** Isolates entity-snapshot model compatibility while regular entities finish moving to scenes. */
internal object LegacyEntityModelMigration {
    fun modelNodes(snapshot: Snapshot?): List<ModelNodeEntry> = snapshot?.modelNodes().orEmpty()
}
