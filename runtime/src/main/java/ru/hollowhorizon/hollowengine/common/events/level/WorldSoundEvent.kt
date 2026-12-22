package ru.hollowhorizon.hollowengine.common.events.level

import net.minecraft.network.protocol.Packet
import net.minecraft.resources.ResourceKey
import net.minecraft.world.entity.player.Player
import net.minecraft.world.level.Level
import net.minecraft.world.phys.Vec3
import ru.hollowhorizon.hollowengine.common.events.ServerEvent
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler

/** After vanilla sends the sound to nearby players, additional listening positions may receive it. */
class WorldSoundEvent(
    val excluded: Player?, val position: Vec3, val range: Double, val dimension: ResourceKey<Level>, val packet: Packet<*>,
) : ServerEvent {
    companion object : EventHandler<WorldSoundEvent>()
}
