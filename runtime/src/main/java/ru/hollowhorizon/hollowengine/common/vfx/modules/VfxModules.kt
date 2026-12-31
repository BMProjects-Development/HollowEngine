package ru.hollowhorizon.hollowengine.common.vfx.modules

import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.schema.SchemaCopyable

/**
 * One behavior attached to emitter.
 */
@Serializable
abstract class VfxModuleSpec : SchemaCopyable {
    abstract val enabled: Boolean

    abstract fun withEnabled(enabled: Boolean): VfxModuleSpec

    open fun expressions(): List<String> = emptyList()
}
