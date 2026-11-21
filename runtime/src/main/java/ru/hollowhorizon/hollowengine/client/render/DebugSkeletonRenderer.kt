package ru.hollowhorizon.hollowengine.client.render

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.MultiBufferSource
import ru.hollowhorizon.hollowengine.common.events.ClientOnly
import ru.hollowhorizon.hollowengine.common.scene.SceneObject

/**
 * Skeleton of any [SceneObject] hierarchy as solid bones, drawn on the same key as vanilla hitboxes
 * (F3+B) and in editor previews.
 */
@ClientOnly
object DebugSkeletonRenderer {
    val isEnabled: Boolean
        get() = Minecraft.getInstance().entityRenderDispatcher.shouldRenderHitBoxes()

    fun render(root: SceneObject, poseStack: PoseStack, buffers: MultiBufferSource) =
        fill(root, DebugShapes.batch(buffers, poseStack, DebugShapes.OVERLAY))

    /**
     * The bones under [root], each in the RGB color [colorOf] gives it, or a neutral one, so bones
     * that carry something stand out; [highlighted] is drawn as selected.
     */
    fun fill(root: SceneObject, shapes: DebugShapes.Batch, highlighted: String? = null, colorOf: (String) -> Int? = { null }) {
        SkeletonLayout.of(root).forEach { bone ->
            val color = if (bone.name == highlighted) SELECTED_FILL
            else colorOf(bone.name)?.let { FILL_ALPHA or (it and RGB_MASK) } ?: BONE_FILL
            shapes.bone(bone.head, bone.tail, bone.roll, color)
        }
    }

    private val BONE_FILL = 0x998A9BB4.toInt()
    private val SELECTED_FILL = 0xCCEB9433.toInt()
    private val FILL_ALPHA = 0xB3000000.toInt()
    private const val RGB_MASK = 0xFFFFFF
}
