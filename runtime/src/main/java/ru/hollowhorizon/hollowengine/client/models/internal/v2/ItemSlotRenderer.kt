package ru.hollowhorizon.hollowengine.client.models.internal.v2

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.texture.OverlayTexture
import net.minecraft.util.Mth
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.entity.LivingEntity
import net.minecraft.world.item.ItemDisplayContext
import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Quaternionf
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.render.RenderPasses
import ru.hollowhorizon.hollowengine.client.render.SceneRenderables
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.common.models.ItemSlot
import ru.hollowhorizon.hollowengine.common.models.RigItemSlot
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.extensionOrNull
import java.util.UUID

/** Client-side [Renderable] implementation of [ItemSlot]. */
internal class ClientItemSlot : ItemSlot(), Renderable {
    override val hasDraws: Boolean
        get() = isActive && scene.extensionOrNull<LivingEntity>() != null

    override fun onEnable() {
        SceneRenderables.register(owner as SceneObject, componentId, this)
    }

    override fun onDisable() {
        SceneRenderables.unregister(owner as SceneObject, componentId)
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!isActive || !owner.isActive || !owner.isVisible) return
        val holder = owner.scene.extensionOrNull<LivingEntity>() ?: return
        val vanillaSlot = slot.vanilla()
        val stack = holder.getItemBySlot(vanillaSlot)
        if (stack.isEmpty) return

        val placement = Matrix4f(sceneToView).mul(owner.worldTransform.asMatrix4f())
        frame.viewToPreview?.let { placement.mulLocal(it) }
        frame.submit(RenderPasses.SURFACE) {
            val pose = PoseStack()
            pose.mulPose(placement)
            pose.mulPose(Quaternionf().rotateX(-90 * Mth.DEG_TO_RAD))
            val buffers = Minecraft.getInstance().renderBuffers().bufferSource()
            Minecraft.getInstance().itemRenderer.renderStatic(
                holder,
                stack,
                when (vanillaSlot) {
                    EquipmentSlot.MAINHAND -> ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
                    EquipmentSlot.OFFHAND -> ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
                    EquipmentSlot.HEAD -> ItemDisplayContext.HEAD
                    else -> ItemDisplayContext.FIXED
                },
                vanillaSlot == EquipmentSlot.OFFHAND,
                pose,
                buffers,
                holder.level(),
                light,
                OverlayTexture.NO_OVERLAY,
                0,
            )
            buffers.endBatch()
        }
    }
}

private fun RigItemSlot.vanilla(): EquipmentSlot = when (this) {
    RigItemSlot.MAINHAND -> EquipmentSlot.MAINHAND
    RigItemSlot.OFFHAND -> EquipmentSlot.OFFHAND
    RigItemSlot.HEAD -> EquipmentSlot.HEAD
    RigItemSlot.CHEST -> EquipmentSlot.CHEST
    RigItemSlot.LEGS -> EquipmentSlot.LEGS
    RigItemSlot.FEET -> EquipmentSlot.FEET
}
