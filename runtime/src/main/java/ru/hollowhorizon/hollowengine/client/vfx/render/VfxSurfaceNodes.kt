package ru.hollowhorizon.hollowengine.client.vfx.render

import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.client.models.internal.v2.ModelAttachment
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.*
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.common.models.MeshGeometry
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.MutableColor
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.UUID

/**
 * What every renderer node shares: the particles it draws, the look it gives them, and its tint.
 *
 * Under an emitter those are the emitter's particles, sized and colored by a [VfxParticleLook] of
 * this node. Anywhere else the node draws one particle of its own, a unit one at its origin, so the
 * same draw path covers both.
 */
abstract class VfxRendererNode(
    protected val node: VfxNodeRuntime,
    tint: VfxColorValue,
    appearance: VfxAppearance,
) : VfxNodeBehavior {
    /** The emitter whose particles this node draws, or null when it draws itself. */
    protected val source: VfxEmitter? = node.particleSource

    private val own: VfxParticles? = if (source == null &&
        (node.spec !is VfxParticleRendererSpec || node.parent?.spec !is VfxEmitterSpec)
    ) {
        VfxParticles(1).also(::placeOwnParticle)
    } else null

    private val look: FloatArray = source
        ?.let { emitter -> VfxParticleLook(appearance, node, emitter.particles).also(emitter::addLook).data }
        ?: VfxParticleLook.unit()

    private val tintSampler: VfxColorSampler = VfxSamplers.color(
        tint,
        node.expressions,
        salt = VfxProperty.TINT.hashCode(),
        drive = node.drive(VfxProperty.TINT),
    )
    private val tintScratch = MutableColor(1f, 1f, 1f, 1f)
    private val frameMatrix = Matrix4f()

    /** What this node draws this frame, or null when it draws nothing. */
    protected fun batch(placement: Matrix4f, color: Color = Color.WHITE): VfxParticleBatch? {
        if (!node.isActive) return null

        tintSampler.eval(node.context, tintScratch)
        val tint = floatArrayOf(tintScratch.r * color.r, tintScratch.g * color.g, tintScratch.b * color.b, tintScratch.a * color.a)

        val emitter = source
        if (emitter != null) {
            if (emitter.particles.count == 0) return null
            val local = node.sceneObject.localTransform
            return VfxParticleBatch(
                particles = emitter.particles,
                look = look,
                matrix = Matrix4f(placement).mul(emitter.simToRender.asMatrix4f()),
                uvColumns = emitter.uvColumns,
                uvRows = emitter.uvRows,
                offset = local.translation,
                spin = node.transform.rotation,
                sizeScale = local.scale,
                tint = tint,
            )
        }

        val particles = own ?: return null
        particles.light[0] = node.instance.lightAt(node.frame.position)
        return VfxParticleBatch(
            particles = particles,
            look = look,
            matrix = Matrix4f(placement).mul(node.sceneObject.worldTransform.copyTo(frameMatrix)),
            tint = tint,
        )
    }

    private fun placeOwnParticle(particles: VfxParticles) {
        particles.allocate()
        particles.lifetime[0] = 1f
    }
}

/** A renderer node drawn with a material, and the uniforms that material's shader takes. */
abstract class VfxSurfaceNode(spec: VfxSurfaceSpec, node: VfxNodeRuntime, appearance: VfxAppearance) :
    VfxRendererNode(node, spec.tint, appearance) {
    private val uniforms = spec.material.shader?.let { shader ->
        VfxUniformBinding(shader, spec.material.uniforms, spec.material.samplers, node)
    }

    protected fun uniforms(): VfxUniformValues? = uniforms?.evaluate(node.context)
}

/** The legacy primitive supplies material and particle options. The node owns its mesh binding. */
internal class VfxPrimitiveNode(private val spec: VfxSurfaceSpec, node: VfxNodeRuntime) :
    VfxSurfaceNode(spec, node, (spec as VfxParticleRendererSpec).particle) {
    private val plane = spec as? VfxPlaneSpec
    private val alignToVelocity = (spec as? VfxMeshSpec)?.alignToVelocity == true

    private var mesh = when (spec) {
        is VfxMeshSpec -> spec.geometry.let { Mesh(it.id, it.segments, it.caps, texture = spec.material.texture) }
        else -> Mesh(BuiltInMeshIds.PLANE, texture = spec.material.texture)
    }
    private val meshId = node.sceneObject.components.entries.firstOrNull { it.value is Mesh }?.key
        ?: node.sceneObject.attach(mesh, id = MeshBinding)
    private var geometry: MeshGeometry = checkNotNull(mesh.geometry)
    private var material = spec.material

    override fun collect(into: VfxDrawList, placement: Matrix4f) {
        if (!node.sceneObject.componentEnabled(meshId)) return
        val current = node.sceneObject.component(meshId) as? Mesh ?: return
        val nextGeometry = current.geometry ?: return
        if (current != mesh) {
            mesh = current
            geometry = nextGeometry
            material = spec.material.copy(texture = current.texture)
        }

        val batch = batch(placement, current.color) ?: return
        if (geometry.id == BuiltInMeshIds.PLANE) {
            into.quads += VfxQuadDraw(
                material, plane?.facing ?: VfxFacing.NONE, plane?.facingAxis ?: Vec3f.Y_AXIS, batch, uniforms(),
            )
        } else {
            into.meshes += VfxMeshDraw(material, geometry, batch, uniforms(), alignToVelocity)
        }
    }

    private companion object {
        val MeshBinding: UUID = UUID.nameUUIDFromBytes("hollowengine:mesh".encodeToByteArray())
    }
}

/**
 * A model drawn through the model renderer. Each particle is submitted as one instance of the model,
 * so the model renderer batches them the way it batches entities.
 */
class VfxModelNode(private val spec: VfxModelSpec, node: VfxNodeRuntime) :
    VfxRendererNode(node, VfxColorValue.WHITE, spec.particle) {
    /** Loaded the first time it is actually drawn. */
    private var model: ModelAttachment? = null
    private var loaded = false

    override fun collect(into: VfxDrawList, placement: Matrix4f) {
        val batch = batch(placement) ?: return
        if (!loaded) {
            loaded = true
            model = spec.model.takeIf { it.isNotBlank() }?.let { ModelAttachment(it) }
        }
        val attachment = model ?: return
        into.models += VfxModelDraw(spec, attachment, batch)
    }

    override fun close() {
        loaded = true
        model?.close()
        model = null
    }
}
