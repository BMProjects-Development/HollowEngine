package ru.hollowhorizon.hollowengine.client.vfx.render

import net.minecraft.resources.ResourceLocation
import org.joml.Matrix4f
import ru.hollowhorizon.hollowengine.api.schema.SchemaPath
import ru.hollowhorizon.hollowengine.client.models.internal.ModelTexture
import ru.hollowhorizon.hollowengine.client.models.internal.manager.PbrMaterials
import ru.hollowhorizon.hollowengine.client.scene.ClientModelMount
import ru.hollowhorizon.hollowengine.client.scene.mountModelAsset
import ru.hollowhorizon.hollowengine.client.utils.math.asMatrix4f
import ru.hollowhorizon.hollowengine.client.utils.math.copyTo
import ru.hollowhorizon.hollowengine.client.vfx.*
import ru.hollowhorizon.hollowengine.common.models.BuiltInMeshIds
import ru.hollowhorizon.hollowengine.common.models.MaterialRef
import ru.hollowhorizon.hollowengine.common.models.Mesh
import ru.hollowhorizon.hollowengine.client.ui.panels.surfaceTexture
import ru.hollowhorizon.hollowengine.common.models.MeshGeometry
import ru.hollowhorizon.hollowengine.common.models.MeshSource
import ru.hollowhorizon.hollowengine.common.models.TexturePresets
import ru.hollowhorizon.hollowengine.common.scene.SceneObject
import ru.hollowhorizon.hollowengine.common.utils.Color
import ru.hollowhorizon.hollowengine.common.utils.MutableColor
import ru.hollowhorizon.hollowengine.common.utils.math.Vec3f
import ru.hollowhorizon.hollowengine.common.utils.math.eulerDegreesXyz
import ru.hollowhorizon.hollowengine.common.vfx.*
import java.util.UUID

/**
 * Shared base for VFX renderer components ([VfxPrimitiveNode], [VfxModelNode], [VfxDecalNode]):
 * binds a [VfxParticleLook] under an enclosing [VfxEmitter] or draws a unit particle at its own [owner].
 */
abstract class VfxRendererNode<S>(
    owner: SceneObject,
    componentId: UUID,
    spec: S,
) : VfxBehaviorComponent<S>(owner, componentId, spec) where S : VfxNodeSpec, S : VfxParticleRendererSpec {
    protected open val tintValue: VfxColorValue get() = VfxColorValue.WHITE

    /** The emitter whose particles this node draws, or null when it draws itself. */
    protected var source: VfxEmitter? = null
        private set

    private var own: VfxParticles? = null
    private lateinit var look: FloatArray
    private var registeredLook: VfxParticleLook? = null

    private lateinit var tintSampler: VfxColorSampler

    private fun bindTint() {
        tintSampler = VfxSamplers.color(tintValue, expressions, salt = "tint".hashCode())
    }

    private val tintScratch = MutableColor(1f, 1f, 1f, 1f)
    private val frameMatrix = Matrix4f()

    override val rendersDraws: Boolean get() = true

    override val hasDraws: Boolean
        get() = super.hasDraws && (source != null || owner.parent?.let(VfxBranch::settings) !is VfxEmitterSpec)

    protected open fun bindRenderer() = Unit

    protected open fun onRendererParametersChanged() = bindRenderer()

    override fun onParametersChanged() {
        registeredLook?.updateSpec(spec.particle, this)
        bindTint()
        onRendererParametersChanged()
    }

    final override fun onBind() {
        registeredLook?.let { prev -> source?.removeLook(prev) }
        registeredLook = null

        val parentEmitter = this.parentEmitter
        source = parentEmitter
        own = null
        look = parentEmitter?.let { emitter ->
            VfxParticleLook(spec.particle, this, emitter.particles).also {
                registeredLook = it
                emitter.addLook(it)
            }.data
        } ?: VfxParticleLook.unit()
        bindTint()
        bindRenderer()
    }

    override fun close() {
        registeredLook?.let { prev -> source?.removeLook(prev) }
        registeredLook = null
        source = null
    }

    protected fun sampleTint(color: Color = Color.WHITE): FloatArray {
        tintSampler.eval(context, tintScratch)
        return floatArrayOf(
            tintScratch.r * color.r,
            tintScratch.g * color.g,
            tintScratch.b * color.b,
            tintScratch.a * color.a,
        )
    }

    protected fun batch(placement: Matrix4f, color: Color = Color.WHITE): VfxParticleBatch? {
        if (!hasDraws) return null
        val host = runtime ?: return null
        val tint = sampleTint(color)
        val emitter = source
        if (emitter != null) {
            if (!emitter.isNodeActive || emitter.particles.count == 0) return null
            val local = owner.localTransform
            return VfxParticleBatch(
                particles = emitter.particles,
                look = look,
                matrix = Matrix4f(placement).mul(emitter.simToRender.asMatrix4f()),
                uvColumns = emitter.uvColumns,
                uvRows = emitter.uvRows,
                offset = local.translation,
                spin = local.rotation.eulerDegreesXyz(),
                sizeScale = local.scale,
                tint = tint,
            )
        }

        val particles = own ?: VfxParticles(1).also {
            placeOwnParticle(it)
            own = it
        }
        particles.light[0] = host.lightAt(position)
        return VfxParticleBatch(
            particles = particles,
            look = look,
            matrix = Matrix4f(placement).mul(worldMatrix.copyTo(frameMatrix)),
            tint = tint,
        )
    }

    private fun placeOwnParticle(particles: VfxParticles) {
        particles.allocate()
        particles.lifetime[0] = 1f
    }
}

