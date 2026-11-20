package ru.hollowhorizon.hollowengine.client.models.internal.v2

import net.minecraft.client.Minecraft
import net.minecraft.util.Mth
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemDisplayContext
import org.joml.Quaternionf
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.RenderContext
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix3f
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.common.models.ItemSlotAttachmentSpec
import ru.hollowhorizon.hollowengine.common.models.RigItemSlot
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.math.MutableMat3f

internal fun RenderContext.renderItemSlot(
    owner: SceneObject,
    spec: ItemSlotAttachmentSpec,
    entityProvider: () -> LivingEntity?,
) {
    if (!owner.isActive || !owner.modelVisible) return
    val entity = entityProvider() ?: return
    val slot = spec.slot.vanilla()
    val matrix = owner.worldTransform
    stack.pushPose()
    stack.mulPose(matrix.asMatrix4f())
    stack.last().normal().mul(matrix.getUpperLeft(MutableMat3f()).asMatrix3f())
    stack.mulPose(Quaternionf().rotateX(-90 * Mth.DEG_TO_RAD))

    Minecraft.getInstance().itemRenderer.renderStatic(
        entity,
        entity.getItemBySlot(slot),
        when (slot) {
            EquipmentSlot.MAINHAND -> ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
            EquipmentSlot.OFFHAND -> ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
            EquipmentSlot.HEAD -> ItemDisplayContext.HEAD
            else -> ItemDisplayContext.FIXED
        },
        slot == EquipmentSlot.OFFHAND,
        stack,
        source,
        entity.level(),
        light, overlay, 0,
    )
    stack.popPose()
}

private fun RigItemSlot.vanilla(): EquipmentSlot = when (this) {
    RigItemSlot.MAINHAND -> EquipmentSlot.MAINHAND
    RigItemSlot.OFFHAND -> EquipmentSlot.OFFHAND
    RigItemSlot.HEAD -> EquipmentSlot.HEAD
    RigItemSlot.CHEST -> EquipmentSlot.CHEST
    RigItemSlot.LEGS -> EquipmentSlot.LEGS
    RigItemSlot.FEET -> EquipmentSlot.FEET
}
