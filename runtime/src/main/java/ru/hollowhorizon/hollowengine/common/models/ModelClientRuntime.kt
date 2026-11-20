package ru.hollowhorizon.hollowengine.common.models

import ru.hollowhorizon.hollowengine.common.utils.math.Bounds3f

/**
 * Client-side runtime mounted for a [ru.hollowhorizon.hollowengine.common.attachments.components.Model] component.
 *
 * Kept behind a common interface so [ru.hollowhorizon.hollowengine.common.attachments.components.Model] never loads
 * client rendering classes on a dedicated server.
 */
interface ModelClientRuntime : AutoCloseable {
    val hasEffects: Boolean

    fun updateRig(rig: ModelRig)

    fun calculateBounds(): Bounds3f?
}
