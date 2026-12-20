package ru.hollowhorizon.hollowengine.client.vfx.render

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.client.vfx.*
import ru.hollowhorizon.hollowengine.common.scene.SceneAddress
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.MutableColor
import ru.hollowhorizon.hollowengine.common.utils.math.MutableVec3f
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Collects the strips of one ribbon node for one frame, in the space of the view.
 */
internal class VfxRibbonBuilder {
    private var points = FloatArray(VfxRibbonDraw.STRIDE * 64)
    private var count = 0
    private var strips = IntArray(16)
    private var stripCount = 0
    private var stripStart = 0

    fun begin() {
        count = 0
        stripCount = 0
    }

    fun startStrip() {
        stripStart = count
    }

    fun point(x: Float, y: Float, z: Float, halfWidth: Float, color: MutableColor, along: Float, light: Int) {
        val stride = VfxRibbonDraw.STRIDE
        if (points.size < (count + 1) * stride) points = points.copyOf(points.size * 2)
        val at = count * stride
        points[at] = x
        points[at + 1] = y
        points[at + 2] = z
        points[at + 3] = halfWidth
        points[at + 4] = color.r
        points[at + 5] = color.g
        points[at + 6] = color.b
        points[at + 7] = color.a
        points[at + 8] = along
        points[at + 9] = Float.fromBits(light)
        count++
    }

    /** Closes the strip; one with less than two points is dropped. [scale] multiplies what [point] got as `along`. */
    fun endStrip(scale: Float = 1f, shift: Float = 0f) {
        val length = count - stripStart
        if (length < 2) {
            count = stripStart
            return
        }
        for (index in stripStart until count) {
            val at = index * VfxRibbonDraw.STRIDE + 8
            points[at] = points[at] * scale + shift
        }
        if (strips.size < (stripCount + 1) * 2) strips = strips.copyOf(strips.size * 2)
        strips[stripCount * 2] = stripStart
        strips[stripCount * 2 + 1] = length
        stripCount++
    }

    fun build(material: VfxMaterialSpec, uniforms: VfxUniformValues?, repeat: Boolean): VfxRibbonDraw? {
        if (stripCount == 0) return null
        return VfxRibbonDraw(
            material = material,
            uniforms = uniforms,
            points = points.copyOf(count * VfxRibbonDraw.STRIDE),
            strips = strips.copyOf(stripCount * 2),
            stripCount = stripCount,
            repeat = repeat,
        )
    }
}

/** What a trail and a beam share: width and tint read along their length, and the material. */
abstract class VfxRibbonNode<S : VfxSurfaceSpec>(
    owner: SceneObject,
    componentId: UUID,
    spec: S,
) : VfxBehaviorComponent<S>(owner, componentId, spec) {
    private var uniforms = spec.material.shader?.let { shader ->
        VfxUniformBinding(shader, spec.material.uniforms, spec.material.samplers, this)
    }

    protected var tint: VfxColorSampler = VfxSamplers.color(
        spec.tint,
        expressions,
        salt = "tint".hashCode(),
    )
        private set

    override val rendersDraws: Boolean get() = true
    override val readsLight: Boolean get() = spec.material.lighting == VfxLighting.WORLD

    protected val pointContext = VfxEvalContext()
    protected val color = MutableColor(1f, 1f, 1f, 1f)
    internal val builder = VfxRibbonBuilder()

    private var boundLighting: VfxLighting = spec.material.lighting
    private var boundShader: String? = spec.material.shader

    protected open fun bindRibbon() = Unit

    protected open fun onRibbonParametersChanged() = bindRibbon()

    override fun requiresFullRebind(paths: Set<SchemaPath>?): Boolean =
        boundLighting != spec.material.lighting || boundShader != spec.material.shader

    override fun onParametersChanged() {
        uniforms = spec.material.shader?.let { shader ->
            VfxUniformBinding(shader, spec.material.uniforms, spec.material.samplers, this)
        }
        tint = VfxSamplers.color(
            spec.tint,
            expressions,
            salt = "tint".hashCode(),
        )
        onRibbonParametersChanged()
    }

    final override fun onBind() {
        boundLighting = spec.material.lighting
        boundShader = spec.material.shader
        uniforms = spec.material.shader?.let { shader ->
            VfxUniformBinding(shader, spec.material.uniforms, spec.material.samplers, this)
        }
        tint = VfxSamplers.color(
            spec.tint,
            expressions,
            salt = "tint".hashCode(),
        )
        bindRibbon()
    }

    protected fun scalar(saltKey: String, value: VfxValue, default: Float): VfxFloatSampler =
        VfxSamplers.scalar(value, expressions, default, VfxRangeMode.PER_PARTICLE, saltKey.hashCode())

    protected fun uniforms(): VfxUniformValues? = uniforms?.evaluate(context)

    protected fun scaleOf(matrix: Matrix4f): Float =
        sqrt(matrix.m00() * matrix.m00() + matrix.m01() * matrix.m01() + matrix.m02() * matrix.m02())
}

