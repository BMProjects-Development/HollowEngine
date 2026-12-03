package ru.hollowhorizon.hollowengine.common.vfx.modules

import kotlinx.serialization.Serializable

/**
 * One behavior attached to emitter.
 */
@Serializable
abstract class VfxModuleSpec {
    abstract val id: String
    abstract val enabled: Boolean

    abstract fun withEnabled(enabled: Boolean): VfxModuleSpec

    open fun expressions(): List<String> = emptyList()
}