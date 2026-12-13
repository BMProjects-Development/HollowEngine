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
abstract class VfxRendererNode<S : VfxNodeSpec>(
    owner: SceneObject,
    componentId: UUID,
    spec: S,
    private val tintValue: VfxColorValue,
    private val appearance: VfxAppearance,
) : VfxBehaviorComponent<S>(owner, componentId, spec) {
    /** The emitter whose particles this node draws, or null when it draws itself. */
    protected var source: VfxEmitter? = null
        private set

    private var own: VfxParticles? = null
    private var look: FloatArray = VfxParticleLook.unit()
    private var registeredLook: VfxParticleLook? = null

    private var tintSampler: VfxColorSampler = VfxSamplers.color(
        tintValue,
        expressions,
        salt = "tint".hashCode(),
    )
    private val tintScratch = MutableColor(1f, 1f, 1f, 1f)
    private val frameMatrix = Matrix4f()

    override val rendersDraws: Boolean get() = true

    protected open fun bindRenderer() = Unit

    protected open fun onRendererParametersChanged() = bindRenderer()

    override fun onParametersChanged() {
        val nextAppearance = (spec as? VfxParticleRendererSpec)?.particle ?: appearance
        val nextTint = (spec as? VfxSurfaceSpec)?.tint ?: tintValue
        registeredLook?.updateSpec(nextAppearance, this)
        tintSampler = VfxSamplers.color(
            nextTint,
            expressions,
            salt = "tint".hashCode(),
        )
        onRendererParametersChanged()
    }

    final override fun onBind() {
        registeredLook?.let { prev -> source?.removeLook(prev) }
        registeredLook = null

        val nextAppearance = (spec as? VfxParticleRendererSpec)?.particle ?: appearance
        val nextTint = (spec as? VfxSurfaceSpec)?.tint ?: tintValue
        val parentEmitter = this.parentEmitter
        source = parentEmitter
        own = if (parentEmitter == null &&
            (spec !is VfxParticleRendererSpec || VfxBranch.settings(owner.parent ?: owner) !is VfxEmitterSpec)
        ) {
            VfxParticles(1).also(::placeOwnParticle)
        } else null
        look = parentEmitter?.let { emitter ->
            VfxParticleLook(nextAppearance, this, emitter.particles).also {
                registeredLook = it
                emitter.addLook(it)
            }.data
        } ?: VfxParticleLook.unit()
        tintSampler = VfxSamplers.color(
            nextTint,
            expressions,
            salt = "tint".hashCode(),
        )
        bindRenderer()
    }

    override fun close() {
        registeredLook?.let { prev -> source?.removeLook(prev) }
        registeredLook = null
        source = null
    }

    protected fun batch(placement: Matrix4f, color: Color = Color.WHITE): VfxParticleBatch? {
        if (!isNodeActive) return null
        val host = runtime ?: return null

        tintSampler.eval(context, tintScratch)
        val tint = floatArrayOf(
            tintScratch.r * color.r,
            tintScratch.g * color.g,
            tintScratch.b * color.b,
            tintScratch.a * color.a,
        )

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

        val particles = own ?: return null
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
class VfxPrimitiveNode(
    owner: SceneObject,
    componentId: UUID,
    spec: VfxSurfaceSpec,
) : VfxRendererNode<VfxSurfaceSpec>(
    owner,
    componentId,
    spec,
    spec.tint,
    (spec as? VfxParticleRendererSpec)?.particle ?: VfxAppearance(),
) {
    private var material = spec.material
    private var geometry: MeshGeometry = when (spec) {
        is VfxMeshSpec -> spec.geometry
        is VfxPlaneSpec -> MeshGeometry.of(BuiltInMeshIds.PLANE)
        else -> MeshGeometry.of(BuiltInMeshIds.CUBE)
    }
    private var alignToVelocity = (spec as? VfxMeshSpec)?.alignToVelocity == true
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
        geometry = when (val currentSpec = spec) {
            is VfxMeshSpec -> currentSpec.geometry
            is VfxPlaneSpec -> MeshGeometry.of(BuiltInMeshIds.PLANE)
            else -> MeshGeometry.of(BuiltInMeshIds.CUBE)
        }
        alignToVelocity = (spec as? VfxMeshSpec)?.alignToVelocity == true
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
        val currentSpec = spec
        val meshId = VfxBranch.meshBinding(owner)
        val hasLinkedMesh = if (currentSpec is VfxPlaneSpec || currentSpec is VfxMeshSpec) {
            if (meshId == null || !owner.componentEnabled(meshId)) return
            val attached = owner.component(meshId) as? Mesh ?: return
            val nextGeometry = attached.geometry ?: return
            val currentRegistry = PbrMaterials.revision
            if (attached !== mesh || attached.source != meshSource || attached.material != meshMaterial || registryRevision != currentRegistry) {
                mesh = attached
                meshSource = attached.source
                meshMaterial = attached.material
                geometry = nextGeometry
                registryRevision = currentRegistry
                resolveMaterial(attached.material)
            }
            true
        } else false

        if (!hasLinkedMesh) {
            material = currentSpec.material
            tint = Color.WHITE
        }

        val batch = batch(placement, tint) ?: return
        val planeSpec = currentSpec as? VfxPlaneSpec
        if (geometry.id == BuiltInMeshIds.PLANE) {
            into.quads += VfxQuadDraw(
                material,
                planeSpec?.facing ?: VfxFacing.NONE,
                planeSpec?.facingAxis ?: Vec3f.Y_AXIS,
                batch,
                uniforms(),
            )
        } else {
            into.meshes += VfxMeshDraw(material, geometry, batch, uniforms(), alignToVelocity)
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
) : VfxRendererNode<VfxModelSpec>(owner, componentId, spec, VfxColorValue.WHITE, spec.particle) {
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