/**
 * The trail of the node itself, or of every particle of the emitter it sits under.
 */
class VfxTrailRenderer(
    owner: SceneObject,
    componentId: UUID,
    spec: VfxTrailSpec,
) : VfxRibbonNode<VfxTrailSpec>(owner, componentId, spec) {
    private var source: VfxEmitter? = null
    private var maxPoints = spec.maxPoints.coerceIn(2, MAX_POINTS)
    private var lifetime = spec.lifetime.coerceAtLeast(MIN_LIFETIME)
    private var minDistanceSquared = spec.minDistance * spec.minDistance
    private var width = scalar("width", spec.width, 0.2f)

    private var own = FloatArray(maxPoints * 4)
    private var ownCount = 0
    private var suppressedByDisabledEmitter = false

    private var points: FloatArray? = null
    private var registeredLook: VfxParticleLook? = null
    private var look: FloatArray? = null
    private var meta: FloatArray? = null

    private val head = MutableVec3f()
    private val scratch = Matrix4f()

    override val isIdle: Boolean get() = source != null || ownCount == 0

    override fun requiresFullRebind(paths: Set<SchemaPath>?): Boolean =
        super.requiresFullRebind(paths) || maxPoints != spec.maxPoints.coerceIn(2, MAX_POINTS)

    override fun onRibbonParametersChanged() {
        lifetime = spec.lifetime.coerceAtLeast(MIN_LIFETIME)
        minDistanceSquared = spec.minDistance * spec.minDistance
        width = scalar("width", spec.width, 0.2f)
        registeredLook?.updateSpec(spec.particle, this)
    }

    override fun bindRibbon() {
        registeredLook?.let { prev -> source?.removeLook(prev) }
        registeredLook = null

        val nextMax = spec.maxPoints.coerceIn(2, MAX_POINTS)
        if (nextMax != maxPoints) {
            maxPoints = nextMax
            own = FloatArray(maxPoints * 4)
            ownCount = 0
        }
        lifetime = spec.lifetime.coerceAtLeast(MIN_LIFETIME)
        minDistanceSquared = spec.minDistance * spec.minDistance
        width = scalar("width", spec.width, 0.2f)

        val emitter = this.parentEmitter
        source = emitter
        suppressedByDisabledEmitter = emitter == null && VfxBranch.settings(owner.parent ?: owner) is VfxEmitterSpec
        points = emitter?.particles?.channel("trail:$key:points", maxPoints * 4)
        look = emitter?.let {
            VfxParticleLook(spec.particle, this, it.particles).also { created ->
                registeredLook = created
                it.addLook(created)
            }.data
        }
        meta = emitter?.particles?.channel("trail:$key:meta", 3)
    }

    override fun close() {
        registeredLook?.let { prev -> source?.removeLook(prev) }
        registeredLook = null
        source = null
    }

    override fun restart() {
        ownCount = 0
    }

    override fun stop(immediate: Boolean) {
        if (immediate) ownCount = 0
    }

    override fun update(dt: Float) {
        val emitter = source
        if (emitter == null) {
            if (suppressedByDisabledEmitter) return
            ownCount = age(own, 0, ownCount, dt)
            if (isNodeActive) {
                val host = runtime ?: return
                val offset = host.originMinusAnchor
                ownCount = record(own, 0, ownCount, position.x + offset.x, position.y + offset.y, position.z + offset.z)
            }
            return
        }

        val particles = emitter.particles
        val points = points ?: return
        val meta = meta ?: return
        for (slot in 0 until particles.count) {
            val at = slot * 3
            if (meta[at + 1] != particles.index[slot] || meta[at + 2] != particles.random[slot]) {
                meta[at] = 0f
                meta[at + 1] = particles.index[slot]
                meta[at + 2] = particles.random[slot]
            }
            val base = slot * maxPoints * 4
            var count = age(points, base, meta[at].toInt(), dt)
            val x = particles.positionX[slot]
            val y = particles.positionY[slot]
            val z = particles.positionZ[slot]
            count = record(points, base, count, x, y, z)
            meta[at] = count.toFloat()
        }
    }

    private fun age(data: FloatArray, base: Int, count: Int, dt: Float): Int {
        for (index in 0 until count) data[base + index * 4 + 3] += dt
        var left = count
        while (left > 0 && data[base + (left - 1) * 4 + 3] > lifetime) left--
        return left
    }

    private fun record(data: FloatArray, base: Int, count: Int, x: Float, y: Float, z: Float): Int {
        if (count > 0) {
            val dx = x - data[base]
            val dy = y - data[base + 1]
            val dz = z - data[base + 2]
            if (dx * dx + dy * dy + dz * dz < minDistanceSquared) return count
        }
        val kept = count.coerceAtMost(maxPoints - 1)
        System.arraycopy(data, base, data, base + 4, kept * 4)
        data[base] = x
        data[base + 1] = y
        data[base + 2] = z
        data[base + 3] = 0f
        return kept + 1
    }

    override fun collect(into: VfxDrawList, placement: Matrix4f) {
        if (!isNodeActive) return
        if (source == null && suppressedByDisabledEmitter) return
        val host = runtime ?: return
        builder.begin()

        val emitter = source
        if (emitter == null) {
            val offset = host.originMinusAnchor
            val matrix = scratch.set(placement).translate(-offset.x, -offset.y, -offset.z)
            head.set(position.x + offset.x, position.y + offset.y, position.z + offset.z)
            pointContext.copyInputs(context)
            strip(matrix, own, 0, ownCount, 1f, 1f, 1f, 1f, host.lightAt(position))
        } else {
            val particles = emitter.particles
            val points = points ?: return
            val meta = meta ?: return
            val look = look ?: return
            val matrix = scratch.set(placement).mul(emitter.simToRender.asMatrix4f())
            for (slot in 0 until particles.count) {
                head.set(particles.positionX[slot], particles.positionY[slot], particles.positionZ[slot])
                emitter.fillParticleContext(slot)
                pointContext.copyInputs(emitter.context)
                val tone = slot * VfxParticleLook.STRIDE + VfxParticleLook.COLOR
                strip(
                    matrix, points, slot * maxPoints * 4, meta[slot * 3].toInt(),
                    look[tone], look[tone + 1], look[tone + 2], look[tone + 3],
                    particles.light[slot],
                )
            }
        }

        builder.build(spec.material, uniforms(), repeat = spec.uvMode == VfxRibbonUv.TILE)?.let(into.ribbons::add)
    }

    private fun strip(
        matrix: Matrix4f,
        data: FloatArray,
        base: Int,
        count: Int,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float,
        light: Int,
    ) {
        val scale = scaleOf(matrix)
        builder.startStrip()
        addPoint(matrix, head.x, head.y, head.z, 0f, 0f, scale, red, green, blue, alpha, light)

        var along = 0f
        var previousX = head.x
        var previousY = head.y
        var previousZ = head.z
        for (index in 0 until count) {
            val at = base + index * 4
            val dx = data[at] - previousX
            val dy = data[at + 1] - previousY
            val dz = data[at + 2] - previousZ
            val step = sqrt(dx * dx + dy * dy + dz * dz)
            if (step < 1.0e-5f) continue
            along += step
            addPoint(
                matrix, data[at], data[at + 1], data[at + 2], data[at + 3], along, scale,
                red, green, blue, alpha, light,
            )
            previousX = data[at]
            previousY = data[at + 1]
            previousZ = data[at + 2]
        }

        when (spec.uvMode) {
            VfxRibbonUv.STRETCH -> builder.endStrip(if (along > 0f) 1f / along else 0f)
            VfxRibbonUv.TILE -> builder.endStrip(1f / spec.tileLength.coerceAtLeast(MIN_TILE))
        }
    }

    private fun addPoint(
        matrix: Matrix4f,
        x: Float,
        y: Float,
        z: Float,
        age: Float,
        along: Float,
        scale: Float,
        red: Float,
        green: Float,
        blue: Float,
        alpha: Float,
        light: Int,
    ) {
        pointContext.progress = (age / lifetime).coerceIn(0f, 1f)
        val halfWidth = width.eval(pointContext) * scale * 0.5f
        tint.eval(pointContext, color)
        color.set(color.r * red, color.g * green, color.b * blue, color.a * alpha)
        builder.point(
            matrix.m00() * x + matrix.m10() * y + matrix.m20() * z + matrix.m30(),
            matrix.m01() * x + matrix.m11() * y + matrix.m21() * z + matrix.m31(),
            matrix.m02() * x + matrix.m12() * y + matrix.m22() * z + matrix.m32(),
            halfWidth, color, along, light,
        )
    }

    private companion object {
        const val MAX_POINTS = 256
        const val MIN_LIFETIME = 0.01f
        const val MIN_TILE = 0.01f
    }
}

