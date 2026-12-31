package ru.hollowhorizon.hollowengine.common.events.registry

import net.minecraft.client.color.item.ItemColor
import net.minecraft.world.level.ItemLike
import ru.hollowhorizon.hollowengine.common.events.ClientEvent
import ru.hollowhorizon.hollowengine.common.events.factory.EventHandler

/** Client event posted to register custom [ItemColor] tint providers across loaders. */
class RegisterItemColorsEvent(
    private val registrar: (ItemColor, Array<out ItemLike>) -> Unit,
) : ClientEvent {
    fun register(color: ItemColor, vararg items: ItemLike) = registrar(color, items)

    companion object : EventHandler<RegisterItemColorsEvent>()
}
