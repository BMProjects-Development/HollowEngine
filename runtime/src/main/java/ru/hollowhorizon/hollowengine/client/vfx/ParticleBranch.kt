package ru.hollowhorizon.hollowengine.client.vfx

import org.joml.Matrix4f
import org.joml.Matrix4fc
import org.joml.Vector3f
import org.joml.Vector4f
import org.joml.Vector4fc
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.MeshInstanceStream
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.StaticInstance
import ru.hollowhorizon.hollowengine.client.models.internal.rendering.modelMeshes
import ru.hollowhorizon.hollowengine.client.render.RenderFrame
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.render.VfxDecalNode
import ru.hollowhorizon.hollowengine.common.decals.Decal
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.scene.LightSource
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

/** A template stops at nested emitters, which have their own simulation and bindings. */
internal class ParticleBranches {
    val meshes = ArrayList<ParticleBranch>()
    val lights = ArrayList<ParticleLightBranch>()
    val decals = ArrayList<VfxDecalNode>()

    fun rebuild(emitter: VfxEmitter, behaviors: List<VfxBehaviorComponent<*>>) {
        clear()
        val channels = behaviors.filterIsInstance<ParticleChannels>().associateBy { it.owner }
        val stamps = behaviors.filterIsInstance<VfxDecalNode>().associateBy { it.spec }
        val nodes = ArrayList<SceneObject>()
        fun visit(parent: SceneObject) {
            for (child in parent.physicalChildren) {
                if (child.isRemoved || child.components.values.any { it is VfxEmitterSpec }) continue
                nodes.add(child)
                var path: ParticlePath? = null
                for ((id, component) in child.components) {
                    if (component !is Mesh && component !is LightSource && component !is Decal) continue
                    val shared = path ?: ParticlePath(emitter, nodes, channels).also { path = it }
                    when (component) {
                        is Mesh -> meshes += ParticleBranch(shared, component, id)
                        is LightSource -> lights += ParticleLightBranch(shared, component, id)
                        is Decal -> stamps[component]?.let {
                            it.path = shared
                            decals += it
                        }
                    }
                }
                visit(child)
                nodes.removeAt(nodes.lastIndex)
            }
        }
        visit(emitter.owner)
    }

    fun clear() {
        meshes.clear()
        lights.clear()
        decals.clear()
    }
}

internal data class ParticleLightBranch(val path: ParticlePath, val light: LightSource, val id: UUID)

internal class ParticleBranch(
    private val path: ParticlePath,
    val mesh: Mesh,
    val id: UUID,
) {
    private var storage: MeshInstanceStream? = null
    val owner get() = path.owner
    val visible get() = path.visible(id)

    fun submit(frame: RenderFrame, placement: Matrix4fc, light: Int = 0) {
        if (!visible || path.count == 0) return
        val base = Matrix4f(placement)
        val source = path.source
        if (source != null) base.mul(source.simToRender.copyTo(Matrix4f()))
        else owner.physicalParent?.worldTransform?.copyTo(Matrix4f())?.let { base.mul(it) }
        frame.modelMeshes().submitInstances(owner, id, mesh) { view -> instances(base, view, light) }
    }

    internal fun instances(base: Matrix4f, view: Matrix4fc, light: Int): MeshInstanceStream {
        val count = path.count
        val stream = storage?.acquire(count, base) ?: MeshInstanceStream(count, base)
        storage = stream
        val source = path.source
        stream.emitter = source
        path.forEach(base, view) { index, matrix, color, uv ->
            matrix.get(stream.transforms, index * StaticInstance.MATRIX_FLOATS)
            stream.lights[index] = source?.particles?.light?.get(index) ?: light
            val offset = index * 4
            stream.colors[offset] = color.x()
            stream.colors[offset + 1] = color.y()
            stream.colors[offset + 2] = color.z()
            stream.colors[offset + 3] = color.w()
            stream.uv[offset] = uv.x()
            stream.uv[offset + 1] = uv.y()
            stream.uv[offset + 2] = uv.z()
            stream.uv[offset + 3] = uv.w()
        }
        return stream
    }

    companion object {
        fun standalone(node: SceneObject, id: UUID, mesh: Mesh): ParticleBranch? {
            val appearance = node.componentOfType<ParticleAppearance>() ?: return null
            val channel = appearance.clientRuntime as? ParticleChannels ?: return null
            if (!channel.isNodeActive) return null
            return ParticleBranch(ParticlePath(null, listOf(node), mapOf(node to channel)), mesh, id)
        }
    }
}

internal val Vector4fc.isFullUvWindow: Boolean
    get() = x() == 0f && y() == 0f && z() == 1f && w() == 1f

