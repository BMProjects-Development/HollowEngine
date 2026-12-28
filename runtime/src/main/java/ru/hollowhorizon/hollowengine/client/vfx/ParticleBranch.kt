package ru.hollowhorizon.hollowengine.client.vfx

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshInstanceStream
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticInstance
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelMeshes
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.scene.componentOfType
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.UUID
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.sqrt

internal class ParticleChannels(owner: SceneObject, id: UUID, spec: ParticleAppearance) :
    VfxBehaviorComponent<ParticleAppearance>(owner, id, spec) {
    private var emitter: VfxEmitter? = null
    private var look: VfxParticleLook? = null
    val data get() = look?.data

    override fun onBind() {
        close()
        val source = parentEmitter ?: return
        emitter = source
        look = VfxParticleLook(spec.particle, this, source.particles).also(source::addLook)
    }

    override fun onParametersChanged() {
        look?.updateSpec(spec.particle, this)
    }

    override fun close() {
        look?.let { emitter?.removeLook(it) }
        emitter = null
        look = null
    }
}

/** One path per mesh binding. Nested emitters own their own paths and particle buffers. */
internal class ParticleBranch private constructor(
    private val source: VfxEmitter?,
    private val path: List<SceneObject>,
    private val channels: Map<SceneObject, ParticleChannels>,
    val mesh: Mesh,
    val id: UUID,
) {
    private var storage: MeshInstanceStream? = null
    val owner get() = path.last()
    val visible get() = owner.isVisible && owner.componentEnabled(id) &&
            (source == null || isEnabledUpTo(owner, source.owner))

    fun submit(frame: RenderFrame, placement: Matrix4fc, light: Int = 0) {
        if (!visible || source?.particles?.count == 0) return
        val base = Matrix4f(placement)
        if (source != null) base.mul(source.simToRender.copyTo(Matrix4f()))
        else owner.physicalParent?.worldTransform?.copyTo(Matrix4f())?.let { base.mul(it) }
        frame.modelMeshes().submitInstances(owner, id, mesh) { view -> instances(base, view, light) }
    }

    internal fun instances(base: Matrix4f, view: Matrix4fc, light: Int): MeshInstanceStream {
        val particles = source?.particles
        val count = particles?.count ?: 1
        val parts = path.map { node ->
            val channel = channels[node]?.takeIf { it.isNodeActive }
            val local = node.localTransform
            val spec = channel?.spec
            Part(local.matrixF.copyTo(Matrix4f()), local.scale, spec, channel?.data,
                if (spec?.facing == VfxFacing.CAMERA) local.rotation.eulerDegreesXyz().z else 0f)
        }
        val stream = storage?.acquire(count, base) ?: MeshInstanceStream(count, base)
        storage = stream
        val columns = source?.uvColumns ?: 1
        val rows = source?.uvRows ?: 1
        val facing = if (parts.any { it.spec != null && it.spec.facing != VfxFacing.NONE })
            Orientation(Matrix4f(view).mul(base)) else null
        val matrix = Matrix4f()
        for (index in 0 until count) {
            val x = particles?.velocityX?.get(index) ?: 0f
            val y = particles?.velocityY?.get(index) ?: 0f
            val z = particles?.velocityZ?.get(index) ?: 0f
            matrix.identity()
            if (particles != null) matrix.translation(particles.positionX[index], particles.positionY[index], particles.positionZ[index])
            val at = index * 4
            val color = stream.colors
            color.fill(1f, at, at + 4)
            var u = 0f
            var v = 0f
            var w = 1f
            var h = 1f
            val offset = index * VfxParticleLook.STRIDE
            val rot = offset + VfxParticleLook.ROTATION
            val size = offset + VfxParticleLook.SIZE
            for (p in parts.indices) {
                val part = parts[p]
                val spec = part.spec
                if (spec == null) {
                    matrix.mul(part.local)
                    continue
                }
                val uv = spec.uv
                u += w * uv.u0
                v += h * uv.v0
                w *= uv.width
                h *= uv.height
                val local = part.local
                val data = part.data
                if (spec.facing != VfxFacing.NONE) {
                    matrix.translate(local.m30(), local.m31(), local.m32())
                    val roll = part.roll + (data?.get(rot + 2) ?: 0f)
                    checkNotNull(facing).orient(matrix, spec, x, y, z, roll * DEG, part.scale)
                } else {
                    if (spec.alignToVelocity && x * x + y * y + z * z > 1e-10f) {
                        matrix.rotateY(atan2(x, z)).rotateX(-atan2(y, sqrt(x * x + z * z)))
                    }
                    matrix.mul(local)
                    if (data != null) matrix.rotateZYX(data[rot + 2] * DEG, data[rot + 1] * DEG, data[rot] * DEG)
                }
                if (data == null) continue
                matrix.scale(data[size], data[size + 1], data[size + 2])
                for (i in 0..3) color[at + i] *= data[offset + VfxParticleLook.COLOR + i]
            }
            matrix.get(stream.transforms, index * StaticInstance.MATRIX_FLOATS)
            stream.lights[index] = particles?.light?.get(index) ?: light
            val cell = (particles?.frame?.get(index)?.toInt() ?: 0).coerceIn(0, columns * rows - 1)
            w /= columns
            h /= rows
            stream.uv[at] = u + (cell % columns) * w
            stream.uv[at + 1] = v + (cell / columns) * h
            stream.uv[at + 2] = w
            stream.uv[at + 3] = h
        }
        return stream
    }

    private class Part(
        val local: Matrix4f,
        val scale: Vec3f,
        val spec: ParticleAppearance?,
        val data: FloatArray?,
        val roll: Float,
    )

    companion object {
        private const val DEG = (PI / 180.0).toFloat()

        fun collect(emitter: VfxEmitter, behaviors: List<VfxBehaviorComponent<*>>): List<ParticleBranch> {
            val channels = behaviors.filterIsInstance<ParticleChannels>().associateBy { it.owner }
            val result = ArrayList<ParticleBranch>()
            val path = ArrayList<SceneObject>()
            fun visit(parent: SceneObject) {
                for (child in parent.physicalChildren) {
                    if (child.isRemoved || child.components.values.any { it is VfxEmitterSpec }) continue
                    path.add(child)
                    for ((id, mesh) in child.components) if (mesh is Mesh) {
                        result += ParticleBranch(emitter, path.toList(), channels, mesh, id)
                    }
                    visit(child)
                    path.removeAt(path.lastIndex)
                }
            }
            visit(emitter.owner)
            return result
        }

        fun standalone(node: SceneObject, id: UUID, mesh: Mesh): ParticleBranch? {
            val appearance = node.componentOfType<ParticleAppearance>() ?: return null
            val channel = appearance.clientRuntime as? ParticleChannels ?: return null
            if (!channel.isNodeActive) return null
            return ParticleBranch(null, listOf(node), mapOf(node to channel), mesh, id)
        }
    }
}

