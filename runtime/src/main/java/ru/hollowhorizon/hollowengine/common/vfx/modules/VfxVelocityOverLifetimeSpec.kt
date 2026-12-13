package ru.hollowhorizon.hollowengine.common.vfx.modules

import ru.hollowhorizon.hollowengine.api.SchemaType
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.common.vfx.*

/**
 * An extra velocity added while integrating, on top of the particle own.
 */
@Serializable
@SerialName("hollowengine:vfx/velocity_over_lifetime")
@SchemaType
data class VfxVelocityOverLifetimeSpec(
    override val id: String = "velocity_over_lifetime",
    override val enabled: Boolean = true,
    val velocity: VfxVec3Value = VfxVec3Value.ZERO,
    val space: VfxSimulationSpace = VfxSimulationSpace.LOCAL,
) : VfxModuleSpec() {
    override fun withEnabled(enabled: Boolean) = copy(enabled = enabled)

    override fun expressions(): List<String> = velocity.sources()
}
