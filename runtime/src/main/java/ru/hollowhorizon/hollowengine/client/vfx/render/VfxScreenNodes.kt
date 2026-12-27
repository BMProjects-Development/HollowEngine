package ru.hollowhorizon.hollowengine.client.vfx.render

import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.platform.GlStateManager
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import org.joml.Matrix4f
import org.joml.Vector3f
import org.lwjgl.opengl.GL33
import ru.hollowhorizon.hollowengine.client.shadergraph.*
import ru.hollowhorizon.hollowengine.client.vfx.*
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.vfx.DEFAULT_MAX_STEP
import ru.hollowhorizon.hollowengine.common.vfx.VfxCameraShakeSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxPostEffectSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxSkySpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxNodeSpec
import ru.hollowhorizon.hollowengine.common.vfx.VfxViewSettings
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.random.Random

/** Collected before culling, even if the source has no visible mesh. */
abstract class VfxViewEffect<S : VfxNodeSpec>(owner: SceneObject, id: UUID, spec: S) :
    VfxBehaviorComponent<S>(owner, id, spec) {
    abstract val settings: VfxViewSettings
    override val isIdle get() = !isNodeActive || runtime?.isStopping != false
    protected val viewInputs = VfxEvalContext()

    /** A sampler in one camera must not advance the source's random stream or change another camera's variables. */
    internal fun prepareView(host: SceneVfxEffects, distance: Float) {
        fillContext(host)
        viewInputs.copyInputs(context)
        viewInputs.cameraDistance = distance
        if (expressions !== VfxExpressions.EMPTY) {
            viewInputs.variables.clear()
            viewInputs.variables.putAll(context.variables)
            viewInputs.rng = Random(seed xor context.effectTime.toRawBits())
        }
    }
}

class VfxPostEffectNode(
    owner: SceneObject,
    componentId: UUID,
    spec: VfxPostEffectSpec,
) : VfxViewEffect<VfxPostEffectSpec>(owner, componentId, spec) {
    private var uniforms = VfxUniformBinding(spec.shader, spec.uniforms, spec.samplers, this)

    override val settings get() = spec.view

    override fun onBind() {
        uniforms = VfxUniformBinding(spec.shader, spec.uniforms, spec.samplers, this)
    }

    internal fun draw(offset: Vector3f, weight: Float): VfxPostDraw? {
        if (spec.shader.isBlank()) return null
        return VfxPostDraw(spec.shader, uniforms.evaluate(viewInputs), offset, weight, context.effectTime)
    }
}

/** Hands the frame its sky pass while the node is on. */
class VfxSkyNode(
    owner: SceneObject,
    componentId: UUID,
    spec: VfxSkySpec,
) : VfxBehaviorComponent<VfxSkySpec>(owner, componentId, spec) {
    private var uniforms = VfxUniformBinding(spec.shader, spec.uniforms, spec.samplers, this)

    override val rendersDraws: Boolean get() = true

    override fun onBind() {
        uniforms = VfxUniformBinding(spec.shader, spec.uniforms, spec.samplers, this)
    }

    override fun collect(into: VfxDrawList, placement: Matrix4f) {
        if (!isNodeActive || spec.shader.isBlank()) return
        val origin = position
        into.skies += VfxSkyDraw(
            shader = spec.shader,
            uniforms = uniforms.evaluate(context),
            position = placement.transformPosition(Vector3f(origin.x, origin.y, origin.z)),
            time = context.effectTime,
        )
    }
}

/**
 * Adds its swing to the camera shake of the frame. The swing follows smooth noise, one channel per
 * axis, so it never repeats and never jumps.
 */
class VfxCameraShake(
    owner: SceneObject,
    componentId: UUID,
    spec: VfxCameraShakeSpec,
) : VfxViewEffect<VfxCameraShakeSpec>(owner, componentId, spec) {
    private var strength = VfxSamplers.scalar(spec.strength, expressions, 1f, VfxRangeMode.PER_PARTICLE)
    private var frequency = VfxSamplers.scalar(spec.frequency, expressions, 14f, VfxRangeMode.PER_PARTICLE)

    /** How far through the noise the shake has run; frequency changes speed it up, never jump it. */
    private var phase = 0.0

    override val settings get() = spec.view

    override fun onBind() {
        strength = VfxSamplers.scalar(spec.strength, expressions, 1f, VfxRangeMode.PER_PARTICLE)
        frequency = VfxSamplers.scalar(spec.frequency, expressions, 14f, VfxRangeMode.PER_PARTICLE)
    }

    override fun update(dt: Float) {
        val host = runtime ?: return
        if (!dt.isFinite() || dt <= 0f || host.isPaused) return
        if (!host.timelineDriven) return integrate(dt)

        val start = (host.gameTime / 20f / DEFAULT_MAX_STEP).roundToInt()
        val steps = (dt / DEFAULT_MAX_STEP).roundToInt().coerceAtLeast(1)
        val count = minOf(steps, SceneVfxEffects.MAX_SEEK_STEPS)
        for (i in 0 until count) {
            val step = start + i.toLong() * steps / count
            val time = step * DEFAULT_MAX_STEP
            context.gameTime = time * 20f
            context.partialTick = context.gameTime.mod(1f)
            context.effectTime = time
            context.emitterAge = time
            context.age = time
            integrate(dt / count)
        }
        fillContext(host)
    }

    private fun integrate(dt: Float) {
        val next = phase + frequency.eval(context).coerceAtLeast(0f).toDouble() * dt
        if (next.isFinite()) phase = next
    }

    override fun restart() {
        phase = 0.0
        context.variables.clear()
        context.rng = Random(seed)
    }

    internal fun rotation(weight: Float): Vec3f {
        val scale = strength.eval(viewInputs) * weight
        if (scale <= 0f || !scale.isFinite()) return Vec3f.ZERO
        val amplitude = spec.amplitude
        val sample = phase.toFloat()
        return Vec3f(
            VfxNoise.sample(sample, 0f, 0f, seed) * amplitude.x * scale,
            VfxNoise.sample(sample, AXIS_OFFSET, 0f, seed) * amplitude.y * scale,
            VfxNoise.sample(sample, AXIS_OFFSET * 2f, 0f, seed) * amplitude.z * scale,
        )
    }

    private companion object {
        /** Far enough apart in the noise that the axes do not move together. */
        const val AXIS_OFFSET = 37.3f
    }
}