/** Build the orthogonal basis in view space before applying axis lengths, even under scaled parents. */
private class Orientation(camera: Matrix4f) {
    private val toView = if (camera.determinant() == 0f) Matrix4f() else camera
    private val inverse = Matrix4f(toView).invert()
    private val basis = Matrix4f()
    private val up = Vector3f()
    private val right = Vector3f()
    private val normal = Vector3f()
    private val size = Vector3f()
    private val position = Vector3f()

    fun orient(matrix: Matrix4f, spec: ParticleAppearance, x: Float, y: Float, z: Float, roll: Float, scale: Vec3f) {
        matrix.getTranslation(position)
        toView.mul(matrix, basis).getScale(size)
        when (spec.facing) {
            VfxFacing.CAMERA -> basis.rotationZ(roll)
            VfxFacing.CAMERA_AXIS -> spec.facingAxis.let { lockAxis(it.x, it.y, it.z) }
            VfxFacing.VELOCITY -> lockAxis(x, y, z)
            VfxFacing.NONE -> error("Unconstrained particles use their own rotation")
        }
        inverse.mul(basis, matrix).setTranslation(position)
        matrix.scale(size.x * scale.x, size.y * scale.y, size.z * scale.z)
    }

    private fun lockAxis(x: Float, y: Float, z: Float) {
        if (toView.transformDirection(up.set(x, y, z)).lengthSquared() < 1e-10f) {
            basis.identity()
            return
        }
        basis.getTranslation(normal).negate()
        up.normalize().cross(normal, right)
        if (right.lengthSquared() < 1e-10f) {
            if (up.z * up.z < 0.5f) right.set(up.y, -up.x, 0f)
            else right.set(up.z, 0f, -up.x)
        }
        right.normalize().cross(up, normal)
        basis.set(
            right.x, right.y, right.z, 0f,
            up.x, up.y, up.z, 0f,
            normal.x, normal.y, normal.z, 0f,
            0f, 0f, 0f, 1f,
        )
    }
}