/**
 * A ribbon from the node to its target, bent sideways by noise that leaves both ends in place.
 */
class VfxBeamRenderer(
    owner: SceneObject,
    componentId: UUID,
    spec: VfxBeamSpec,
) : VfxRibbonNode<VfxBeamSpec>(owner, componentId, spec) {
    private var width = scalar("width", spec.width, 0.15f)
    private var noise = scalar("noise", spec.noise, 0f)
    private var end: Vec3f = spec.end

    private val start = MutableVec3f()
    private val finish = MutableVec3f()
    private val side = MutableVec3f()
    private val lift = MutableVec3f()

    override fun bindRibbon() {
        width = scalar("width", spec.width, 0.15f)
        noise = scalar("noise", spec.noise, 0f)
        end = spec.end
    }

    private fun resolveTarget(): SceneObject? {
        val address = spec.targetAddress ?: return null
        if (!address.isScene && address.relative && !address.isExternal) {
            var root: SceneObject = owner
            while (root.parent != null) root = root.parent!!
            return root.resolveRelative(address.path) ?: owner.resolveAddress(address)
        }
        return owner.resolveAddress(address)
    }

    override fun collect(into: VfxDrawList, placement: Matrix4f) {
        if (!isNodeActive) return
        val host = runtime ?: return

        start.set(position)
        val targetObject = resolveTarget()
        if (targetObject != null) {
            targetObject.worldTransform.getTranslation(finish)
        } else {
            transformPoint(end, finish)
        }

        val dx = finish.x - start.x
        val dy = finish.y - start.y
        val dz = finish.z - start.z
        val length = sqrt(dx * dx + dy * dy + dz * dz)
        if (length < 1.0e-4f) return
        perpendiculars(dx / length, dy / length, dz / length)

        pointContext.copyInputs(context)
        val amplitude = noise.eval(context)
        val segments = spec.segments.coerceIn(1, MAX_SEGMENTS)
        val time = host.time
        val light = host.lightAt(position)
        val scale = scaleOf(placement)

        builder.begin()
        builder.startStrip()
        for (index in 0..segments) {
            val t = index.toFloat() / segments
            var x = start.x + dx * t
            var y = start.y + dy * t
            var z = start.z + dz * t
            if (amplitude != 0f) {
                val envelope = sin(PI.toFloat() * t) * amplitude
                val phase = t * length * spec.noiseFrequency
                val wave = time * spec.noiseSpeed
                val sideways = VfxNoise.sample(phase, wave, 0f, seed) * envelope
                val upward = VfxNoise.sample(phase, wave, 0f, seed + 1) * envelope
                x += side.x * sideways + lift.x * upward
                y += side.y * sideways + lift.y * upward
                z += side.z * sideways + lift.z * upward
            }

            pointContext.progress = t
            tint.eval(pointContext, color)
            builder.point(
                placement.m00() * x + placement.m10() * y + placement.m20() * z + placement.m30(),
                placement.m01() * x + placement.m11() * y + placement.m21() * z + placement.m31(),
                placement.m02() * x + placement.m12() * y + placement.m22() * z + placement.m32(),
                width.eval(pointContext) * scale * 0.5f,
                color,
                t,
                light,
            )
        }

        val tiles = when (spec.uvMode) {
            VfxRibbonUv.STRETCH -> 1f
            VfxRibbonUv.TILE -> length / spec.tileLength.coerceAtLeast(0.01f)
        }
        builder.endStrip(tiles, -time * spec.uvScroll)

        val repeat = spec.uvMode == VfxRibbonUv.TILE || spec.uvScroll != 0f
        builder.build(spec.material, uniforms(), repeat)?.let(into.ribbons::add)
    }

    private fun perpendiculars(x: Float, y: Float, z: Float) {
        val upright = abs(y) > 0.95f
        val upX = if (upright) 1f else 0f
        val upY = if (upright) 0f else 1f
        side.set(-z * upY, z * upX, x * upY - y * upX).norm()
        lift.set(y * side.z - z * side.y, z * side.x - x * side.z, x * side.y - y * side.x)
    }

    private companion object {
        const val MAX_SEGMENTS = 256
    }
}