/**
 * Draws the sky nodes of the frame, each a quad over the whole screen on the far plane.
 */
object VfxSkyRenderer {
    fun render(skies: List<VfxSkyDraw>, view: VfxView) {
        if (skies.isEmpty()) return
        val toView = Matrix4f(view.projection).mul(view.modelView).invert()

        RenderSystem.enableDepthTest()
        RenderSystem.depthFunc(GL33.GL_LEQUAL)
        RenderSystem.depthMask(false)
        RenderSystem.enableBlend()
        RenderSystem.defaultBlendFunc()
        RenderSystem.disableCull()
        try {
            skies.forEach { sky ->
                val shader = VfxShaders.get(sky.shader, DefaultVertexFormat.POSITION) ?: return@forEach
                val builder = Tesselator.getInstance().begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION)
                builder.addVertex(-1f, -1f, 1f)
                builder.addVertex(1f, -1f, 1f)
                builder.addVertex(1f, 1f, 1f)
                builder.addVertex(-1f, 1f, 1f)
                val mesh = builder.build() ?: return@forEach

                val offset = Vector3f(sky.position).sub(view.eye)
                val center = if (offset.lengthSquared() > 1e-6f) Vector3f(offset).normalize() else Vector3f(0f, 1f, 0f)
                view.drawImmediate(mesh, shader) { bound ->
                    bound.safeGetUniform("InvViewProjMat").set(toView)
                    bound.safeGetUniform("SkyCenter").set(center.x, center.y, center.z)
                    bound.safeGetUniform("NodeOffset").set(offset.x, offset.y, offset.z)
                    bound.safeGetUniform("EffectTime").set(sky.time)
                    sky.uniforms.apply(bound)
                }
            }
        } finally {
            VfxMaterialStates.restore()
        }
    }
}

/**
 * Draws the full-screen passes of the frame, each over the result of the one before it. [view] is the
 * one the frame was drawn with, which a post effect graph needs to read positions back from the depth.
 */
object VfxPostProcessor {
    fun apply(posts: List<VfxPostDraw>, target: RenderTarget, view: VfxView) {
        if (posts.isEmpty()) return
        val toScreen = Matrix4f(view.projection).mul(view.modelView)
        val toView = Matrix4f(toScreen).invert()

        RenderSystem.disableDepthTest()
        RenderSystem.depthMask(false)
        RenderSystem.disableBlend()
        RenderSystem.disableCull()
        try {
            val main = target === Minecraft.getInstance().mainRenderTarget
            var opaque = main
            posts.forEach { post ->
                val shader = VfxShaders.post(post.shader, target.depthTextureId > 0) ?: return@forEach
                VfxSceneTextures.capture(target)

                if (post.weight < 1f) {
                    RenderSystem.enableBlend()
                    GL33.glBlendColor(0f, 0f, 0f, post.weight)
                    RenderSystem.blendFunc(GlStateManager.SourceFactor.CONSTANT_ALPHA,
                        GlStateManager.DestFactor.ONE_MINUS_CONSTANT_ALPHA)
                } else RenderSystem.disableBlend()
                VfxScreenQuad.draw(shader) { bound ->
                    VfxSceneTextures.bind(bound)
                    if (ShaderMaterials.isGraph(post.shader)) {
                        bound.bindSource(VfxSceneTextures.colorTexture, target.width, target.height,
                            PostRegion(target.width.toFloat(), target.height.toFloat()), opaque, !main, Matrix4f())
                    }
                    bound.safeGetUniform("ScreenSize").set(target.width.toFloat(), target.height.toFloat())
                    bound.safeGetUniform("SceneProjMat").set(view.projection)
                    bound.safeGetUniform("InvViewProjMat").set(toView)
                    bound.safeGetUniform("ViewProjMat").set(toScreen)
                    bound.safeGetUniform("ViewEye").set(view.eye.x, view.eye.y, view.eye.z)
                    val offset = post.offset
                    bound.safeGetUniform("NodeOffset").set(offset.x, offset.y, offset.z)
                    bound.safeGetUniform("ShaderTime").set(post.time)
                    post.uniforms.apply(bound)
                }
                opaque = main && !ShaderMaterials.isGraph(post.shader)
            }
        } finally {
            GL33.glBlendColor(0f, 0f, 0f, 0f)
            RenderSystem.enableDepthTest()
            RenderSystem.depthMask(true)
            RenderSystem.enableBlend()
            RenderSystem.defaultBlendFunc()
            RenderSystem.enableCull()
        }
    }
}
