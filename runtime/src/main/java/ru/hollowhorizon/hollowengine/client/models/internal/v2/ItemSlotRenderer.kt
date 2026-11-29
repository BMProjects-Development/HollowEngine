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
import ru.hollowhorizon.hollowengine.common.scene.ComponentLifecycle
import ru.hollowhorizon.hollowengine.common.scene.Renderable
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import java.util.UUID

/** Client-side lifecycle and [Renderable] for an [ItemSlot] component on a [SceneObject]. */
internal class ClientItemSlot(
    val owner: SceneObject,
    val id: UUID,
    private var spec: ItemSlot,
) : ComponentLifecycle, Renderable {
    private var active = false

    override val hasDraws: Boolean
        get() = active && owner.scene.context.capability(LivingEntity::class) != null

    override fun activate() {
        active = true
        SceneRenderables.register(owner, id, this)
    }

    override fun change(value: Any) {
        val next = value as? ItemSlot ?: return
        spec = next
    }

    override fun suspend() {
        active = false
        SceneRenderables.unregister(owner, id)
    }

    override fun remove() {
        active = false
        SceneRenderables.unregister(owner, id)
    }

    override fun collect(owner: SceneObject, id: UUID, frame: RenderFrame, sceneToView: Matrix4fc, light: Int) {
        if (!active || !owner.isActive || !owner.visibleInHierarchy) return
        val holder = owner.scene.context.capability(LivingEntity::class) ?: return
        val stack = holder.getItemBySlot(spec.slot.vanilla())
        if (stack.isEmpty) return

        val slot = spec.slot.vanilla()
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
                when (slot) {
                    EquipmentSlot.MAINHAND -> ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
                    EquipmentSlot.OFFHAND -> ItemDisplayContext.THIRD_PERSON_RIGHT_HAND
                    EquipmentSlot.HEAD -> ItemDisplayContext.HEAD
                    else -> ItemDisplayContext.FIXED
                },
                slot == EquipmentSlot.OFFHAND,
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
