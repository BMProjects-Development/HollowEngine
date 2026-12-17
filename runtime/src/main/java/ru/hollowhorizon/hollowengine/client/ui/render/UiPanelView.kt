package ru.hollowhorizon.hollowengine.client.ui.render

import net.minecraft.client.renderer.ShaderInstance
import ru.hollowhorizon.hollowengine.common.ui.panels.UiPanelBackdrop
import org.joml.Matrix4f
import org.joml.Matrix4fc
import ru.hollowhorizon.hollowengine.client.shadergraph.ShaderInput
import ru.hollowhorizon.hollowengine.client.shadergraph.depthInputs

/** The view supplying pixels behind a panel. Valid only during this render pass. */
class UiPanelView(
    val color: Int, val depth: Int, modelView: Matrix4fc, private val projection: Matrix4fc,
    placement: Matrix4fc, width: Float, height: Float, doubleSided: Boolean,
    val backdrop: UiPanelBackdrop = UiPanelBackdrop.UI_ONLY,
) {
    internal val projectsWorld get() = backdrop == UiPanelBackdrop.WORLD && color > 0 && depth > 0
    private val viewProjection = Matrix4f(projection).mul(modelView)
    val toScreen: Matrix4f = panelToScreen(modelView, projection, placement, width, height, doubleSided)

    internal fun available(inputs: Set<ShaderInput>) = inputs.filterTo(mutableSetOf()) {
        when (it) {
            ShaderInput.NODE_POSITION -> false
            ShaderInput.SCENE_COLOR -> color > 0
            in depthInputs -> depth > 0
            else -> true
        }
    }

    internal fun bind(shader: ShaderInstance) {
        shader.setSampler("SceneColor", color)
        if (depth > 0) shader.setSampler("SceneDepth", depth)
        shader.safeGetUniform("SceneProjMat").set(Matrix4f(projection))
        shader.safeGetUniform("ViewProjMat").set(viewProjection)
        shader.safeGetUniform("InvViewProjMat").set(Matrix4f(viewProjection).invert())
        shader.safeGetUniform("ViewEye").set(0f, 0f, 0f)
    }
}

/** Panel pixels to normalized top-left view coordinates. Keep W until the fragment stage. */
internal fun panelToScreen(
    modelView: Matrix4fc, projection: Matrix4fc, placement: Matrix4fc,
    width: Float, height: Float, doubleSided: Boolean,
): Matrix4f {
    val model = Matrix4f(modelView).mul(placement)
    val sign = if (doubleSided && Matrix4f(model).invert().m32() < 0f) -1f else 1f
    return Matrix4f().translation(0.5f, 0.5f, 0f).scale(0.5f, -0.5f, 1f)
        .mul(projection).mul(model).translate(-0.5f * sign, 0.5f, 0f).scale(sign / width, -1f / height, 1f)
}
