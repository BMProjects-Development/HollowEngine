package ru.hollowhorizon.hollowengine.client.render.lighting

import net.minecraft.client.multiplayer.ClientLevel
import net.minecraft.client.renderer.DimensionSpecialEffects
import net.minecraft.world.phys.Vec3
import kotlin.math.cos
import kotlin.math.sin

/** World-space celestial orientation for one camera. Color follows the biome, time and weather at its eye. */
internal class SkyLight(
    val color: Vec3, val sunX: Float, val sunY: Float, val moonPhase: Int, val visibility: Float,
) {
    companion object {
        fun capture(level: ClientLevel, eye: Vec3, partialTick: Float): SkyLight? {
            if (!level.dimensionType().hasSkyLight() || level.effects().skyType() != DimensionSpecialEffects.SkyType.NORMAL) return null
            val angle = level.getSunAngle(partialTick)
            return SkyLight(level.getSkyColor(eye, partialTick), -sin(angle), cos(angle), level.moonPhase,
                1f - level.getRainLevel(partialTick))
        }
    }
}
