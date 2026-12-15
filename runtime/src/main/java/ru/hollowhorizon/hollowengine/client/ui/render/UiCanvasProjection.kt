package ru.hollowhorizon.hollowengine.client.ui.render

import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.PoseStack
import org.joml.Matrix4f
import org.joml.Vector4f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.ui.layout.UiRect
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Include GUI scale and the enclosing layer's transform when allocating a canvas target. */
internal fun canvasPixelSize(rect: UiRect, stack: PoseStack, limit: Int): Pair<Int, Int>? {
    val toClip = Matrix4f(RenderSystem.getProjectionMatrix()).mul(RenderSystem.getModelViewMatrix()).mul(stack.last().pose())
    val from = toClip.transform(Vector4f(0f, 0f, 0f, 1f))
    val viewport = IntArray(4).also { GL33.glGetIntegerv(GL33.GL_VIEWPORT, it) }
    fun edge(x: Float, y: Float): Int {
        val to = toClip.transform(Vector4f(x, y, 0f, 1f))
        val dx = (to.x / to.w - from.x / from.w) * viewport[2]
        val dy = (to.y / to.w - from.y / from.w) * viewport[3]
        val pixels = hypot(dx, dy) * 0.5f
        return if (pixels.isFinite()) pixels.roundToInt().coerceAtMost(limit) else 0
    }
    val width = edge(rect.width, 0f)
    val height = edge(0f, rect.height)
    return if (width < 2 || height < 2) null else width to height
}