/** Meshes, decals and lights share animated transforms, facing constraints and appearance channels. */
internal class ParticlePath(
    val source: VfxEmitter?,
    nodes: List<SceneObject>,
    channels: Map<SceneObject, ParticleChannels>,
) {
    val owner = nodes.last()
    val count get() = source?.particles?.count ?: 1
    private val parts = Array(nodes.size) { Part(nodes[it], channels[nodes[it]]) }

    fun visible(id: UUID): Boolean = owner.isVisible && owner.componentEnabled(id) &&
            (source == null || isEnabledUpTo(owner, source.owner))

    /** Borrowed simulation-space matrix and UV window (origin and signed size) including the flipbook cell. */
    fun interface Consumer {
        fun accept(index: Int, matrix: Matrix4fc, color: Vector4fc, uv: Vector4fc)
    }

    fun forEach(base: Matrix4fc, view: Matrix4fc, appearance: VfxParticleLook? = null, consumer: Consumer) {
        val particles = source?.particles
        val uv = Vector4f(0f, 0f, 1f, 1f)
        var oriented = false
        for (part in parts) {
            part.prepare()
            val spec = part.spec ?: continue
            if (spec.facing != VfxFacing.NONE) oriented = true
            val rect = spec.uv
            uv.x += uv.z * rect.u0
            uv.y += uv.w * rect.v0
            uv.z *= rect.width
            uv.w *= rect.height
        }
        val columns = source?.uvColumns ?: 1
        val rows = source?.uvRows ?: 1
        val animated = columns > 1 || rows > 1
        val u = uv.x
        val v = uv.y
        uv.z /= columns
        uv.w /= rows
        val facing = if (oriented) Orientation(Matrix4f(view).mul(base)) else null
        val matrix = Matrix4f()
        val color = Vector4f()
        for (index in 0 until count) {
            val x = particles?.velocityX?.get(index) ?: 0f
            val y = particles?.velocityY?.get(index) ?: 0f
            val z = particles?.velocityZ?.get(index) ?: 0f
            matrix.identity()
            if (particles != null) matrix.translation(particles.positionX[index], particles.positionY[index], particles.positionZ[index])
            color.set(1f)
            val offset = index * VfxParticleLook.STRIDE
            val rot = offset + VfxParticleLook.ROTATION
            val size = offset + VfxParticleLook.SIZE
            for (part in parts) {
                if (appearance != null && part.node === owner) {
                    val data = appearance.data
                    val at = offset + VfxParticleLook.COLOR
                    matrix.rotateZYX(data[rot + 2] * DEG, data[rot + 1] * DEG, data[rot] * DEG)
                        .scale(data[size], data[size + 1], data[size + 2])
                    color.mul(data[at], data[at + 1], data[at + 2], data[at + 3])
                }
                val spec = part.spec
                if (spec == null) {
                    matrix.mul(part.local)
                    continue
                }
                val local = part.local
                val data = part.data
                if (spec.facing != VfxFacing.NONE) {
                    matrix.translate(local.m30(), local.m31(), local.m32())
                    val roll = part.roll + (data?.get(rot + 2) ?: 0f)
                    checkNotNull(facing).orient(matrix, spec, x, y, z, roll * DEG, part.node.localTransform.scale)
                } else {
                    if (spec.alignToVelocity && x * x + y * y + z * z > 1e-10f) {
                        matrix.rotateY(atan2(x, z)).rotateX(-atan2(y, sqrt(x * x + z * z)))
                    }
                    matrix.mul(local)
                    if (data != null) matrix.rotateZYX(data[rot + 2] * DEG, data[rot + 1] * DEG, data[rot] * DEG)
                }
                if (data == null) continue
                matrix.scale(data[size], data[size + 1], data[size + 2])
                val at = offset + VfxParticleLook.COLOR
                color.mul(data[at], data[at + 1], data[at + 2], data[at + 3])
            }
            if (animated && particles != null) {
                val cell = particles.frame[index].toInt().coerceIn(0, columns * rows - 1)
                uv.x = u + (cell % columns) * uv.z
                uv.y = v + (cell / columns) * uv.w
            }
            consumer.accept(index, matrix, color, uv)
        }
    }

    private class Part(val node: SceneObject, private val channel: ParticleChannels?) {
        val local = Matrix4f()
        var spec: ParticleAppearance? = null
        var data: FloatArray? = null
        var roll = 0f

        fun prepare() {
            val pose = node.localTransform
            pose.matrixF.copyTo(local)
            val active = channel?.takeIf { it.isNodeActive }
            spec = active?.spec
            data = active?.data
            roll = if (spec?.facing == VfxFacing.CAMERA) pose.rotation.eulerDegreesXyz().z else 0f
        }
    }

    private companion object {
        const val DEG = (PI / 180.0).toFloat()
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
