package ru.hollowhorizon.hollowengine.common.models

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import ru.hollowhorizon.hollowengine.api.Registerable
import ru.hollowhorizon.hollowengine.api.Syncable
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ClientItemSlot
import ru.hollowhorizon.hollowengine.common.attachments.editor.EditorName
import ru.hollowhorizon.hollowengine.common.events.LogicalSide
import ru.hollowhorizon.hollowengine.common.scene.AllowMultiple
import ru.hollowhorizon.hollowengine.common.scene.Component
import ru.hollowhorizon.hollowengine.common.scene.WorldSpace
import ru.hollowhorizon.hollowengine.common.scene.Runtime

/** Draws whatever the entity wears in [slot] at this node. */
@Registerable
@AllowMultiple
@Syncable
@SerialName("hollowengine:rig/item")
@EditorName("hollowengine.gui.rig_editor.kind_item")
@Runtime(ClientItemSlot::class, LogicalSide.CLIENT)
@WorldSpace
open class ItemSlot(var slot: RigItemSlot = RigItemSlot.MAINHAND) : Component()

@Serializable
enum class RigItemSlot {
    MAINHAND, OFFHAND, HEAD, CHEST, LEGS, FEET,
}