/**
 * Renders procedural surfaces ([VfxPlaneSpec], [VfxCubeSpec], [VfxSphereSpec], [VfxCylinderSpec])
 * directly from the owning [SceneObject].
 */
class VfxPrimitiveNode<S>(
    owner: SceneObject,
    componentId: UUID,
    spec: S,
) : VfxRendererNode<S>(owner, componentId, spec) where S : VfxSurfaceSpec, S : VfxParticleRendererSpec {
    override val tintValue: VfxColorValue get() = spec.tint
    private var material = spec.material
    private lateinit var geometry: MeshGeometry
    private var uniforms: VfxUniformBinding? = null
    private var mesh: Mesh? = null
    private var meshSource: MeshSource? = null
    private var meshMaterial: MaterialRef? = null
    private var tint: Color = Color.WHITE
    private var registryRevision = -1
    private var boundLighting: VfxLighting = spec.material.lighting
    private var boundShader: String? = spec.material.shader

    override val readsLight: Boolean get() = material.lighting == VfxLighting.WORLD

    override fun requiresFullRebind(paths: Set<SchemaPath>?): Boolean =
        boundLighting != spec.material.lighting || boundShader != spec.material.shader

    override fun bindRenderer() {
        material = spec.material
        boundLighting = spec.material.lighting
        boundShader = spec.material.shader
        uniforms = spec.material.shader?.let { shader ->
            VfxUniformBinding(shader, spec.material.uniforms, spec.material.samplers, this)
        }
        mesh = null
        meshSource = null
        meshMaterial = null
        registryRevision = -1
    }

    private fun uniforms(): VfxUniformValues? = uniforms?.evaluate(context)

    override fun collect(into: VfxDrawList, placement: Matrix4f) {
        val meshId = VfxBranch.meshBinding(owner) ?: return
        if (!owner.componentEnabled(meshId)) return
        val attached = owner.component(meshId) as? Mesh ?: return
        val revision = PbrMaterials.revision
        if (attached !== mesh || attached.source != meshSource || attached.material != meshMaterial || revision != registryRevision) {
            geometry = attached.geometry ?: return
            mesh = attached
            meshSource = attached.source
            meshMaterial = attached.material
            registryRevision = revision
            resolveMaterial(attached.material)
        }

        val batch = batch(placement, tint) ?: return
        val drawMaterial = attached.surfaceTexture()?.let { material.copy(texture = it.toString()) } ?: material
        val planeSpec = spec as? VfxPlaneSpec
        if (geometry.id == BuiltInMeshIds.PLANE) {
            into.quads += VfxQuadDraw(
                drawMaterial,
                planeSpec?.facing ?: VfxFacing.NONE,
                planeSpec?.facingAxis ?: Vec3f.Y_AXIS,
                batch,
                uniforms(),
            )
        } else {
            into.meshes += VfxMeshDraw(drawMaterial, geometry, batch, uniforms(), (spec as? VfxMeshSpec)?.alignToVelocity == true)
        }
    }

    private fun resolveMaterial(ref: MaterialRef) {
        when (ref) {
            MaterialRef.Default, is MaterialRef.Model -> {
                material = spec.material
                tint = Color.WHITE
            }

            is MaterialRef.Pbr -> {
                val pbr = ref.id.takeIf(String::isNotBlank)?.let(PbrMaterials::get)
                val texture = pbr?.texture?.takeIf { it != ModelTexture.MISSING }?.reference ?: spec.material.texture
                material = spec.material.copy(texture = texture)
                tint = pbr?.color ?: Color.WHITE
            }

            is MaterialRef.Inline -> {
                val trimmed = ref.texture.trim()
                val texture = when {
                    TexturePresets.isPreset(trimmed) -> trimmed
                    else -> trimmed.takeIf(String::isNotEmpty)?.let(ResourceLocation::tryParse)?.toString()
                        ?: spec.material.texture
                }
                material = spec.material.copy(texture = texture)
                tint = ref.color
            }
        }
    }
}

/**
 * A model drawn through the model renderer. Each particle is submitted as one instance of the model,
 * so the model renderer batches them the way it batches entities.
 */
class VfxModelNode(
    owner: SceneObject,
    componentId: UUID,
    spec: VfxModelSpec,
) : VfxRendererNode<VfxModelSpec>(owner, componentId, spec) {
    private var model: ClientModelMount? = null
    private var loadedFor: String = ""

    private var boundEmissive: Boolean = spec.emissive

    override val readsLight: Boolean get() = !spec.emissive

    override fun requiresFullRebind(paths: Set<SchemaPath>?): Boolean =
        boundEmissive != spec.emissive || loadedFor != spec.model

    override fun onRendererParametersChanged() = Unit

    override fun bindRenderer() {
        boundEmissive = spec.emissive
        if (loadedFor != spec.model) {
            model?.close()
            model = null
            loadedFor = ""
        }
    }

    override fun collect(into: VfxDrawList, placement: Matrix4f) {
        val batch = batch(placement) ?: return
        if (loadedFor != spec.model || model == null) {
            model?.close()
            loadedFor = spec.model
            model = spec.model.takeIf { it.isNotBlank() }?.let { mountModelAsset(it) }
        }
        val mounted = model ?: return
        into.models += VfxModelDraw(spec, mounted, batch)
    }

    override fun close() {
        super.close()
        loadedFor = ""
        model?.close()
        model = null
    }
}
